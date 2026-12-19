// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class CampaignStateCacheTests
{
    [TestMethod]
    public void MovementCommandUsesPersistentSetXyTokenUpdate()
    {
        var message = TokenMovementCommand.Create("map-a", "token-a", 600, 500);
        Assert.AreEqual(Message.MessageTypeOneofCase.UpdateTokenPropertyMsg, message.MessageTypeCase);
        Assert.AreEqual("map-a", message.UpdateTokenPropertyMsg.ZoneGuid);
        Assert.AreEqual("token-a", message.UpdateTokenPropertyMsg.TokenGuid);
        Assert.AreEqual(TokenUpdateDto.SetXy, message.UpdateTokenPropertyMsg.Property);
        Assert.AreEqual(2, message.UpdateTokenPropertyMsg.Values.Count);
        Assert.AreEqual(600, message.UpdateTokenPropertyMsg.Values[0].IntValue);
        Assert.AreEqual(500, message.UpdateTokenPropertyMsg.Values[1].IntValue);
    }

    [TestMethod]
    public void PropertyCommandUsesSetPropertyWithRawStringNameAndValue()
    {
        var message = TokenPropertyCommand.Create("map-a", "token-a", "custom key", "[x] ; Ω\n");
        Assert.AreEqual(Message.MessageTypeOneofCase.UpdateTokenPropertyMsg, message.MessageTypeCase);
        Assert.AreEqual("map-a", message.UpdateTokenPropertyMsg.ZoneGuid);
        Assert.AreEqual("token-a", message.UpdateTokenPropertyMsg.TokenGuid);
        Assert.AreEqual(TokenUpdateDto.SetProperty, message.UpdateTokenPropertyMsg.Property);
        Assert.AreEqual(2, message.UpdateTokenPropertyMsg.Values.Count);
        Assert.AreEqual("custom key", message.UpdateTokenPropertyMsg.Values[0].StringValue);
        Assert.AreEqual("[x] ; Ω\n", message.UpdateTokenPropertyMsg.Values[1].StringValue);
    }

    [TestMethod]
    public void CacheSetPropertyCreatesMissingPropertyAndPreservesOtherProperties()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var token = cache.Campaign.Zones[0].Tokens[0];
        cache.Apply(TokenPropertyCommand.Create("map-a", "token-a", "AC", ""));
        cache.Apply(TokenPropertyCommand.Create("map-a", "token-a", "New Property", "value"));
        Assert.AreEqual("", token.Properties["AC"]);
        Assert.AreEqual("value", token.Properties["New Property"]);
        Assert.AreEqual("17", token.Properties["HP"]);
        Assert.AreEqual(3, token.Properties.Count);
    }

    [TestMethod]
    public void InitialCacheRetainsSnapshotAndUnrelatedState()
    {
        var source = CreateCampaign();
        var cache = new CampaignStateCache(source);
        Assert.AreSame(source, cache.Campaign);
        Assert.AreEqual(2, cache.Campaign.Zones.Count);
        Assert.AreEqual(2, cache.Campaign.Zones[0].Tokens.Count);
        Assert.AreEqual("17", cache.Campaign.Zones[0].Tokens[0].Properties["HP"]);
    }

    [TestMethod]
    public void AppliesTokenCreateRemoveMovePropertyAndRenameByUniqueIds()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var map = cache.Campaign.Zones[0];
        Assert.IsNotNull(cache.Apply(new Message { PutTokenMsg = new PutTokenMsg
        {
            ZoneGuid = "map-a", Token = new TokenDto { Id = "token-c", Name = "Cleric", X = 7, Y = 8, Layer = "TOKEN" }
        }}));
        Assert.IsNotNull(cache.Apply(new Message { UpdateTokenPropertyMsg = new UpdateTokenPropertyMsg
        {
            ZoneGuid = "map-a", TokenGuid = "token-c", Property = TokenUpdateDto.SetXy,
            Values = { new TokenPropertyValueDto { IntValue = 70 }, new TokenPropertyValueDto { IntValue = 80 } }
        }}));
        Assert.IsNotNull(cache.Apply(new Message { UpdateTokenPropertyMsg = new UpdateTokenPropertyMsg
        {
            ZoneGuid = "map-a", TokenGuid = "token-c", Property = TokenUpdateDto.SetProperty,
            Values = { new TokenPropertyValueDto { StringValue = "HP" }, new TokenPropertyValueDto { StringValue = "23" } }
        }}));
        Assert.AreEqual(70, map.Tokens[2].X);
        Assert.AreEqual(80, map.Tokens[2].Y);
        Assert.AreEqual("23", map.Tokens[2].Properties["HP"]);
        var edit = new TokenDto { Id = "token-c", Name = "Cleric the Wise", X = 70, Y = 80, Layer = "TOKEN" };
        edit.Properties.Add("HP", "21");
        StringAssert.Contains(cache.Apply(new Message { EditTokenMsg = new EditTokenMsg { ZoneGuid = "map-a", Token = edit } }), "HP '23' -> '21'");
        Assert.AreEqual("Cleric the Wise", map.Tokens[2].Name);
        Assert.AreEqual("21", map.Tokens[2].Properties["HP"]);
        Assert.IsNotNull(cache.Apply(new Message { RenameZoneMsg = new RenameZoneMsg { ZoneGuid = "map-a", Name = "Great Hall" } }));
        Assert.AreEqual("Great Hall", map.Name);
        Assert.IsNotNull(cache.Apply(new Message { RemoveTokenMsg = new RemoveTokenMsg { ZoneGuid = "map-a", TokenGuid = "token-c" } }));
        Assert.AreEqual(2, map.Tokens.Count);
        Assert.AreEqual("Cellar", cache.Campaign.Zones[1].Name);
        Assert.AreEqual("token-a", map.Tokens[0].Id);
        Assert.AreEqual("17", map.Tokens[0].Properties["HP"]);
    }

    [TestMethod]
    public void AppliesSequentialTokenUpdatesAndPreservesOtherFields()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var token = cache.Campaign.Zones[0].Tokens[0];
        cache.Apply(new Message { UpdateTokenPropertyMsg = Property("token-a", TokenUpdateDto.SetX, new TokenPropertyValueDto { IntValue = 200 }) });
        cache.Apply(new Message { UpdateTokenPropertyMsg = Property("token-a", TokenUpdateDto.SetY, new TokenPropertyValueDto { IntValue = 300 }) });
        cache.Apply(new Message { UpdateTokenPropertyMsg = Property("token-a", TokenUpdateDto.SetProperty,
            new TokenPropertyValueDto { StringValue = "HP" }, new TokenPropertyValueDto { StringValue = "16" }) });
        cache.Apply(new Message { UpdateTokenPropertyMsg = Property("token-a", TokenUpdateDto.SetState,
            new TokenPropertyValueDto { StringValue = "Hidden" }, new TokenPropertyValueDto { BoolValue = true }) });
        Assert.AreEqual(200, token.X);
        Assert.AreEqual(300, token.Y);
        Assert.AreEqual("16", token.Properties["HP"]);
        Assert.AreEqual("42", token.Properties["AC"]);
        Assert.IsTrue(token.State["Hidden"].BoolValue);
        Assert.AreEqual("Rogue", token.Name);
        Assert.AreEqual("Cellar", cache.Campaign.Zones[1].Name);
    }

    [TestMethod]
    public void AppliesMapAndInitiativeListAndEntryChanges()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var map = cache.Campaign.Zones[0];
        var replacement = new InitiativeListDto { ZoneId = "map-a", Round = 9, Current = 0 };
        replacement.Tokens.Add(new TokenInitiativeDto { TokenId = "token-a", Holding = false, State = "acting" });
        cache.Apply(new Message { UpdateInitiativeMsg = new UpdateInitiativeMsg { List = replacement } });
        Assert.AreEqual(9, map.Initiative.Round);
        Assert.AreEqual("token-a", map.Initiative.Tokens[0].TokenId);
        cache.Apply(new Message { UpdateTokenInitiativeMsg = new UpdateTokenInitiativeMsg
        {
            ZoneGuid = "map-a", TokenGuid = "token-b", Index = 0, IsHolding = true, State = "delayed"
        }});
        Assert.IsFalse(map.Initiative.Tokens[0].Holding);
        Assert.AreEqual("acting", map.Initiative.Tokens[0].State);

        cache.Apply(new Message { PutZoneMsg = new PutZoneMsg { Zone = new ZoneDto { Id = "map-c", Name = "Tower" } } });
        Assert.AreEqual(3, cache.Campaign.Zones.Count);
        cache.Apply(new Message { PutZoneMsg = new PutZoneMsg { Zone = new ZoneDto { Id = "map-c", Name = "Upper Tower" } } });
        Assert.AreEqual(3, cache.Campaign.Zones.Count);
        Assert.AreEqual("Upper Tower", cache.Campaign.Zones[2].Name);
        cache.Apply(new Message { RemoveZoneMsg = new RemoveZoneMsg { ZoneGuid = "map-c" } });
        Assert.AreEqual(2, cache.Campaign.Zones.Count);
        Assert.AreEqual("Cellar", cache.Campaign.Zones[1].Name);
    }

    [TestMethod]
    public void InitiativeCacheAppliesUniqueTokenFallbackAtValidMismatchedIndex()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var list = cache.Campaign.Zones[0].Initiative;
        list.Round = 7;
        list.Current = 0;
        list.HideNpc = true;
        list.Tokens[0].State = "13.11";
        list.Tokens.Add(new TokenInitiativeDto { TokenId = "token-b", State = "10" });
        var update = new UpdateTokenInitiativeMsg
        {
            ZoneGuid = "map-a", TokenGuid = "token-b", Index = 0, IsHolding = true, State = "15"
        };
        Assert.AreEqual("token-a", list.Tokens[update.Index].TokenId);
        Assert.AreEqual(1, list.Tokens.Count(entry => entry.TokenId == update.TokenGuid));
        var expected = list.Clone();
        expected.Tokens[1].Holding = true;
        expected.Tokens[1].State = "15";

        cache.Apply(new Message { UpdateTokenInitiativeMsg = update });

        Assert.IsTrue(list.Tokens[1].Holding);
        Assert.AreEqual("15", list.Tokens[1].State);
        Assert.AreEqual(expected, list);
    }

    [TestMethod]
    public void InitiativeCacheIgnoresOutOfRangeIndexAndPreservesState()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var map = cache.Campaign.Zones[0];
        map.Initiative.Round = 4;
        map.Initiative.Current = 0;
        map.Initiative.Tokens[0].State = "13.11";
        var diagnostic = cache.Apply(new Message { UpdateTokenInitiativeMsg = new UpdateTokenInitiativeMsg
        {
            ZoneGuid = "map-a", TokenGuid = "token-a", Index = 99, IsHolding = true, State = "wrong"
        }});
        StringAssert.Contains(diagnostic, "out of range");
        Assert.IsFalse(map.Initiative.Tokens[0].Holding);
        Assert.AreEqual("13.11", map.Initiative.Tokens[0].State);
        Assert.AreEqual(4, map.Initiative.Round);
        Assert.AreEqual(0, map.Initiative.Current);
        Assert.AreEqual("17", map.Tokens[0].Properties["HP"]);
    }

    [TestMethod]
    public void InitiativeCacheIgnoresAmbiguousValidIndexFallback()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var list = cache.Campaign.Zones[0].Initiative;
        list.Tokens.Clear();
        list.Tokens.Add(new TokenInitiativeDto { TokenId = "token-b" });
        list.Tokens.Add(new TokenInitiativeDto { TokenId = "token-a", State = "13.11" });
        list.Tokens.Add(new TokenInitiativeDto { TokenId = "token-a", State = "13.11" });
        var message = new Message { UpdateTokenInitiativeMsg = new UpdateTokenInitiativeMsg
        {
            ZoneGuid = "map-a", TokenGuid = "token-a", Index = 0, IsHolding = true, State = "wrong"
        }};
        var update = message.UpdateTokenInitiativeMsg;
        Assert.AreEqual("token-b", list.Tokens[update.Index].TokenId);
        Assert.AreEqual(2, list.Tokens.Count(entry => string.Equals(entry.TokenId, update.TokenGuid, StringComparison.OrdinalIgnoreCase)));
        var before = list.Clone();
        var diagnostic = cache.Apply(message);
        StringAssert.Contains(diagnostic, "ambiguous");
        Assert.IsFalse(list.Tokens[0].Holding);
        Assert.IsFalse(list.Tokens[1].Holding);
        Assert.AreEqual("13.11", list.Tokens[1].State);
        Assert.AreEqual(before, list);
    }

    [TestMethod]
    public void UnsupportedMessageIsExplicitlyReportedToCaller()
    {
        var change = new CampaignStateCache(CreateCampaign()).Apply(new Message
        {
            DrawMsg = new DrawMsg { ZoneGuid = "map-a" }
        });
        Assert.IsNull(change);
    }

    private static UpdateTokenPropertyMsg Property(string tokenId, TokenUpdateDto property, params TokenPropertyValueDto[] values)
    {
        var message = new UpdateTokenPropertyMsg { ZoneGuid = "map-a", TokenGuid = tokenId, Property = property };
        message.Values.Add(values);
        return message;
    }

    private static CampaignDto CreateCampaign()
    {
        var campaign = new CampaignDto { Id = "campaign", Name = "Campaign" };
        var map = new ZoneDto { Id = "map-a", Name = "Hall", Initiative = new InitiativeListDto { ZoneId = "map-a", Round = 1 } };
        var token = new TokenDto { Id = "token-a", Name = "Rogue", X = 123, Y = 456, Layer = "TOKEN" };
        token.Properties.Add("HP", "17"); token.Properties.Add("AC", "42");
        map.Tokens.Add(token);
        map.Tokens.Add(new TokenDto { Id = "token-b", Name = "Goblin", X = 12, Y = 34, Layer = "OBJECT" });
        map.Initiative.Tokens.Add(new TokenInitiativeDto { TokenId = "token-a" });
        campaign.Zones.Add(map);
        campaign.Zones.Add(new ZoneDto { Id = "map-b", Name = "Cellar" });
        return campaign;
    }
}
