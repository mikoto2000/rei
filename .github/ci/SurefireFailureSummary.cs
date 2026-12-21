using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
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

    private static HashSet<string> ReadClassAllowlist(string repository)
    {
        var classes = new HashSet<string>(StringComparer.Ordinal);
        var file = new FileInfo(Path.Combine(repository, ".github", "ci", "java-shard-a.txt"));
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
                if (!path.EndsWith(".java", StringComparison.Ordinal))
                    continue;
                string name = path[..^5].Replace('/', '.');
                if (IsSafeClass(name))
                    classes.Add(name);
            }
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        return classes;
    }

    internal static ReportCounts CollectReportCounts(string repository, DateTime startedUtc, bool cleanupVerified, int waitMilliseconds) =>
        cleanupVerified ? Collect(repository, startedUtc, null, countOnly: true, waitMilliseconds: waitMilliseconds).Counts :
            new ReportCounts("reports_unavailable", 0, 0, 0, 0);

    internal static Result Collect(string repository, DateTime startedUtc, SurefireProgress progress, bool countOnly = false,
        int waitMilliseconds = WaitMilliseconds)
    {
        var candidates = progress?.FailureClasses ?? Array.Empty<string>();
        bool hintsLimited = progress?.FailureClassesLimited == true;
        try
        {
            // The allowlist and report reads must not block the supervisor's final record.
            var work = Task.Run(() =>
            {
                var watch = Stopwatch.StartNew();
                var allowlist = countOnly ? null : ReadClassAllowlist(repository);
                var hints = countOnly ? Array.Empty<string>() : Array.FindAll(candidates, allowlist.Contains);
                return Scan(repository, startedUtc, allowlist, hints, hintsLimited, watch);
            });
            if (work.Wait(Math.Min(WaitMilliseconds, waitMilliseconds)))
                return work.Result;
            return new ScanResult().Finish("time_limit", Array.Empty<string>());
        }
        catch (Exception)
        {
            return new ScanResult().Finish("reports_unavailable", Array.Empty<string>());
        }
    }

    private static Result Scan(string repository, DateTime startedUtc, HashSet<string> allowlist, string[] hints,
        bool hintsLimited, Stopwatch watch)
    {
        var result = new ScanResult { EntriesLimited = hintsLimited };
        var target = new DirectoryInfo(Path.Combine(repository, "target"));
        var reports = new DirectoryInfo(Path.Combine(target.FullName, "surefire-reports"));
        if (!target.Exists || !reports.Exists)
            return result.Finish("reports_missing", hints);
        if (IsReparsePoint(target) || IsReparsePoint(reports))
            return result.Finish("reports_unavailable", hints);

        try
        {
            var preferred = new HashSet<string>(StringComparer.Ordinal);
            // A failed class already observed in Maven's progress takes priority over passing reports.
            foreach (string hint in hints)
            {
                string name = $"TEST-{hint}.xml";
                if (IsSafeClass(hint) && preferred.Add(name))
                {
                    var file = new FileInfo(Path.Combine(reports.FullName, name));
                    if (file.Exists)
                        ReadReport(file, startedUtc, allowlist, watch, result);
                }
            }
            foreach (var file in reports.EnumerateFiles("TEST-*.xml"))
            {
                CheckTime(watch);
                if (preferred.Contains(file.Name))
                    continue;
                if (result.SeenReports >= MaxReports || result.RemainingBytes < MaxReportBytes)
                    return result.Finish("input_limit", hints);
                ReadReport(file, startedUtc, allowlist, watch, result);
            }
        }
        catch (DeadlineReached)
        {
            return result.Finish("time_limit", hints);
        }
        catch (IOException)
        {
            return result.Finish("reports_unavailable", hints);
        }
        catch (UnauthorizedAccessException)
        {
            return result.Finish("reports_unavailable", hints);
        }

        bool observedFailure = allowlist == null
            ? result.ReportsWithFailures > 0 || result.ReportsWithErrors > 0
            : result.XmlEntries.Count > 0;
        string status = observedFailure ? "failure_reports" :
            result.SeenReports == 0 ? "no_report_xml" :
            result.ReadReports == 0 ? "no_usable_reports" : "no_failed_test_observed";
        return result.Finish(status, hints);
    }

    private static bool IsReparsePoint(FileSystemInfo entry) => (entry.Attributes & FileAttributes.ReparsePoint) != 0;

    private static void CheckTime(Stopwatch watch)
    {
        if (watch.ElapsedMilliseconds >= ScanMilliseconds)
            throw new DeadlineReached();
    }

    private static void ReadReport(FileInfo file, DateTime startedUtc, HashSet<string> allowlist,
        Stopwatch watch, ScanResult result)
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
                string suite = allowlist == null ? null : KnownClass(allowlist, reader.GetAttribute("name"));
                var entries = ReadDocument(reader, suite, allowlist, reportsFailure, watch, out bool limited);
                if (allowlist != null && reportsFailure && suite == null)
                {
                    result.UnlistedReports++;
                    return;
                }
                result.ReadReports++;
                if (allowlist == null)
                {
                    // Count complete reports without reading any suite, test or exception identifiers.
                    result.ReportsWithFailures += failures ? 1 : 0;
                    result.ReportsWithErrors += errors ? 1 : 0;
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

    private static string KnownClass(HashSet<string> allowlist, string value)
    {
        if (value == null || value.Length > 256)
            return null;
        int nested = value.IndexOf('$');
        string name = nested < 0 ? value : value[..nested];
        return allowlist.Contains(name) ? name : null;
    }

    private static List<Entry> ReadDocument(XmlReader reader, string suite, HashSet<string> allowlist,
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
                knownCase = inTestCase && suite != null && KnownClass(allowlist, reader.GetAttribute("classname")) == suite;
                continue;
            }
            if (!inTestCase || reader.Depth != 2 || !element || (reader.Name != "failure" && reader.Name != "error"))
                continue;
            if (!reportsFailure)
                throw new XmlException();

            if (knownCase)
            {
                var entry = new Entry(suite, reader.Name, KnownExceptionType(reader.GetAttribute("type")), "xml");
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
    internal sealed record Result(string Status, int SeenReports, int ReadReports, int InvalidReports,
        int OversizedReports, int StaleReports, int UnlistedReports, int UnreadableReports,
        int UnverifiedReports, bool EntriesLimited, List<Entry> Entries)
    {
        internal ReportCounts Counts { get; init; }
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

        internal Result Finish(string status, string[] hints)
        {
            foreach (var hint in hints)
            {
                if (IsSafeClass(hint) && !XmlEntries.Exists(entry => entry.TestClass == hint))
                    Add(new Entry(hint, "test_failure", null, "maven-progress"));
            }
            return new Result(status, SeenReports, ReadReports, InvalidReports, OversizedReports, StaleReports,
                UnlistedReports, UnreadableReports, UnverifiedReports, EntriesLimited, XmlEntries)
            {
                Counts = new ReportCounts(status, SeenReports, ReadReports, ReportsWithFailures, ReportsWithErrors)
            };
        }
    }
}
