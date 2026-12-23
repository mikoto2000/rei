using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Xml;
using Microsoft.Win32.SafeHandles;

internal static class SurefireFailureSummary
{
    private const int MaxReports = 1024;
    private const int MaxReportBytes = 512 * 1024;
    private const int MaxTotalReportBytes = 8 * 1024 * 1024;
    private const int ReportHeaderBytes = 4 * 1024;
    private const int MaxAllowlistBytes = 128 * 1024;
    internal const int MaxEntries = 8;
    private const int ScanMilliseconds = 550;
    private const int WaitMilliseconds = 725;
    private static readonly Regex ClassName = new Regex(
        @"\A[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*\z", RegexOptions.NonBacktracking);

    private static string RosterPath(string repository) => Path.Combine(repository, ".github", "ci", "java-shard-a.txt");

    private static HashSet<string> ReadClassAllowlist(string repository)
    {
        var classes = new HashSet<string>(StringComparer.Ordinal);
        var file = new FileInfo(RosterPath(repository));
        try
        {
            if (!file.Exists || IsReparsePoint(file))
                return classes;
            using var stream = file.Open(FileMode.Open, FileAccess.Read, FileShare.Read);
            if (stream.Length > MaxAllowlistBytes)
                return classes;
            using var reader = new StreamReader(stream);
            string path;
            while ((path = reader.ReadLine()) != null)
            {
                string name = path.EndsWith(".java", StringComparison.Ordinal) ? path[..^5].Replace('/', '.') : null;
                if (IsSafeClass(name))
                    classes.Add(name);
            }
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        return classes;
    }

    internal static ReportEvidence CollectReportEvidence(string repository, DateTime startedUtc, bool cleanupVerified,
        SurefireProgress progress, LaunchRoster roster, RosterReason launchReason, int waitMilliseconds, bool mavenFailed)
    {
        var result = cleanupVerified
            ? Collect(repository, startedUtc, progress, countReports: true, roster: roster, launchReason: launchReason,
                waitMilliseconds: waitMilliseconds, targetFailures: mavenFailed)
            : new ScanResult().Finish("reports_unavailable", Array.Empty<FailureObservation>());
        var entries = result.Entries.ConvertAll(entry => new TestFailure(entry.TestClass, entry.Kind, entry.TestMethod));
        string rosterReason = result.UnavailableRosterReason switch
        {
            RosterReason.LaunchUnverified => "launch_unverified",
            RosterReason.SnapshotUnavailable => "snapshot_unavailable",
            RosterReason.SnapshotTimeLimit => "snapshot_time_limit",
            RosterReason.CheckoutUnavailable => "checkout_unavailable",
            RosterReason.CheckoutMismatch => "checkout_mismatch",
            _ => null
        };
        string status = entries.Count > 0 ? "correlated" : rosterReason != null ? "roster_unavailable" :
            result.Status is "time_limit" or "input_limit" || result.EntriesLimited ? "analysis_limited" : "no_correlated_evidence";
        return new ReportEvidence(result.Counts, new TestFailures(status, result.EntriesLimited, entries, rosterReason, result.Totals));
    }

    internal static Result Collect(string repository, DateTime startedUtc, SurefireProgress progress, bool countReports = false,
        LaunchRoster roster = null, RosterReason launchReason = RosterReason.LaunchUnverified, int waitMilliseconds = WaitMilliseconds,
        bool targetFailures = false)
    {
        var candidates = progress?.Failures ?? Array.Empty<FailureObservation>();
        bool hintsLimited = progress?.FailureClassesLimited == true;
        try
        {
            // The allowlist and report reads must not block the supervisor's final record.
            var work = Task.Run(() =>
            {
                var watch = Stopwatch.StartNew();
                var allowlist = countReports ? null : ReadClassAllowlist(repository);
                if (!countReports)
                    return Scan(repository, startedUtc, allowlist,
                        Array.FindAll(candidates, candidate => allowlist.Contains(candidate.TestClass)), hintsLimited, watch);

                if (targetFailures)
                    return ScanFailures(repository, startedUtc, progress, roster, launchReason, candidates, hintsLimited, watch);

                var rosterReason = candidates.Length == 0 ? RosterReason.None : roster?.CheckCheckout(repository) ?? launchReason;
                var hints = rosterReason == RosterReason.None && roster != null
                    ? Array.FindAll(candidates, candidate => !roster.Contains(candidate.TestClass)) : Array.Empty<FailureObservation>();
                return Scan(repository, startedUtc, null, hints, hintsLimited, watch) with
                {
                    UnavailableRosterReason = rosterReason
                };
            });
            if (work.Wait(Math.Min(WaitMilliseconds, waitMilliseconds)))
                return work.Result;
            return new ScanResult().Finish("time_limit", Array.Empty<FailureObservation>());
        }
        catch (Exception)
        {
            return new ScanResult().Finish("reports_unavailable", Array.Empty<FailureObservation>());
        }
    }

    private static Result ScanFailures(string repository, DateTime startedUtc, SurefireProgress progress, LaunchRoster roster,
        RosterReason launchReason, FailureObservation[] candidates, bool hintsLimited, Stopwatch watch)
    {
        var tail = progress?.ReadFailureTail() ?? new FailureTail(new RunTotals("unavailable"), new List<string>());
        var rosterReason = roster?.CheckCheckout(repository) ?? launchReason;
        var selection = new FailureSelection(repository, progress, rosterReason == RosterReason.None ? roster : null, candidates, tail);
        var scan = Scan(repository, startedUtc, null, candidates, hintsLimited, watch, selection);
        bool failedTests = candidates.Length != 0 || selection.TotalsShowFailure ||
            scan.Counts.ReportsWithFailures > 0 || scan.Counts.ReportsWithErrors > 0;
        return scan with { Totals = tail.Totals, UnavailableRosterReason = failedTests ? rosterReason : RosterReason.None };
    }

    internal sealed class LaunchRoster : IDisposable
    {
        private readonly byte[] bytes;
        private readonly HashSet<string> classes;
        private readonly List<SafeFileHandle> directories = new List<SafeFileHandle>();
        private string directory;
        private FileStream lease;
        internal string Path { get; private set; }

        private LaunchRoster(byte[] bytes, HashSet<string> classes)
        {
            this.bytes = bytes;
            this.classes = classes;
        }

        internal static LaunchRoster Capture(string repository, Func<string> createPrivateDirectory, out RosterReason reason)
        {
            reason = RosterReason.SnapshotUnavailable;
            using var cancel = new CancellationTokenSource();
            var token = cancel.Token;
            var work = Task.Run(() => Prepare(repository, createPrivateDirectory, token));
            try
            {
                if (work.Wait(WaitMilliseconds))
                {
                    var roster = work.Result;
                    if (roster != null)
                        reason = RosterReason.None;
                    return roster;
                }
                reason = RosterReason.SnapshotTimeLimit;
                cancel.Cancel();
                _ = work.ContinueWith(done =>
                {
                    if (done.IsCompletedSuccessfully)
                        done.Result?.Dispose();
                    else
                        _ = done.Exception;
                }, TaskScheduler.Default);
            }
            catch (AggregateException) { }
            return null;
        }

        internal bool Contains(string testClass) => classes.Contains(testClass);

        internal RosterReason CheckCheckout(string repository)
        {
            var checkout = ReadRosterBytes(repository);
            if (checkout == null)
                return RosterReason.CheckoutUnavailable;
            return checkout.AsSpan().SequenceEqual(bytes) ? RosterReason.None : RosterReason.CheckoutMismatch;
        }

        private static LaunchRoster Prepare(string repository, Func<string> createPrivateDirectory, CancellationToken stop)
        {
            var bytes = ReadRosterBytes(repository);
            if (bytes == null || stop.IsCancellationRequested)
                return null;
            var classes = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            using var reader = new StreamReader(new MemoryStream(bytes, writable: false), Encoding.ASCII,
                detectEncodingFromByteOrderMarks: false);
            string path;
            while ((path = reader.ReadLine()) != null)
            {
                string name = path.EndsWith(".java", StringComparison.Ordinal) ? path[..^5].Replace('/', '.') : null;
                if (!IsSafeClass(name) || path != name.Replace('.', '/') + ".java")
                    return null;
                classes.Add(name);
            }
            var roster = new LaunchRoster(bytes, classes);
            try
            {
                stop.ThrowIfCancellationRequested();
                roster.directory = createPrivateDirectory();
                roster.PinDirectories();
                stop.ThrowIfCancellationRequested();
                string snapshotPath = System.IO.Path.Combine(roster.directory, "exclusions.txt");
                using (var output = new FileStream(snapshotPath, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                {
                    roster.Path = snapshotPath;
                    output.Write(bytes);
                }
                var file = OpenPath(snapshotPath, ReadFile, FileShare.Read, OpenReparsePoint, expected: 0);
                try { roster.lease = new FileStream(file, FileAccess.Read); }
                catch { file.Dispose(); throw; }
                if (ReadBytes(roster.lease) is byte[] snapshot && snapshot.AsSpan().SequenceEqual(bytes))
                    return roster;
            }
            catch (Exception) { }
            roster.Dispose();
            return null;
        }

        private static byte[] ReadRosterBytes(string repository)
        {
            var file = new FileInfo(RosterPath(repository));
            try
            {
                if (!file.Exists || IsReparsePoint(file) || IsReparsePoint(file.Directory) || IsReparsePoint(file.Directory.Parent))
                    return null;
                using var stream = file.Open(FileMode.Open, FileAccess.Read, FileShare.Read);
                return ReadBytes(stream);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                return null;
            }
        }

        private static byte[] ReadBytes(FileStream stream)
        {
            long length = stream.Length;
            if (length <= 0 || length > MaxAllowlistBytes)
                return null;
            var bytes = new byte[(int)length];
            stream.ReadExactly(bytes);
            return stream.ReadByte() == -1 ? bytes : null;
        }

        private void PinDirectories()
        {
            var path = new DirectoryInfo(directory);
            if (path.Root.FullName.Length != 3 || new DriveInfo(path.Root.FullName).DriveType != DriveType.Fixed)
                throw new IOException();
            var ancestors = new Stack<string>();
            for (; path != null; path = path.Parent)
                ancestors.Push(path.FullName);
            // Prevent path components from being replaced while Maven can open the snapshot.
            foreach (string ancestor in ancestors)
                directories.Add(OpenPath(ancestor, ReadAttributes, FileShare.Read | FileShare.Write,
                    OpenDirectoryItself, FileAttributes.Directory));
        }

        private static SafeFileHandle OpenPath(string path, uint access, FileShare share, uint flags, FileAttributes expected)
        {
            var handle = CreateFile(@"\\?\" + path, access, share, IntPtr.Zero, FileMode.Open, flags, IntPtr.Zero);
            if (!handle.IsInvalid && GetAttributeTag(handle, 9, out var tag, (uint)Marshal.SizeOf<AttributeTag>()) &&
                (tag.Attributes & (FileAttributes.Directory | FileAttributes.ReparsePoint)) == expected)
                return handle;
            handle.Dispose();
            throw new IOException();
        }

        public void Dispose()
        {
            try
            {
                lease?.Dispose();
                if (Path != null)
                    File.Delete(Path);
                if (directories.Count > 0)
                    directories[^1].Dispose();
                if (directory != null)
                    Directory.Delete(directory);
            }
            catch (Exception) { }
            finally
            {
                for (int i = directories.Count - 1; i >= 0; i--)
                    directories[i].Dispose();
            }
        }

        private const uint ReadAttributes = 0x80;
        private const uint ReadFile = 0x80000000;
        private const uint OpenReparsePoint = 0x00200000;
        private const uint OpenDirectoryItself = 0x02000000 | OpenReparsePoint;

        [StructLayout(LayoutKind.Sequential)]
        private struct AttributeTag
        {
            public FileAttributes Attributes;
            public uint Tag;
        }

        [DllImport("kernel32.dll", EntryPoint = "CreateFileW", CharSet = CharSet.Unicode, ExactSpelling = true)]
        private static extern SafeFileHandle CreateFile(string name, uint access, FileShare share,
            IntPtr security, FileMode mode, uint flags, IntPtr template);

        [DllImport("kernel32.dll", EntryPoint = "GetFileInformationByHandleEx")]
        private static extern bool GetAttributeTag(SafeFileHandle handle, int kind, out AttributeTag data, uint size);
    }

    private static Result Scan(string repository, DateTime startedUtc, HashSet<string> allowlist, FailureObservation[] hints,
        bool hintsLimited, Stopwatch watch, FailureSelection selection = null)
    {
        var result = new ScanResult { EntriesLimited = hintsLimited };
        var fallbackHints = allowlist == null ? Array.Empty<FailureObservation>() : hints;
        var target = new DirectoryInfo(Path.Combine(repository, "target"));
        var reports = new DirectoryInfo(Path.Combine(target.FullName, "surefire-reports"));
        if (!target.Exists || !reports.Exists)
            return result.Finish("reports_missing", fallbackHints);
        if (IsReparsePoint(target) || IsReparsePoint(reports))
            return result.Finish("reports_unavailable", fallbackHints);

        try
        {
            var preferred = new HashSet<string>(StringComparer.Ordinal);
            // Named progress and final failure-list candidates take precedence over the directory scan.
            var priorities = selection?.Priorities() ?? Array.ConvertAll(hints, hint => hint.TestClass);
            foreach (string testClass in priorities)
            {
                if (selection != null && result.SeenReports >= MaxReports)
                    return result.Finish("input_limit", fallbackHints);
                string name = $"TEST-{testClass}.xml";
                if (IsSafeClass(testClass) && preferred.Add(name))
                {
                    var file = new FileInfo(Path.Combine(reports.FullName, name));
                    if (file.Exists)
                        ReadReport(file, startedUtc, allowlist, watch, result,
                            observation: allowlist == null && selection == null
                                ? Array.Find(hints, hint => hint.TestClass == testClass) : null, selection: selection);
                }
            }
            foreach (var file in reports.EnumerateFiles("TEST-*.xml"))
            {
                CheckTime(watch);
                if (preferred.Contains(file.Name))
                    continue;
                int minimum = selection != null ? ReportHeaderBytes : MaxReportBytes;
                if (result.SeenReports >= MaxReports || result.RemainingBytes < minimum)
                    return result.Finish("input_limit", fallbackHints);
                ReadReport(file, startedUtc, allowlist, watch, result, selection: selection);
            }
        }
        catch (DeadlineReached)
        {
            return result.Finish("time_limit", fallbackHints);
        }
        catch (IOException)
        {
            return result.Finish("reports_unavailable", fallbackHints);
        }
        catch (UnauthorizedAccessException)
        {
            return result.Finish("reports_unavailable", fallbackHints);
        }

        if (result.InputLimited)
            return result.Finish("input_limit", fallbackHints);
        bool observedFailure = allowlist == null
            ? result.ReportsWithFailures > 0 || result.ReportsWithErrors > 0
            : result.XmlEntries.Count > 0;
        string status = observedFailure ? "failure_reports" :
            result.SeenReports == 0 ? "no_report_xml" :
            result.ReadReports == 0 ? (result.HeaderOnlyReports > 0 ? "headers_only" : "no_usable_reports") :
            "no_failed_test_observed";
        return result.Finish(status, fallbackHints);
    }

    private static bool IsReparsePoint(FileSystemInfo entry) => (entry.Attributes & FileAttributes.ReparsePoint) != 0;

    private static void CheckTime(Stopwatch watch)
    {
        if (watch.ElapsedMilliseconds >= ScanMilliseconds)
            throw new DeadlineReached();
    }

    private static void ReadReport(FileInfo file, DateTime startedUtc, HashSet<string> allowlist,
        Stopwatch watch, ScanResult result, FailureObservation? observation = null, FailureSelection selection = null)
    {
        CheckTime(watch);
        result.SeenReports++;
        try
        {
            if (IsReparsePoint(file))
            {
                result.UnlistedReports++;
                return;
            }
            if (file.LastWriteTimeUtc < startedUtc)
            {
                result.StaleReports++;
                return;
            }
            long size = selection != null ? file.Length : 0;
            using var stream = selection == null ? file.Open(FileMode.Open, FileAccess.Read, FileShare.Read) :
                new FileStream(file.FullName, FileMode.Open, FileAccess.Read, FileShare.Read, bufferSize: 1);
            if ((selection == null ? stream.Length : size) > MaxReportBytes)
            {
                result.OversizedReports++;
                return;
            }
            if (selection != null)
            {
                int length = (int)Math.Min(size, selection.Header.Length);
                stream.ReadExactly(selection.Header.AsSpan(0, length));
                result.RemainingBytes -= length;
                using var prefix = new MemoryStream(selection.Header, 0, length, writable: false);
                // An incomplete header is missing evidence; a zero header is never a fully read report.
                try
                {
                    using var header = OpenXml(prefix);
                    if (!ReadSuite(header, out bool headerFailures, out bool headerErrors))
                    {
                        result.UnverifiedHeaders++;
                        return;
                    }
                    if (!headerFailures && !headerErrors)
                    {
                        result.HeaderOnlyReports++;
                        return;
                    }
                }
                catch (XmlException)
                {
                    result.UnverifiedHeaders++;
                    return;
                }
                long fullSize = stream.Length;
                if (fullSize > MaxReportBytes)
                {
                    result.OversizedReports++;
                    return;
                }
                if (fullSize > result.RemainingBytes)
                {
                    result.InputLimited = true;
                    return;
                }
                stream.Position = 0;
            }
            try
            {
                using var reader = OpenXml(stream);
                if (!ReadSuite(reader, out bool failures, out bool errors))
                {
                    result.InvalidReports++;
                    return;
                }

                // The header does not establish that the report is complete, even with zero failures.
                bool reportsFailure = failures || errors;
                string observedClass = observation?.TestClass;
                string suiteName = reader.GetAttribute("name");
                string suite = selection != null ? selection.KnownSuite(file.Name, suiteName) :
                    allowlist != null ? KnownClass(allowlist, suiteName) :
                    observedClass != null && ReportedClass(suiteName) == observedClass ? observedClass : null;
                var entries = ReadDocument(reader, suite, includeExceptionType: allowlist != null, reportsFailure, watch, out bool limited,
                    out FailureKind actualKinds,
                    selection, failures, errors);
                if (allowlist != null && reportsFailure && suite == null)
                {
                    result.UnlistedReports++;
                    return;
                }
                result.ReadReports++;
                if (allowlist == null)
                {
                    result.ReportsWithFailures += failures && (selection == null || (actualKinds & FailureKind.Failure) != 0) ? 1 : 0;
                    result.ReportsWithErrors += errors && (selection == null || (actualKinds & FailureKind.Error) != 0) ? 1 : 0;
                    // B requires agreement on both the class and the kind.
                    if (selection != null)
                        result.EntriesLimited |= limited;
                    var kinds = selection != null ? selection.AllowedKinds(suite) : observation?.Kinds ?? FailureKind.None;
                    foreach (var entry in entries)
                        if (entry.Kind == "failure" ? failures && (kinds & FailureKind.Failure) != 0 :
                            errors && (kinds & FailureKind.Error) != 0)
                            result.Add(entry);
                    return;
                }
                if (reportsFailure && entries.Count == 0)
                    entries.Add(new Entry(suite, failures ? "failure" : "error", null, "xml-suite"));
                result.EntriesLimited |= limited;
                foreach (var entry in entries)
                    result.Add(entry);
            }
            finally
            {
                result.RemainingBytes -= (int)stream.Position;
            }
        }
        catch (DeadlineReached)
        {
            result.UnverifiedReports++;
            throw;
        }
        catch (XmlException)
        {
            result.InvalidReports++;
        }
        catch (IOException)
        {
            result.UnreadableReports++;
        }
        catch (UnauthorizedAccessException)
        {
            result.UnreadableReports++;
        }
    }

    private static XmlReader OpenXml(Stream stream) => XmlReader.Create(stream, new XmlReaderSettings
    {
        DtdProcessing = DtdProcessing.Prohibit,
        XmlResolver = null,
        MaxCharactersInDocument = MaxReportBytes,
        IgnoreComments = true,
        IgnoreProcessingInstructions = true
    });

    private static bool ReadSuite(XmlReader reader, out bool failures, out bool errors)
    {
        failures = errors = false;
        return reader.MoveToContent() == XmlNodeType.Element && reader.Name == "testsuite" && reader.NamespaceURI.Length == 0 &&
            TryCount(reader.GetAttribute("failures"), out failures) && TryCount(reader.GetAttribute("errors"), out errors);
    }

    private static bool TryCount(string value, out bool positive)
    {
        bool valid = int.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out int count);
        positive = count > 0;
        return valid;
    }

    private sealed class FailureSelection
    {
        private static readonly Regex ScriptText = new Regex(
            """//[^\r\n]*|/\*[\s\S]*?\*/|"{3}(?:[^\\]|\\[\s\S])*?"{3}|"(?:[^"\\\r\n]|\\[^\r\n])*"|'(?:[^'\\\r\n]|\\[^\r\n])*'|["']|/\*""",
            RegexOptions.NonBacktracking);
        private static readonly Regex Package = new Regex(
            @"\bpackage\s+([A-Za-z_][A-Za-z0-9_.]*)\s*;", RegexOptions.NonBacktracking);
        private static readonly Regex Declaration = new Regex(
            @"\b(?:class|record|enum)\s+(?<type>[A-Za-z_][A-Za-z0-9_]*)\b[^;{}]*\{|(?:(?<void>\bvoid)\s+|\b)(?<member>[A-Za-z_][A-Za-z0-9_]*)\s*\(|[{}]",
            RegexOptions.NonBacktracking);
        private static readonly Regex TestcaseName = new Regex(
            @"\A([A-Za-z_][A-Za-z0-9_]{0,63})(?:\(\))?(?:\[[0-9]{1,8}\])?\z", RegexOptions.NonBacktracking);
        private readonly string sourceRoot;
        private readonly SurefireProgress progress;
        private readonly LaunchRoster roster;
        private readonly FailureObservation[] candidates;
        private readonly FailureTail tail;
        private readonly Dictionary<string, HashSet<string>> declarations = new Dictionary<string, HashSet<string>>(StringComparer.Ordinal);
        private int remainingSourceBytes = MaxAllowlistBytes;
        internal readonly byte[] Header = new byte[ReportHeaderBytes];

        internal FailureSelection(string repository, SurefireProgress progress, LaunchRoster roster,
            FailureObservation[] candidates, FailureTail tail)
        {
            sourceRoot = Path.Combine(repository, "src", "test", "java");
            this.progress = progress;
            this.roster = roster;
            this.candidates = candidates;
            this.tail = tail;
        }

        internal bool TotalsShowFailure => tail.Totals.Failures > 0 || tail.Totals.Errors > 0;

        internal string[] Priorities()
        {
            var names = new List<string>();
            foreach (var candidate in candidates)
                names.Add(candidate.TestClass);
            foreach (var hint in tail.Hints)
            {
                if (names.Count == MaxEntries)
                    break;
                string name = progress?.ResolveFailureClass(hint);
                if (IsReportableBClass(name) && !names.Contains(name))
                    names.Add(name);
            }
            return names.ToArray();
        }

        internal FailureKind AllowedKinds(string name)
        {
            if (name == null)
                return FailureKind.None;
            var candidate = Array.Find(candidates, hint => hint.TestClass == name);
            var available = tail.Totals.Status == "observed"
                ? (tail.Totals.Failures > 0 ? FailureKind.Failure : FailureKind.None) |
                    (tail.Totals.Errors > 0 ? FailureKind.Error : FailureKind.None)
                : FailureKind.Failure | FailureKind.Error;
            return candidate.TestClass != null ? available & candidate.Kinds :
                candidates.Length == 0 || TotalsShowFailure ? available : FailureKind.None;
        }

        internal string KnownSuite(string filename, string name)
        {
            if (roster == null || !IsReportableBClass(name) || filename != $"TEST-{name}.xml" ||
                roster.Contains(name) || progress?.KnowsClass(name) == false || AllowedKinds(name) == FailureKind.None)
                return null;
            if (!declarations.TryGetValue(name, out var methods))
            {
                methods = ReadDeclarations(name);
                declarations.Add(name, methods);
            }
            return methods != null ? name : null;
        }

        internal string KnownMethod(string suite, string testcase)
        {
            if (testcase == null || testcase.Length > 80)
                return null;
            var match = TestcaseName.Match(testcase);
            return match.Success && declarations[suite].Contains(match.Groups[1].Value) ? match.Groups[1].Value : null;
        }

        private HashSet<string> ReadDeclarations(string name)
        {
            try
            {
                var file = new FileInfo(Path.Combine(sourceRoot, name.Replace('.', Path.DirectorySeparatorChar) + ".java"));
                for (DirectoryInfo directory = file.Directory; directory != null; directory = directory.Parent)
                    if (IsReparsePoint(directory))
                        return null;
                if (IsReparsePoint(file))
                    return null;
                using var stream = new FileStream(file.FullName, FileMode.Open, FileAccess.Read, FileShare.Read);
                if (stream.Length > remainingSourceBytes)
                    return null;
                var bytes = new byte[(int)stream.Length];
                remainingSourceBytes -= bytes.Length;
                stream.ReadExactly(bytes);
                string source = new UTF8Encoding(false, true).GetString(bytes);
                // Java expands Unicode escapes before tokenization. Leave such source unnamed.
                if (source.Contains(@"\u", StringComparison.Ordinal))
                    return null;
                bool malformed = false;
                source = ScriptText.Replace(source, token =>
                {
                    malformed |= token.Value is "\"" or "'" or "/*";
                    return " ";
                });
                if (malformed)
                    return null;
                var package = Package.Match(source);
                int separator = name.LastIndexOf('.');
                if (separator < 0 ? package.Success : !package.Success || package.Groups[1].Value != name[..separator])
                    return null;

                var methods = new HashSet<string>(StringComparer.Ordinal);
                var memberNames = new HashSet<string>(StringComparer.Ordinal);
                var duplicates = new HashSet<string>(StringComparer.Ordinal);
                int depth = 0;
                bool found = false;
                bool inside = false;
                foreach (Match token in Declaration.Matches(source))
                {
                    if (token.Groups["type"].Success)
                    {
                        if (depth == 0 && token.Groups["type"].Value == name[(separator + 1)..])
                        {
                            if (found)
                                return null;
                            found = inside = true;
                        }
                        depth++;
                    }
                    else if (token.Groups["member"].Success)
                    {
                        if (inside && depth == 1)
                        {
                            // A possible overload with any return type makes the report name insufficient.
                            string member = token.Groups["member"].Value;
                            if (!memberNames.Add(member))
                                duplicates.Add(member);
                            if (token.Groups["void"].Success)
                                methods.Add(member);
                        }
                    }
                    else if (token.Value == "{")
                        depth++;
                    else if (--depth == 0)
                        inside = false;
                }
                methods.ExceptWith(duplicates);
                return found && depth == 0 ? methods : null;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or DecoderFallbackException)
            {
                return null;
            }
        }
    }

    private static bool IsSafeClass(string name) => name != null && name.Length <= 160 && ClassName.IsMatch(name);

    internal static bool IsReportableBClass(string name)
    {
        if (!IsSafeClass(name))
            return false;
        var simpleName = name.AsSpan(name.LastIndexOf('.') + 1);
        return simpleName.StartsWith("Test", StringComparison.Ordinal) || simpleName.EndsWith("Test", StringComparison.Ordinal) ||
            simpleName.EndsWith("Tests", StringComparison.Ordinal) || simpleName.EndsWith("TestCase", StringComparison.Ordinal);
    }

    private static string ReportedClass(string value)
    {
        if (value == null || value.Length > 256)
            return null;
        int nested = value.IndexOf('$');
        return nested < 0 ? value : value[..nested];
    }

    private static string KnownClass(HashSet<string> allowlist, string value)
    {
        string name = ReportedClass(value);
        return allowlist.Contains(name) ? name : null;
    }

    private static List<Entry> ReadDocument(XmlReader reader, string suite, bool includeExceptionType,
        bool reportsFailure, Stopwatch watch, out bool limited, out FailureKind actualKinds, FailureSelection selection = null,
        bool failures = false, bool errors = false)
    {
        var entries = new List<Entry>();
        bool inTestCase = false;
        bool knownCase = false;
        string method = null;
        limited = false;
        actualKinds = FailureKind.None;
        while (true)
        {
            CheckTime(watch);
            if (!reader.Read())
                break;
            CheckTime(watch);
            if (reader.Depth > 32)
                throw new XmlException();
            bool element = reader.NodeType == XmlNodeType.Element && reader.NamespaceURI.Length == 0;
            if (reader.Depth <= 1)
            {
                // Reset on every suite-level sibling and end element, including namespaced nodes.
                inTestCase = reader.Depth == 1 && element && reader.Name == "testcase" && !reader.IsEmptyElement;
                string testcase = inTestCase ? reader.GetAttribute("classname") : null;
                knownCase = inTestCase && suite != null && (selection != null ? testcase == suite : ReportedClass(testcase) == suite);
                method = knownCase && selection != null ? reader.GetAttribute("name") : null;
                continue;
            }
            if (!inTestCase || reader.Depth != 2 || !element || (reader.Name != "failure" && reader.Name != "error"))
                continue;
            if (!reportsFailure)
                throw new XmlException();
            actualKinds |= reader.Name == "failure" ? FailureKind.Failure : FailureKind.Error;

            if (knownCase && (selection == null || (reader.Name == "failure" ? failures : errors)))
            {
                string type = includeExceptionType ? KnownExceptionType(reader.GetAttribute("type")) : null;
                var entry = new Entry(suite, reader.Name, type, "xml")
                {
                    TestMethod = selection?.KnownMethod(suite, method)
                };
                if (entries.Contains(entry))
                    continue;
                if (entries.Count == MaxEntries)
                    limited = true;
                else
                    entries.Add(entry);
            }
        }
        return entries;
    }

    private static string KnownExceptionType(string type) => type switch
    {
        "org.opentest4j.AssertionFailedError" or "org.opentest4j.MultipleFailuresError" or
        "java.lang.AssertionError" or "java.lang.IllegalArgumentException" or "java.lang.IllegalStateException" or
        "java.lang.NullPointerException" or "java.lang.InterruptedException" or "java.io.IOException" or
        "java.util.concurrent.TimeoutException" => type,
        _ => null
    };

    internal sealed record Entry(string TestClass, string Kind, string ExceptionType, string Source)
    {
        [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
        public string TestMethod { get; init; }
    }
    internal sealed record ReportCounts(string Status, int SeenReports, int ReadReports, int ReportsWithFailures,
        int ReportsWithErrors, [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] int HeaderOnlyReports,
        [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] int UnverifiedHeaders);
    internal sealed record TestFailure(string TestClass, string Kind,
        [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string TestMethod);
    internal sealed record TestFailures(string Status, bool EntriesLimited, List<TestFailure> Entries,
        [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string RosterUnavailableReason,
        [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] RunTotals MavenTotals);
    internal enum RosterReason { None, LaunchUnverified, SnapshotUnavailable, SnapshotTimeLimit, CheckoutUnavailable, CheckoutMismatch }
    internal sealed record ReportEvidence(ReportCounts Counts, TestFailures Failures);
    internal sealed record Result(string Status, int SeenReports, int ReadReports, int InvalidReports,
        int OversizedReports, int StaleReports, int UnlistedReports, int UnreadableReports,
        int UnverifiedReports, bool EntriesLimited, List<Entry> Entries)
    {
        internal ReportCounts Counts { get; init; }
        internal RosterReason UnavailableRosterReason { get; init; }
        internal RunTotals Totals { get; init; }
    }
    private sealed class DeadlineReached : Exception { }

    private sealed class ScanResult
    {
        internal readonly List<Entry> XmlEntries = new List<Entry>();
        internal int RemainingBytes = MaxTotalReportBytes;
        internal int SeenReports, ReadReports, InvalidReports, OversizedReports, StaleReports, UnlistedReports, UnreadableReports, UnverifiedReports;
        internal int ReportsWithFailures, ReportsWithErrors;
        internal int HeaderOnlyReports, UnverifiedHeaders;
        internal bool EntriesLimited, InputLimited;

        internal void Add(Entry entry)
        {
            if (XmlEntries.Contains(entry))
                return;
            if (XmlEntries.Count == MaxEntries)
                EntriesLimited = true;
            else
                XmlEntries.Add(entry);
        }

        internal Result Finish(string status, FailureObservation[] hints)
        {
            foreach (var hint in hints)
            {
                if (IsSafeClass(hint.TestClass) && !XmlEntries.Exists(entry => entry.TestClass == hint.TestClass))
                    Add(new Entry(hint.TestClass, "test_failure", null, "maven-progress"));
            }
            return new Result(status, SeenReports, ReadReports, InvalidReports, OversizedReports, StaleReports,
                UnlistedReports, UnreadableReports, UnverifiedReports, EntriesLimited, XmlEntries)
            {
                Counts = new ReportCounts(status, SeenReports, ReadReports, ReportsWithFailures, ReportsWithErrors,
                    HeaderOnlyReports, UnverifiedHeaders)
            };
        }
    }
}
