// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using Google.Protobuf;
using MapTool.Protocol.Snapshots;

namespace MapTool.ConsoleApp;

public static class ReconciliationConsolePrinter
{
    public static void Print(MapCacheComparison result)
    {
        Console.WriteLine($"Map {result.MapId}: {result.Differences.Count} differences; authoritative map reconciled.");
        foreach (var difference in result.Differences)
        {
            var coverage = difference.IncrementallyTracked ? "tracked" : "no incremental handler";
            Console.WriteLine($"  {difference.Field} ({coverage}): {Format(difference.Cached)} -> {Format(difference.Authoritative)}");
        }
    }

    private static string Format(object? value)
    {
        if (value is null) return "<absent>";
        if (value is IMessage message && message.CalculateSize() > WatchConsoleFormatter.PropertyDisplayLimit)
            return $"[{message.Descriptor.Name}: {message.CalculateSize()} protobuf bytes]";
        var text = value is string raw ? raw : value.ToString() ?? "";
        return text.Length > WatchConsoleFormatter.PropertyDisplayLimit
            ? $"[large value: {text.Length} UTF-16 code units]"
            : JsonSerializer.Serialize(text);
    }
}
