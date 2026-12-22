using System;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.IO;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading;
using System.Threading.Tasks;

public enum MavenLaunchRejection
{
    None, MavenArguments, LauncherEnvironment, ProjectDirectory, ProjectConfiguration,
    JvmConfiguration, RcPolicy, UserProfile, RcHook, ConfigurationUnavailable
}

public sealed class WindowsRegressionDiagnostics
{
    private const int ChunkSize = 64 * 1024;
    // Leave time for output within the supervisor's existing 1,000 ms final-record flush window.
    private const int ReportCountsWindowMilliseconds = 900;
    private static readonly JsonSerializerOptions SummaryJson = new JsonSerializerOptions { PropertyNamingPolicy = JsonNamingPolicy.CamelCase };
    private readonly BlockingCollection<Chunk> chunks = new BlockingCollection<Chunk>(256);
    private readonly ConcurrentQueue<Snapshot> snapshots = new ConcurrentQueue<Snapshot>();
    private readonly AutoResetEvent pending = new AutoResetEvent(false);
    private readonly ManualResetEventSlim finished = new ManualResetEventSlim(false);
    private readonly string repository, runId, shard, artifact, stepOutput;
    private readonly int deadlineSeconds;
    private int readers = 2;
    private long droppedStdout, droppedStderr;
    private bool publishedArtifact;
    private DateTime startedUtc;
    private SurefireFailureSummary.LaunchRoster launchRoster;
    private SurefireFailureSummary.RosterReason launchRosterReason = SurefireFailureSummary.RosterReason.LaunchUnverified;
    private MavenLaunchRejection launchRejection;

    public WindowsRegressionDiagnostics(string repository, string runId, string shard, int deadlineSeconds, string stepOutput)
    {
        this.repository = repository;
        this.runId = runId;
        this.shard = shard;
        this.deadlineSeconds = deadlineSeconds;
        this.stepOutput = stepOutput;
        artifact = $"target/ci-full-diagnostics/{runId}/ci-full-diagnostics.jsonl";
    }

    public void Start(Process process)
    {
        startedUtc = DateTime.UtcNow;
        var stdout = process.StandardOutput.BaseStream;
        var stderr = process.StandardError.BaseStream;
        StartBackground(() => ReadPipe(stdout, false));
        StartBackground(() => ReadPipe(stderr, true));
        StartBackground(Collect);
    }

    public string PrepareMavenSelection()
    {
        launchRoster = SurefireFailureSummary.LaunchRoster.Capture(repository,
            () => PreparePrivateDirectory($"rei-ci-selection-{runId}"), out launchRosterReason);
        return launchRoster?.Path;
    }

    // Keep the private file leased until the Maven job has been closed.
    public Task ReleaseMavenSelection() => launchRoster == null ? null : Task.Run(launchRoster.Dispose);

    public void RecordMavenLaunchRejection(MavenLaunchRejection reason) => launchRejection = reason;

    public void Post(string phase, long elapsedMs, long mavenMs, WindowsRegressionJob.Accounting? stats,
        uint? finalActiveProcesses, int? mavenExitCode, string cleanup, int? exitCode)
    {
        snapshots.Enqueue(new Snapshot(DateTimeOffset.UtcNow, Stopwatch.GetTimestamp(), phase, elapsedMs, mavenMs, stats,
            finalActiveProcesses, mavenExitCode, cleanup, exitCode));
        pending.Set();
    }

    public bool WaitForFinalRecord(int milliseconds) => finished.Wait(milliseconds);

    private static void StartBackground(ThreadStart action) => new Thread(action) { IsBackground = true }.Start();

    private void ReadPipe(Stream pipe, bool stderr)
    {
        try
        {
            var buffer = new byte[ChunkSize];
            bool dropping = false;
            int length;
            while ((length = pipe.Read(buffer, 0, buffer.Length)) != 0)
            {
                // Keep a contiguous prefix if the sink falls behind. The pipe stays drained.
                if (!dropping && chunks.TryAdd(new Chunk(stderr, buffer.AsSpan(0, length).ToArray())))
                {
                    pending.Set();
                    continue;
                }
                dropping = true;
                CountDropped(stderr, length);
            }
        }
        catch (Exception)
        {
            // Read failures never escape a background thread.
        }
        finally
        {
            Interlocked.Decrement(ref readers);
            pending.Set();
        }
    }

    private void Collect()
    {
        try
        {
            var rawDirectory = Optional(() => PreparePrivateDirectory($"rei-ci-full-{runId}"));
            using var stdout = Optional(() => OpenLog(rawDirectory, "stdout.log"));
            using var stderr = Optional(() => OpenLog(rawDirectory, "stderr.log"));
            var progress = stdout == null ? null : Optional(() =>
                new SurefireProgress(Path.Combine(rawDirectory, "stdout.log"), Path.Combine(repository, "src/test/java"),
                    trackFailures: shard is "A" or "B", checkDefaultTestName: shard == "B"));
            var artifactPath = Path.Combine(repository, artifact);
            Optional(() => Directory.CreateDirectory(Path.GetDirectoryName(artifactPath)));
            bool stdoutWritable = stdout != null;
            bool stderrWritable = stderr != null;
            Snapshot final = null;
            while (true)
            {
                while (snapshots.TryDequeue(out var sample))
                {
                    if (sample.Phase == "finished")
                        final = sample;
                    else
                        Report(artifactPath, sample, progress);
                }

                // Bound the work between progress samples even with continuous output.
                int written = 0;
                while (written < 64 && chunks.TryTake(out var chunk))
                {
                    if (chunk.Stderr)
                        stderrWritable = WriteChunk(stderr, stderrWritable, chunk);
                    else
                        stdoutWritable = WriteChunk(stdout, stdoutWritable, chunk);
                    written++;
                }
                if (final != null && Volatile.Read(ref readers) == 0 && chunks.Count == 0)
                {
                    if (Report(artifactPath, final, progress) && shard == "B" && final.ExitCode is int code && code != 0)
                        ReportCounts(artifactPath, final, progress);
                    return;
                }
                if (written == 0)
                    pending.WaitOne();
            }
        }
        catch (Exception)
        {
            // The supervisor has no dependency on diagnostic storage or reporting.
        }
        finally
        {
            finished.Set();
        }
    }

    private static string PreparePrivateDirectory(string name)
    {
        using var identity = WindowsIdentity.GetCurrent();
        var user = identity.User;
        var acl = new DirectorySecurity();
        acl.SetOwner(user);
        acl.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        var principals = new[]
        {
            user,
            new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null),
            new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null)
        };
        foreach (var principal in principals)
        {
            acl.AddAccessRule(new FileSystemAccessRule(principal, FileSystemRights.FullControl,
                InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit,
                PropagationFlags.None, AccessControlType.Allow));
        }
        var directory = new DirectoryInfo(Path.Combine(Path.GetTempPath(), name));
        if (directory.Exists)
            throw new IOException("The raw log directory already exists.");
        FileSystemAclExtensions.Create(directory, acl);
        return directory.FullName;
    }

    private static FileStream OpenLog(string directory, string name) =>
        directory == null ? null : new FileStream(Path.Combine(directory, name), FileMode.CreateNew,
            FileAccess.Write, FileShare.Read, bufferSize: 1);

    private bool WriteChunk(FileStream file, bool writable, Chunk chunk)
    {
        if (writable)
        {
            try
            {
                file.Write(chunk.Bytes);
                return true;
            }
            catch (Exception) { }
        }
        CountDropped(chunk.Stderr, chunk.Bytes.Length);
        return false;
    }

    private void CountDropped(bool stderr, int length)
    {
        if (stderr)
            Interlocked.Add(ref droppedStderr, length);
        else
            Interlocked.Add(ref droppedStdout, length);
    }

    private bool Report(string path, Snapshot sample, SurefireProgress progress)
    {
        bool? readable = null;
        if (progress != null)
        {
            readable = false;
            try
            {
                progress.Sample();
                readable = progress.ReadAvailable;
            }
            catch (Exception) { }
        }
        var stats = sample.Stats;
        string json = JsonSerializer.Serialize(new
        {
            timestampUtc = sample.TimestampUtc.ToString("o"),
            shard,
            phase = sample.Phase,
            elapsedMs = sample.ElapsedMs,
            mavenMs = sample.MavenMs,
            deadlineSeconds,
            completedSuites = progress?.CompletedSuites,
            completedTests = progress?.CompletedTests,
            lastStarted = progress?.LastStarted,
            lastCompleted = progress?.LastCompleted,
            skippedStdoutBytes = progress?.SkippedBytes,
            skippedLongLines = progress?.SkippedLongLines,
            stdoutReadable = readable,
            droppedRawStdoutBytes = Interlocked.Read(ref droppedStdout),
            droppedRawStderrBytes = Interlocked.Read(ref droppedStderr),
            activeProcesses = sample.FinalActiveProcesses ?? stats?.ActiveProcesses,
            cpuMs = stats.HasValue ? (stats.Value.UserTime + stats.Value.KernelTime) / 10000 : (long?)null,
            readBytes = stats?.Io.ReadBytes,
            writeBytes = stats?.Io.WriteBytes,
            mavenExitCode = sample.MavenExitCode,
            cleanup = sample.Cleanup,
            exitCode = sample.ExitCode
        });
        if (shard == "B" && sample.Phase == "starting" && launchRejection != MavenLaunchRejection.None && Enum.IsDefined(launchRejection))
        {
            var starting = JsonNode.Parse(json).AsObject();
            starting["mavenLaunchRejection"] = JsonNamingPolicy.SnakeCaseLower.ConvertName(launchRejection.ToString());
            json = starting.ToJsonString();
        }
        if (shard == "A" && sample.Phase == "finished" && sample.MavenExitCode is int code && code != 0)
        {
            try
            {
                var summary = SurefireFailureSummary.Collect(repository, startedUtc, progress);
                var final = JsonNode.Parse(json).AsObject();
                final["failureSummary"] = JsonSerializer.SerializeToNode(summary, SummaryJson);
                json = final.ToJsonString();
            }
            catch (Exception) { }
        }
        return WriteRecord(path, json);
    }

    private void ReportCounts(string path, Snapshot sample, SurefireProgress progress)
    {
        int remaining = (int)(ReportCountsWindowMilliseconds - Stopwatch.GetElapsedTime(sample.PostedAt).TotalMilliseconds);
        if (remaining <= 0)
            return;
        try
        {
            var evidence = SurefireFailureSummary.CollectReportEvidence(repository, startedUtc, sample.Cleanup == "verified",
                progress, launchRoster, launchRosterReason, remaining);
            string json = JsonSerializer.Serialize(new
            {
                timestampUtc = DateTimeOffset.UtcNow.ToString("o"),
                shard,
                phase = "surefire-report-counts",
                surefireReportCounts = evidence.Counts,
                surefireTestFailures = evidence.Failures
            }, SummaryJson);
            if (Stopwatch.GetElapsedTime(sample.PostedAt).TotalMilliseconds < ReportCountsWindowMilliseconds)
                WriteRecord(path, json);
        }
        catch (Exception) { }
    }

    private bool WriteRecord(string path, string json)
    {
        bool artifactWritten = false;
        try
        {
            File.AppendAllText(path, json + Environment.NewLine);
            artifactWritten = true;
            if (!publishedArtifact && !string.IsNullOrEmpty(stepOutput))
            {
                File.AppendAllText(stepOutput, $"diagnostics-path={artifact}{Environment.NewLine}");
                publishedArtifact = true;
            }
        }
        catch (Exception) { }
        try
        {
            Console.WriteLine(json);
            return artifactWritten;
        }
        catch (Exception) { return false; }
    }

    private static T Optional<T>(Func<T> action) where T : class
    {
        try { return action(); }
        catch (Exception) { return null; }
    }

    private sealed record Chunk(bool Stderr, byte[] Bytes);
    private sealed record Snapshot(DateTimeOffset TimestampUtc, long PostedAt, string Phase, long ElapsedMs, long MavenMs,
        WindowsRegressionJob.Accounting? Stats, uint? FinalActiveProcesses, int? MavenExitCode,
        string Cleanup, int? ExitCode);
}
