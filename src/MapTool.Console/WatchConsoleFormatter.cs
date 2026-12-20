// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.ConsoleApp;

/// <summary>Formats already processed observations. Filtering here never changes the cache.</summary>
public sealed class WatchConsoleFormatter(bool verbose = false)
{
    public const int PropertyDisplayLimit = 256;

    public string? Format(CampaignObservation observation)
    {
        if (observation.Warning) return observation.Description;
        if (!verbose && (observation.Unchanged || IsMovementPreview(observation.Message))) return null;
        var description = observation.Description;
        if (observation.Properties.Count > 0)
        {
            var properties = observation.Properties.Select(property =>
                $"{PropertyName(property)} {FormatValue(property.Before)} -> {FormatValue(property.After)}");
            description += " " + string.Join("; ", properties);
        }
        return verbose && observation.Unchanged ? description + " (unchanged)" : description;
    }

    public void PrintInitialSnapshot(CampaignDto campaign, TextWriter output)
        => CampaignSnapshotPrinter.Print(campaign, output, verbose ? null : Summarize);

    private string FormatValue(string? value)
        => value is null ? "<absent>" : !verbose && value.Length > PropertyDisplayLimit
            ? Summarize(value) : JsonSerializer.Serialize(value);

    private static string Summarize(string value)
        => value.Length > PropertyDisplayLimit ? $"[large value: {value.Length} UTF-16 code units]" : value;

    private static string PropertyName(ObservedProperty property)
        => property.PreviousName is not null && property.PreviousName != property.Name
            ? $"{property.Name} (previous key {property.PreviousName})" : property.Name;

    private static bool IsMovementPreview(Message message) => message.MessageTypeCase is
        Message.MessageTypeOneofCase.StartTokenMoveMsg or Message.MessageTypeOneofCase.UpdateTokenMoveMsg or
        Message.MessageTypeOneofCase.ToggleTokenMoveWaypointMsg or Message.MessageTypeOneofCase.StopTokenMoveMsg;
}
