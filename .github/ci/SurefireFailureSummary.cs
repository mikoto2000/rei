using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Xml;

internal static class SurefireFailureSummary
{
    private const int MaxReports = 1024;
    private const int MaxReportBytes = 512 * 1024;
    private const int MaxTotalReportBytes = 8 * 1024 * 1024;
    private const int MaxAllowlistBytes = 128 * 1024;
    internal const int MaxEntries = 8;
    private const int ScanMilliseconds = 550;
    private const int WaitMilliseconds = 725;
    private static readonly Regex ClassName = new Regex(
        @"\A[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*\z", RegexOptions.NonBacktracking);

    private static HashSet<string> ReadClassRoster(string repository, DateTime? unchangedSince = null)
    {
        bool strict = unchangedSince.HasValue;
        var classes = new HashSet<string>(strict ? StringComparer.OrdinalIgnoreCase : StringComparer.Ordinal);
        var file = new FileInfo(Path.Combine(repository, ".github", "ci", "java-shard-a.txt"));
        try
        {
            if (!file.Exists || IsReparsePoint(file))
                return strict ? null : classes;
            using var stream = file.Open(FileMode.Open, FileAccess.Read, FileShare.Read);
            if (strict)
            {
                // Read the metadata again after the Windows read handle denies writes and replacement.
                file.Refresh();
                if (!file.Exists || IsReparsePoint(file) || IsReparsePoint(file.Directory) ||
                    IsReparsePoint(file.Directory.Parent) || file.LastWriteTimeUtc >= unchangedSince.Value ||
                    file.CreationTimeUtc >= unchangedSince.Value)
                    return null;
            }
            long length = stream.Length;
            if (length > MaxAllowlistBytes)
                return strict ? null : classes;
            using var reader = strict ? new StreamReader(stream, Encoding.ASCII, detectEncodingFromByteOrderMarks: false) :
                new StreamReader(stream);
            string path;
            while ((path = reader.ReadLine()) != null)
            {
                string name = path.EndsWith(".java", StringComparison.Ordinal) ? path[..^5].Replace('/', '.') : null;
                if (IsSafeClass(name) && (!strict || path == name.Replace('.', '/') + ".java"))
                    classes.Add(name);
                else if (strict)
                    return null;
            }
            if (strict && (classes.Count == 0 || stream.Position != length || stream.Length != length))
                return null;
            return classes;
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        return strict ? null : classes;
    }

    internal static ReportEvidence CollectReportEvidence(string repository, DateTime startedUtc, bool cleanupVerified,
        SurefireProgress progress, int waitMilliseconds)
    {
        var result = cleanupVerified
            ? Collect(repository, startedUtc, progress, countReports: true, waitMilliseconds: waitMilliseconds)
            : new ScanResult().Finish("reports_unavailable", Array.Empty<FailureObservation>());
        var entries = result.Entries.ConvertAll(entry => new TestFailure(entry.TestClass, entry.Kind));
        string status = entries.Count > 0 ? "correlated" : result.RosterUnavailable ? "roster_unavailable" :
            result.Status is "time_limit" or "input_limit" || result.EntriesLimited ? "analysis_limited" : "no_correlated_evidence";
        return new ReportEvidence(result.Counts, new TestFailures(status, result.EntriesLimited, entries));
    }

    internal static Result Collect(string repository, DateTime startedUtc, SurefireProgress progress, bool countReports = false,
        int waitMilliseconds = WaitMilliseconds)
    {
        var candidates = progress?.Failures ?? Array.Empty<FailureObservation>();
        bool hintsLimited = progress?.FailureClassesLimited == true;
        try
        {
            // The allowlist and report reads must not block the supervisor's final record.
            var work = Task.Run(() =>
            {
                var watch = Stopwatch.StartNew();
                var allowlist = countReports ? null : ReadClassRoster(repository);
                if (!countReports)
                    return Scan(repository, startedUtc, allowlist,
                        Array.FindAll(candidates, candidate => allowlist.Contains(candidate.TestClass)), hintsLimited, watch);

                var exclusions = candidates.Length == 0 ? null : ReadClassRoster(repository, unchangedSince: startedUtc);
                var hints = exclusions == null ? Array.Empty<FailureObservation>() :
                    Array.FindAll(candidates, candidate => !exclusions.Contains(candidate.TestClass));
                return Scan(repository, startedUtc, null, hints, hintsLimited, watch) with
                {
                    RosterUnavailable = candidates.Length > 0 && exclusions == null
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

    private static Result Scan(string repository, DateTime startedUtc, HashSet<string> allowlist, FailureObservation[] hints,
        bool hintsLimited, Stopwatch watch)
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
            // A failed class already observed in Maven's progress takes priority over passing reports.
            foreach (var hint in hints)
            {
                string name = $"TEST-{hint.TestClass}.xml";
                if (IsSafeClass(hint.TestClass) && preferred.Add(name))
                {
                    var file = new FileInfo(Path.Combine(reports.FullName, name));
                    if (file.Exists)
                        ReadReport(file, startedUtc, allowlist, watch, result, observation: allowlist == null ? hint : null);
                }
            }
            foreach (var file in reports.EnumerateFiles("TEST-*.xml"))
            {
                CheckTime(watch);
                if (preferred.Contains(file.Name))
                    continue;
                if (result.SeenReports >= MaxReports || result.RemainingBytes < MaxReportBytes)
                    return result.Finish("input_limit", fallbackHints);
                ReadReport(file, startedUtc, allowlist, watch, result);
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

        bool observedFailure = allowlist == null
            ? result.ReportsWithFailures > 0 || result.ReportsWithErrors > 0
            : result.XmlEntries.Count > 0;
        string status = observedFailure ? "failure_reports" :
            result.SeenReports == 0 ? "no_report_xml" :
            result.ReadReports == 0 ? "no_usable_reports" : "no_failed_test_observed";
        return result.Finish(status, fallbackHints);
    }

    private static bool IsReparsePoint(FileSystemInfo entry) => (entry.Attributes & FileAttributes.ReparsePoint) != 0;

    private static void CheckTime(Stopwatch watch)
    {
        if (watch.ElapsedMilliseconds >= ScanMilliseconds)
            throw new DeadlineReached();
    }

    private static void ReadReport(FileInfo file, DateTime startedUtc, HashSet<string> allowlist,
        Stopwatch watch, ScanResult result, FailureObservation? observation = null)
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
            using var stream = file.Open(FileMode.Open, FileAccess.Read, FileShare.Read);
            if (stream.Length > MaxReportBytes)
            {
                result.OversizedReports++;
                return;
            }
            try
            {
                using var reader = XmlReader.Create(stream, new XmlReaderSettings
                {
                    DtdProcessing = DtdProcessing.Prohibit,
                    XmlResolver = null,
                    MaxCharactersInDocument = MaxReportBytes,
                    IgnoreComments = true,
                    IgnoreProcessingInstructions = true
                });
                if (reader.MoveToContent() != XmlNodeType.Element || reader.Name != "testsuite" ||
                    reader.NamespaceURI.Length != 0 || !TryCount(reader.GetAttribute("failures"), out bool failures) ||
                    !TryCount(reader.GetAttribute("errors"), out bool errors))
                {
                    result.InvalidReports++;
                    return;
                }

                // The header does not establish that the report is complete, even with zero failures.
                bool reportsFailure = failures || errors;
                string observedClass = observation?.TestClass;
                string suite = allowlist != null ? KnownClass(allowlist, reader.GetAttribute("name")) :
                    observedClass != null && ReportedClass(reader.GetAttribute("name")) == observedClass ? observedClass : null;
                var entries = ReadDocument(reader, suite, includeExceptionType: allowlist != null, reportsFailure, watch, out bool limited);
                if (allowlist != null && reportsFailure && suite == null)
                {
                    result.UnlistedReports++;
                    return;
                }
                result.ReadReports++;
                if (allowlist == null)
                {
                    result.ReportsWithFailures += failures ? 1 : 0;
                    result.ReportsWithErrors += errors ? 1 : 0;
                    // B requires agreement on both the class and the kind.
                    var kinds = observation?.Kinds ?? FailureKind.None;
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

    private static bool TryCount(string value, out bool positive)
    {
        bool valid = int.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out int count);
        positive = count > 0;
        return valid;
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
        bool reportsFailure, Stopwatch watch, out bool limited)
    {
        var entries = new List<Entry>();
        bool inTestCase = false;
        bool knownCase = false;
        limited = false;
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
                knownCase = inTestCase && suite != null && ReportedClass(reader.GetAttribute("classname")) == suite;
                continue;
            }
            if (!inTestCase || reader.Depth != 2 || !element || (reader.Name != "failure" && reader.Name != "error"))
                continue;
            if (!reportsFailure)
                throw new XmlException();

            if (knownCase)
            {
                string type = includeExceptionType ? KnownExceptionType(reader.GetAttribute("type")) : null;
                var entry = new Entry(suite, reader.Name, type, "xml");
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

    internal sealed record Entry(string TestClass, string Kind, string ExceptionType, string Source);
    internal sealed record ReportCounts(string Status, int SeenReports, int ReadReports, int ReportsWithFailures,
        int ReportsWithErrors);
    internal sealed record TestFailure(string TestClass, string Kind);
    internal sealed record TestFailures(string Status, bool EntriesLimited, List<TestFailure> Entries);
    internal sealed record ReportEvidence(ReportCounts Counts, TestFailures Failures);
    internal sealed record Result(string Status, int SeenReports, int ReadReports, int InvalidReports,
        int OversizedReports, int StaleReports, int UnlistedReports, int UnreadableReports,
        int UnverifiedReports, bool EntriesLimited, List<Entry> Entries)
    {
        internal ReportCounts Counts { get; init; }
        internal bool RosterUnavailable { get; init; }
    }
    private sealed class DeadlineReached : Exception { }

    private sealed class ScanResult
    {
        internal readonly List<Entry> XmlEntries = new List<Entry>();
        internal int RemainingBytes = MaxTotalReportBytes;
        internal int SeenReports, ReadReports, InvalidReports, OversizedReports, StaleReports, UnlistedReports, UnreadableReports, UnverifiedReports;
        internal int ReportsWithFailures, ReportsWithErrors;
        internal bool EntriesLimited;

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
                Counts = new ReportCounts(status, SeenReports, ReadReports, ReportsWithFailures, ReportsWithErrors)
            };
        }
    }
}
