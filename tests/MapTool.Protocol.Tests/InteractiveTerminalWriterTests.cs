// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Collections.Concurrent;
using System.Text;
using System.Text.Json;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class InteractiveTerminalWriterTests
{
    [TestMethod]
    public async Task ConcurrentStdoutAndStderrRecordsRemainComplete()
    {
        var characters = new ConcurrentQueue<char>();
        var gate = new object();
        var stdout = new InteractiveTerminalWriter(new CharacterWriter(characters), gate);
        var stderr = new InteractiveTerminalWriter(new CharacterWriter(characters), gate);
        using var start = new ManualResetEventSlim();

        Task WriteRecords(TextWriter writer, string source) => Task.Run(() =>
        {
            start.Wait();
            for (int index = 0; index < 100; index++)
                writer.WriteLine(JsonSerializer.Serialize(new { source, index }));
        });

        var events = WriteRecords(stdout, "runtime_event");
        var lifecycle = WriteRecords(stderr, "maptool_lifecycle");
        start.Set();
        await Task.WhenAll(events, lifecycle);

        var lines = new string(characters.ToArray()).Split('\n', StringSplitOptions.RemoveEmptyEntries);
        Assert.HasCount(200, lines);
        var seen = new HashSet<string>();
        foreach (var line in lines)
        {
            using var record = JsonDocument.Parse(line);
            var source = record.RootElement.GetProperty("source").GetString();
            var index = record.RootElement.GetProperty("index").GetInt32();
            Assert.IsTrue(seen.Add($"{source}:{index}"), "A diagnostic record was duplicated.");
        }
        Assert.HasCount(200, seen);
    }

    private sealed class CharacterWriter(ConcurrentQueue<char> characters) : TextWriter
    {
        public override Encoding Encoding => Encoding.UTF8;

        public override void WriteLine(string? value)
        {
            foreach (char character in value + "\n")
            {
                characters.Enqueue(character);
                Thread.Yield();
            }
        }
    }
}
