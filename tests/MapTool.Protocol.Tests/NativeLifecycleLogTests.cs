// SPDX-License-Identifier: AGPL-3.0-or-later
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
[DoNotParallelize]
public sealed class NativeLifecycleLogTests
{
    [TestMethod]
    public void StalledStderrDoesNotLoseDurableEventsOrBlockLaterWrites()
    {
        var path = Path.Combine(Path.GetTempPath(), $"maptool-lifecycle-{Guid.NewGuid():N}.jsonl");
        var log = new NativeLifecycleLog(path, Guid.NewGuid().ToString("N"), Environment.ProcessId);
        using var blocker = new BlockingTextWriter();
        var previousError = Console.Error;
        try
        {
            Console.SetError(blocker);
            var stopwatch = System.Diagnostics.Stopwatch.StartNew();
            log.Write("blocked_forward", new { value = 1 });
            stopwatch.Stop();
            Assert.IsTrue(blocker.Entered.Wait(TimeSpan.FromSeconds(3)), "The stderr writer was not reached.");
            Assert.IsTrue(stopwatch.Elapsed < TimeSpan.FromSeconds(3), $"Write took {stopwatch.Elapsed}.");
            StringAssert.Contains(File.ReadAllText(path), "blocked_forward");

            stopwatch.Restart();
            log.Write("after_stall", new { value = 2 });
            stopwatch.Stop();
            Assert.IsTrue(stopwatch.Elapsed < TimeSpan.FromSeconds(3), $"Subsequent Write took {stopwatch.Elapsed}.");
            var records = File.ReadAllLines(path);
            Assert.HasCount(2, records);
            StringAssert.Contains(records[1], "after_stall");
        }
        finally
        {
            blocker.Release.Set();
            blocker.Completed.Wait(TimeSpan.FromSeconds(3));
            Console.SetError(previousError);
            try { File.Delete(path); } catch (IOException) { }
        }
    }

    [TestMethod]
    public void StorageFailureStillForwardsStderr()
    {
        var path = Path.Combine(Path.GetTempPath(), $"maptool-lifecycle-{Guid.NewGuid():N}");
        Directory.CreateDirectory(path);
        using var capture = new StringWriter();
        var previousError = Console.Error;
        try
        {
            Console.SetError(capture);
            var log = new NativeLifecycleLog(path, Guid.NewGuid().ToString("N"), Environment.ProcessId);
            log.Write("storage_failure", new { value = 1 });
            StringAssert.Contains(capture.ToString(), "storage_failure");
        }
        finally
        {
            Console.SetError(previousError);
            Directory.Delete(path);
        }
    }

    private sealed class BlockingTextWriter : TextWriter
    {
        private readonly ManualResetEventSlim released = new(false);
        internal ManualResetEventSlim Entered { get; } = new(false);
        internal ManualResetEventSlim Completed { get; } = new(false);
        internal ManualResetEventSlim Release => released;
        public override System.Text.Encoding Encoding => System.Text.Encoding.UTF8;

        public override void WriteLine(string? value)
        {
            Entered.Set();
            try { released.Wait(); }
            finally { Completed.Set(); }
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                Entered.Dispose();
                Completed.Dispose();
                released.Dispose();
            }
            base.Dispose(disposing);
        }
    }
}
