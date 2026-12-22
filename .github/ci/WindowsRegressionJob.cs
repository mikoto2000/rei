using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using Microsoft.Win32.SafeHandles;

public sealed class WindowsRegressionJob : IDisposable
{
    private const int BasicAccountingInformation = 1;
    private const int AccountingInformation = 8;
    private const int ExtendedLimitInformation = 9;
    private const uint KillOnJobClose = 0x2000;
    private readonly SafeFileHandle job;

    public WindowsRegressionJob()
    {
        job = CreateJobObject(IntPtr.Zero, null);
        if (job.IsInvalid)
            throw new Win32Exception(Marshal.GetLastWin32Error());
        var limits = new ExtendedLimits();
        limits.Basic.LimitFlags = KillOnJobClose;
        if (!SetInformationJobObject(job, ExtendedLimitInformation, ref limits, Marshal.SizeOf<ExtendedLimits>()))
        {
            int error = Marshal.GetLastWin32Error();
            job.Dispose();
            throw new Win32Exception(error);
        }
    }

    public void Assign(Process process)
    {
        if (!AssignProcessToJobObject(job, process.SafeHandle))
            throw new Win32Exception(Marshal.GetLastWin32Error());
    }

    public Accounting Sample()
    {
        if (!QueryInformationJobObject(job, AccountingInformation, out Accounting stats, Marshal.SizeOf<Accounting>(), IntPtr.Zero))
            throw new Win32Exception(Marshal.GetLastWin32Error());
        return stats;
    }

    public uint ActiveProcesses()
    {
        if (!QueryInformationJobObject(job, BasicAccountingInformation, out BasicAccounting stats,
            Marshal.SizeOf<BasicAccounting>(), IntPtr.Zero))
            throw new Win32Exception(Marshal.GetLastWin32Error());
        return stats.ActiveProcesses;
    }

    public void Terminate()
    {
        if (!TerminateJobObject(job, 124))
            throw new Win32Exception(Marshal.GetLastWin32Error());
    }

    public void Dispose() => job.Dispose();

    [StructLayout(LayoutKind.Sequential)]
    public struct Accounting
    {
        private BasicAccounting basic;
        public long UserTime => basic.UserTime;
        public long KernelTime => basic.KernelTime;
        public uint ActiveProcesses => basic.ActiveProcesses;
        public IoCounters Io;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct BasicAccounting
    {
        public long UserTime;
        public long KernelTime;
        private long periodUserTime, periodKernelTime;
        private uint pageFaults, totalProcesses;
        public uint ActiveProcesses;
        private uint terminatedProcesses;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct IoCounters
    {
        public ulong ReadOperations, WriteOperations, OtherOperations;
        public ulong ReadBytes, WriteBytes, OtherBytes;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct BasicLimits
    {
        public long ProcessTime, JobTime;
        public uint LimitFlags;
        public UIntPtr MinimumWorkingSet, MaximumWorkingSet;
        public uint ActiveProcessLimit;
        public UIntPtr Affinity;
        public uint PriorityClass, SchedulingClass;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ExtendedLimits
    {
        public BasicLimits Basic;
        public IoCounters Io;
        public UIntPtr ProcessMemory, JobMemory, PeakProcessMemory, PeakJobMemory;
    }

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern SafeFileHandle CreateJobObject(IntPtr attributes, string name);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool SetInformationJobObject(SafeFileHandle job, int type, ref ExtendedLimits info, int size);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool AssignProcessToJobObject(SafeFileHandle job, SafeProcessHandle process);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool QueryInformationJobObject(SafeFileHandle job, int type, out Accounting info, int size, IntPtr length);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool QueryInformationJobObject(SafeFileHandle job, int type, out BasicAccounting info, int size, IntPtr length);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool TerminateJobObject(SafeFileHandle job, uint exitCode);
}

public sealed class SurefireProgress
{
    private static readonly Regex AnsiColor = new Regex(@"\x1b\[[0-9;]{0,24}m");
    private static readonly Regex Started = new Regex(@"^\[INFO\] Running (?<type>[\w.$]+)$");
    private static readonly Regex Completed = new Regex(
        @"^\[(?:INFO|WARNING|ERROR)\] Tests run: (?<count>[0-9]{1,8}), Failures: (?<failures>[0-9]+), Errors: (?<errors>[0-9]+), Skipped: [0-9]+, Time elapsed: [0-9.,]+ s(?: <<< (?:FAILURE|ERROR)!)? -- in (?<type>[\w.$]+)$");
    private static readonly Regex FinalTotals = new Regex(
        @"\A\[(?:INFO|WARNING|ERROR)\] Tests run: ([0-9]{1,8}), Failures: ([0-9]{1,8}), Errors: ([0-9]{1,8}), Skipped: ([0-9]{1,8})[ \t]*\z",
        RegexOptions.NonBacktracking);
    private static readonly Regex FinalFailure = new Regex(
        @"\A\[ERROR\][ \t]{2,}([A-Za-z0-9_.$]{1,160})\.[A-Za-z0-9_$]{1,80}(?:[:( \t]|$)",
        RegexOptions.NonBacktracking);
    private readonly string stdout;
    private readonly HashSet<string> sourceClasses = new HashSet<string>(StringComparer.Ordinal);
    private readonly List<FailureObservation> failures = new List<FailureObservation>();
    private readonly bool trackFailures;
    private readonly bool checkDefaultTestName;
    private readonly byte[] block = new byte[256 * 1024];
    private readonly byte[] line = new byte[1024];
    private long offset;
    private int lineLength;
    private bool discardLine;

    public string LastStarted { get; private set; }
    public string LastCompleted { get; private set; }
    public long CompletedSuites { get; private set; }
    public long CompletedTests { get; private set; }
    public long SkippedBytes { get; private set; }
    public long SkippedLongLines { get; private set; }
    public bool ReadAvailable { get; private set; }
    internal FailureObservation[] Failures => failures.ToArray();
    internal bool FailureClassesLimited { get; private set; }
    internal bool KnowsClass(string name) => sourceClasses.Contains(name);

    public SurefireProgress(string stdout, string sourceRoot, bool trackFailures, bool checkDefaultTestName = false)
    {
        this.stdout = stdout;
        this.trackFailures = trackFailures;
        this.checkDefaultTestName = checkDefaultTestName;
        var options = new EnumerationOptions { RecurseSubdirectories = true, AttributesToSkip = FileAttributes.ReparsePoint };
        foreach (string file in Directory.EnumerateFiles(sourceRoot, "*.java", options))
        {
            string relative = Path.GetRelativePath(sourceRoot, file);
            sourceClasses.Add(Path.ChangeExtension(relative, null).Replace(Path.DirectorySeparatorChar, '.'));
        }
    }

    public void Sample()
    {
        try
        {
            using var reader = new FileStream(stdout, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            long backlog = reader.Length - offset;
            if (backlog > block.Length)
            {
                long skip = backlog - block.Length;
                offset += skip;
                SkippedBytes += skip;
                lineLength = 0;
                discardLine = true;
            }
            reader.Position = offset;
            int length = reader.Read(block, 0, block.Length);
            offset += length;
            for (int i = 0; i < length; i++)
            {
                byte next = block[i];
                if (next == '\n')
                {
                    if (!discardLine && lineLength > 0)
                        ObserveLine();
                    lineLength = 0;
                    discardLine = false;
                }
                else if (!discardLine)
                {
                    if (lineLength < line.Length)
                        line[lineLength++] = next;
                    else
                    {
                        SkippedLongLines++;
                        discardLine = true;
                    }
                }
            }
            ReadAvailable = true;
        }
        catch (IOException)
        {
            ReadAvailable = false;
        }
    }

    private void ObserveLine()
    {
        // Only Surefire's Maven records are candidates. Check the class against this checkout.
        if (line[0] != '[' && line[0] != 27)
            return;
        string entry = AnsiColor.Replace(Encoding.UTF8.GetString(line, 0, lineLength), "").TrimEnd('\r');
        var start = Started.Match(entry);
        if (start.Success)
        {
            string name = KnownClass(start);
            if (name != null)
                LastStarted = name;
            return;
        }
        var end = Completed.Match(entry);
        if (!end.Success)
            return;
        string completed = KnownClass(end);
        if (completed == null)
            return;
        LastCompleted = completed;
        if (trackFailures)
            RememberFailure(completed, end);
        CompletedSuites++;
        CompletedTests += int.Parse(end.Groups["count"].Value, System.Globalization.CultureInfo.InvariantCulture);
    }

    private void RememberFailure(string testClass, Match line)
    {
        FailureKind kinds = FailureKind.None;
        if (line.Groups["failures"].Value.Trim('0').Length > 0)
            kinds |= FailureKind.Failure;
        if (line.Groups["errors"].Value.Trim('0').Length > 0)
            kinds |= FailureKind.Error;
        if (kinds == FailureKind.None || (checkDefaultTestName && !SurefireFailureSummary.IsReportableBClass(testClass)))
            return;

        int existing = failures.FindIndex(failure => failure.TestClass == testClass);
        if (existing >= 0)
            failures[existing] = new FailureObservation(testClass, failures[existing].Kinds | kinds);
        else if (failures.Count == SurefireFailureSummary.MaxEntries)
            FailureClassesLimited = true;
        else
            failures.Add(new FailureObservation(testClass, kinds));
    }

    private string KnownClass(Match entry)
    {
        // Report nested suites under their source class, without reproducing the suffix from output.
        string name = entry.Groups["type"].Value.Split('$')[0];
        return sourceClasses.Contains(name) ? name : null;
    }

    internal FailureTail ReadFailureTail()
    {
        var hints = new List<string>();
        try
        {
            using var stream = new FileStream(stdout, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            int length = (int)Math.Min(stream.Length, block.Length);
            stream.Position = stream.Length - length;
            bool truncated = stream.Position != 0;
            stream.ReadExactly(block.AsSpan(0, length));
            string tail = Encoding.UTF8.GetString(block, 0, length);
            int first = truncated ? tail.IndexOf('\n') + 1 : 0;
            int last = tail.LastIndexOf('\n');
            if (last < first || (truncated && first == 0))
                return new FailureTail(new RunTotals("unobserved"), hints);
            using var lines = new StringReader(tail[first..last]);
            RunTotals totals = null;
            bool inFailures = false;
            string line;
            while ((line = lines.ReadLine()) != null)
            {
                if (line.Length > 1024)
                    continue;
                string entry = AnsiColor.Replace(line, "").TrimEnd('\r');
                var final = FinalTotals.Match(entry);
                if (final.Success)
                {
                    int tests = int.Parse(final.Groups[1].Value);
                    int failed = int.Parse(final.Groups[2].Value);
                    int errors = int.Parse(final.Groups[3].Value);
                    int skipped = int.Parse(final.Groups[4].Value);
                    totals = totals != null || failed + errors + skipped > tests
                        ? new RunTotals("ambiguous") : new RunTotals("observed", tests, failed, errors, skipped);
                }
                if (entry is "[ERROR] Failures:" or "[ERROR] Errors:")
                {
                    inFailures = true;
                    continue;
                }
                var row = inFailures && hints.Count < SurefireFailureSummary.MaxEntries ? FinalFailure.Match(entry) : Match.Empty;
                inFailures = row.Success;
                if (row.Success)
                {
                    string name = row.Groups[1].Value;
                    if (!hints.Contains(name))
                        hints.Add(name);
                }
            }
            return new FailureTail(totals ?? new RunTotals("unobserved"), hints);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            return new FailureTail(new RunTotals("unavailable"), hints);
        }
    }

    internal string ResolveFailureClass(string shortName)
    {
        if (KnowsClass(shortName))
            return shortName;
        if (shortName.Contains('.') || shortName.Contains('$'))
            return null;
        string result = null;
        foreach (var name in sourceClasses)
        {
            if (!name.EndsWith("." + shortName, StringComparison.Ordinal))
                continue;
            if (result != null)
                return null;
            result = name;
        }
        return result;
    }
}

internal sealed record RunTotals(string Status, int? Tests = null, int? Failures = null, int? Errors = null, int? Skipped = null);
internal sealed record FailureTail(RunTotals Totals, List<string> Hints);

[Flags]
internal enum FailureKind { None = 0, Failure = 1, Error = 2 }

internal readonly record struct FailureObservation(string TestClass, FailureKind Kinds);
