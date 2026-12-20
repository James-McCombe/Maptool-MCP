// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.ConsoleApp;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class WatchConsoleFormatterTests
{
    [TestMethod]
    public void NormalSummarizesLargeValuesAndVerboseRetainsThem()
    {
        var cache = CreateCache();
        var normal = new WatchConsoleFormatter();
        var verbose = new WatchConsoleFormatter(true);
        var small = cache.Observe(Property("HP", "17"));
        StringAssert.Contains(normal.Format(small), "<absent> -> \"17\"");
        var large = "{\"data\":\"" + new string('x', 100_000) + "\"}";
        var update = cache.Observe(Property("Data", large));
        var output = normal.Format(update);
        StringAssert.Contains(output, "token-a");
        StringAssert.Contains(output, "Data");
        StringAssert.Contains(output, $"{large.Length} UTF-16 code units");
        Assert.IsFalse(output.Contains(new string('x', 1000)));
        StringAssert.Contains(verbose.Format(update), new string('x', 100_000));
        Assert.AreEqual(large, cache.Campaign.Zones[0].Tokens[0].Properties["Data"]);
        Assert.AreEqual(large, update.Properties[0].After);
        Assert.AreEqual(large, update.Message.UpdateTokenPropertyMsg.Values[1].StringValue);

        using var normalSnapshot = new StringWriter();
        using var verboseSnapshot = new StringWriter();
        normal.PrintInitialSnapshot(cache.Campaign, normalSnapshot);
        verbose.PrintInitialSnapshot(cache.Campaign, verboseSnapshot);
        StringAssert.Contains(normalSnapshot.ToString(), $"{large.Length} UTF-16 code units");
        Assert.IsFalse(normalSnapshot.ToString().Contains(new string('x', 1000)));
        StringAssert.Contains(verboseSnapshot.ToString(), new string('x', 100_000));
        using var inspection = new StringWriter();
        TokenInspectionPrinter.Print(cache.Campaign.Zones[0].Tokens[0], inspection);
        StringAssert.Contains(inspection.ToString(), new string('x', 100_000));
    }

    [TestMethod]
    public void ThresholdIsInclusiveAndBothSidesOfAReplacementAreSummarized()
    {
        var cache = CreateCache();
        var normal = new WatchConsoleFormatter();
        var boundary = new string('a', WatchConsoleFormatter.PropertyDisplayLimit);
        StringAssert.Contains(normal.Format(cache.Observe(Property("Data", boundary))), boundary);
        var large = boundary + "b";
        cache.Observe(Property("Data", large));
        var replacement = cache.Campaign.Zones[0].Tokens[0].Clone();
        replacement.Properties["Data"] = large + "c";
        var observed = cache.Observe(new Message { PutTokenMsg = new PutTokenMsg { ZoneGuid = "map-a", Token = replacement } });
        var line = normal.Format(observed);
        StringAssert.Contains(line, "257 UTF-16 code units");
        StringAssert.Contains(line, "258 UTF-16 code units");
        Assert.IsFalse(line.Contains(boundary));
        Assert.AreEqual(large, observed.Properties[0].Before);
        Assert.AreEqual(large + "c", observed.Properties[0].After);
        cache.Observe(Property("Data", "later"));
        Assert.AreEqual(large + "c", observed.Message.PutTokenMsg.Token.Properties["Data"]);
    }

    [TestMethod]
    public void MissingEmptyAndLiteralSentinelAreDifferentAndUnchangedIsPresentationOnly()
    {
        var cache = CreateCache();
        var normal = new WatchConsoleFormatter();
        var verbose = new WatchConsoleFormatter(true);
        var empty = cache.Observe(Property("Value", ""));
        Assert.IsFalse(empty.Unchanged);
        StringAssert.Contains(normal.Format(empty), "<absent> -> \"\"");
        var duplicate = cache.Observe(Property("Value", ""));
        Assert.IsTrue(duplicate.Unchanged);
        Assert.IsNull(normal.Format(duplicate));
        StringAssert.Contains(verbose.Format(duplicate), "(unchanged)");
        var literal = cache.Observe(Property("Value", "<absent>"));
        Assert.IsNotNull(normal.Format(literal));
        Assert.AreEqual("<absent>", literal.Properties[0].After);
        var changedCase = cache.Observe(Property("value", "<absent>"));
        StringAssert.Contains(normal.Format(changedCase), "previous key Value");
        Assert.IsTrue(cache.Campaign.Zones[0].Tokens[0].Properties.ContainsKey("value"));
        var removed = cache.Observe(Update(TokenUpdateDto.ResetProperty, Str("VALUE")));
        Assert.IsFalse(removed.Unchanged);
        Assert.IsNull(removed.Properties[0].After);
        Assert.IsNotNull(normal.Format(removed));
        Assert.IsNull(normal.Format(cache.Observe(Update(TokenUpdateDto.ResetProperty, Str("VALUE")))));
        Assert.IsFalse(cache.Campaign.Zones[0].Tokens[0].Properties.ContainsKey("value"));
    }

    [TestMethod]
    public void IntermediatePropertyStateAndInitiativeUpdatesRemainOrdered()
    {
        var cache = CreateCache();
        var normal = new WatchConsoleFormatter();
        var verbose = new WatchConsoleFormatter(true);
        var observed = new[] { "10", "-3", "0", "4" }.Select(hp => cache.Observe(Property("HP", hp))).ToArray();
        CollectionAssert.AreEqual(new[] { "10", "-3", "0", "4" }, observed.Select(o => o.Properties[0].After).ToArray());
        Assert.IsTrue(observed.All(o => normal.Format(o) is not null));
        var state = Update(TokenUpdateDto.SetState, Str("Reaction"), new TokenPropertyValueDto { BoolValue = true });
        Assert.IsNotNull(normal.Format(cache.Observe(state)));
        var repeated = cache.Observe(state);
        Assert.IsNull(normal.Format(repeated));
        StringAssert.Contains(verbose.Format(repeated), "unchanged");
        Assert.IsTrue(cache.Campaign.Zones[0].Tokens[0].State["Reaction"].BoolValue);
        var cleared = Update(TokenUpdateDto.SetState, Str("Reaction"), new TokenPropertyValueDto { BoolValue = false });
        Assert.IsNotNull(normal.Format(cache.Observe(cleared)));
        Assert.IsNull(normal.Format(cache.Observe(cleared)));
        foreach (var round in new[] { 2, -1, 2 })
        {
            var observation = cache.Observe(new Message { UpdateInitiativeMsg = new UpdateInitiativeMsg
            {
                List = new InitiativeListDto { ZoneId = "map-a", Round = round, Current = 0 }
            }});
            StringAssert.Contains(normal.Format(observation), $"round {round}");
        }
        Assert.AreEqual(2, cache.Campaign.Zones[0].Initiative.Round);
    }

    [TestMethod]
    public void WarningsAreAlwaysVisibleAndPreviewsAreInformational()
    {
        var cache = CreateCache();
        var normal = new WatchConsoleFormatter();
        var verbose = new WatchConsoleFormatter(true);
        var unsupported = cache.Observe(Update(TokenUpdateDto.SetImageAsset, Str("secret-argument")));
        Assert.IsTrue(unsupported.Warning);
        StringAssert.Contains(normal.Format(unsupported), "SetImageAsset");
        Assert.IsFalse(verbose.Format(unsupported)!.Contains("secret-argument"));
        var malformed = cache.Observe(Update(TokenUpdateDto.SetXy, Str("bad")));
        Assert.IsTrue(malformed.Warning);
        Assert.IsNotNull(normal.Format(malformed));
        var preview = cache.Observe(new Message { UpdateTokenMoveMsg = new UpdateTokenMoveMsg
        {
            ZoneGuid = "map-a", KeyTokenId = "token-a", Point = new IntPointDto { X = 99, Y = 99 }
        }});
        Assert.IsFalse(preview.Warning);
        Assert.IsNull(normal.Format(preview));
        StringAssert.Contains(verbose.Format(preview), "Transient movement preview");
        Assert.AreEqual(1, cache.Campaign.Zones[0].Tokens[0].X);
    }

    private static CampaignStateCache CreateCache()
        => new(new CampaignDto
        {
            Zones = { new ZoneDto { Id = "map-a", Tokens = { new TokenDto { Id = "token-a", X = 1 } } } }
        });

    private static TokenPropertyValueDto Str(string value) => new() { StringValue = value };

    private static Message Property(string key, string value) => Update(TokenUpdateDto.SetProperty, Str(key), Str(value));

    private static Message Update(TokenUpdateDto operation, params TokenPropertyValueDto[] values)
    {
        var update = new UpdateTokenPropertyMsg { ZoneGuid = "map-a", TokenGuid = "token-a", Property = operation };
        update.Values.Add(values);
        return new Message { UpdateTokenPropertyMsg = update };
    }
}
