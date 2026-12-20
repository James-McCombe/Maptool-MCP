// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using Maptool;

namespace MapTool.Protocol.Snapshots;

public static class CampaignSnapshotPrinter
{
    public static void Print(CampaignDto campaign, TextWriter output, Func<string, string>? propertyDisplay = null)
    {
        output.WriteLine($"Campaign: {campaign.Name} (ID: {campaign.Id})");
        foreach (var map in campaign.Zones)
        {
            output.WriteLine($"  Map: {map.Name} (ID: {map.Id})");
            foreach (var token in map.Tokens)
            {
                output.WriteLine($"    Token: {token.Name} (ID: {token.Id}) | X={token.X}, Y={token.Y} | Layer={token.Layer}");
                var properties = propertyDisplay is null
                    ? JsonSerializer.Serialize(token.Properties)
                    : JsonSerializer.Serialize(token.Properties.ToDictionary(pair => pair.Key, pair => propertyDisplay(pair.Value)));
                output.WriteLine($"      {(propertyDisplay is null ? "Raw properties" : "Properties (display summarized)")}: {properties}");
            }
            var initiative = map.Initiative;
            initiative ??= new InitiativeListDto();
            output.WriteLine($"    Initiative: round {initiative.Round}, current entry {initiative.Current}");
            for (var i = 0; i < initiative.Tokens.Count; i++)
            {
                var entry = initiative.Tokens[i];
                var tokenName = map.Tokens.FirstOrDefault(t => t.Id == entry.TokenId)?.Name ?? "unknown token";
                output.WriteLine($"      {i}{(i == initiative.Current ? " (current)" : "")}: {tokenName} (ID: {entry.TokenId}) | holding={entry.Holding} | state={entry.State ?? ""}");
            }
        }
    }
}
