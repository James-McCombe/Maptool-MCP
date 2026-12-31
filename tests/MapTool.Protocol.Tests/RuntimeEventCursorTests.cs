// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class RuntimeEventCursorTests
{
    [TestMethod]
    public void DeduplicatesAndReportsSkippedSequences()
    {
        var cursor = new RuntimeEventCursor("owner", 4);
        Assert.AreEqual(5L, cursor.Accept(Frame(5)).Single().GetProperty("sequence").GetInt64());
        Assert.IsEmpty(cursor.Accept(Frame(5)).ToArray());
        var batch = cursor.Accept(Frame(8)).ToArray();
        Assert.AreEqual(2, batch.Length);
        AssertGap(batch[0], 6, 7, "controller_buffer_overflow");
        Assert.AreEqual(8L, batch[1].GetProperty("sequence").GetInt64());
        Assert.IsEmpty(cursor.Accept(Frame(6)).ToArray());
        Assert.AreEqual(9L, cursor.Accept(Frame(9)).Single().GetProperty("sequence").GetInt64());
    }

    [TestMethod]
    public void PreservesOwnerGapAndIdentifiesEarlierLocalLoss()
    {
        var cursor = new RuntimeEventCursor("owner", 1);
        var gap = Frame(7, "event_gap", 4);
        var batch = cursor.Accept(gap).ToArray();
        Assert.AreEqual(2, batch.Length);
        AssertGap(batch[0], 2, 3, "controller_buffer_overflow");
        AssertGap(batch[1], 4, 7, "owner_buffer_overflow");
        Assert.IsEmpty(cursor.Accept(gap).ToArray());
        Assert.AreEqual(8L, cursor.Accept(Frame(8)).Single().GetProperty("sequence").GetInt64());
    }

    [TestMethod]
    public void RejectsEventsFromAReplacementRuntime()
    {
        var cursor = new RuntimeEventCursor("owner", 4);
        Assert.ThrowsExactly<IOException>(() => cursor.Accept(Frame(1, runtime: "restarted")).ToArray());
    }

    private static JsonElement Frame(long sequence, string type = "operation_started", long from = 0, string runtime = "owner") =>
        JsonSerializer.SerializeToElement(new { version = 1, runtimeId = runtime, sequence, type,
            data = new { fromSequence = from, toSequence = sequence } });

    private static void AssertGap(JsonElement frame, long from, long to, string reason)
    {
        Assert.AreEqual("event_gap", frame.GetProperty("type").GetString());
        Assert.AreEqual(to, frame.GetProperty("sequence").GetInt64());
        var data = frame.GetProperty("data");
        Assert.AreEqual(from, data.GetProperty("fromSequence").GetInt64());
        Assert.AreEqual(to, data.GetProperty("toSequence").GetInt64());
        Assert.AreEqual(reason, data.GetProperty("reason").GetString());
    }
}
