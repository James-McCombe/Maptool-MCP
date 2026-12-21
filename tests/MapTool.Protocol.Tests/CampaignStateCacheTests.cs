// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class CampaignStateCacheTests
{
    [TestMethod]
    public void MacroDiscoveryEventsPreserveNativeScopeAndListSemantics()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var token = cache.Campaign.Zones[0].Tokens[0];
        var first = new MacroButtonPropertiesDto { Index = 3, Label = "Attack", Command = "[h: a = 1]\r\n" };
        var second = new MacroButtonPropertiesDto { Index = 4, Label = "Attack", Command = "[h: a = 2]" };
        TokenPropertyValueDto Macros(params MacroButtonPropertiesDto[] macros) => new()
        {
            Macros = new MacroButtonPropertiesListDto { Macros = { macros } }
        };
        Apply(cache, TokenUpdateDto.SaveMacro, Macros(first));
        Apply(cache, TokenUpdateDto.SaveMacroList, Macros(second, new MacroButtonPropertiesDto { Index = 8 }), Bool(false));
        Assert.AreEqual(2, token.MacroProperties.Count);
        Assert.AreEqual(first.Command, token.MacroProperties[3].Command);
        Apply(cache, TokenUpdateDto.DeleteMacro, Int(3));
        Assert.IsFalse(token.MacroProperties.ContainsKey(3));
        Apply(cache, TokenUpdateDto.SaveMacroList, Macros(first), Bool(true));
        Assert.AreEqual(1, token.MacroProperties.Count);
        Assert.IsFalse(token.MacroProperties.ContainsKey(4));
        var malformed = new Message { UpdateTokenPropertyMsg = new UpdateTokenPropertyMsg
            { ZoneGuid = cache.Campaign.Zones[0].Id, TokenGuid = token.Id, Property = TokenUpdateDto.SaveMacroList, Values = { Macros(second) } } };
        cache.Apply(malformed, out var warning);
        Assert.IsTrue(warning);
        Assert.AreEqual(first, token.MacroProperties[3]);
        cache.Apply(new Message { UpdateCampaignMacrosMsg = new UpdateCampaignMacrosMsg { Macros = { second } } });
        cache.Apply(new Message { UpdateGmMacrosMsg = new UpdateGmMacrosMsg { Macros = { first } } });
        Assert.AreEqual(second, cache.Campaign.MacroButtonProperties.Single());
        Assert.AreEqual(first, cache.Campaign.GmMacroButtonProperties.Single());
        cache.Apply(new Message { UpdateCampaignMacrosMsg = new UpdateCampaignMacrosMsg() });
        Assert.AreEqual(0, cache.Campaign.MacroButtonProperties.Count);
        Assert.AreEqual(1, cache.Campaign.GmMacroButtonProperties.Count);
        Assert.AreEqual(1, token.MacroProperties.Count);
    }

    [TestMethod]
    public void AddOnLibraryReferencesFollowNativeEvents()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        cache.Apply(new Message { AddAddOnLibraryMsg = new AddAddOnLibraryMsg { AddOns =
        {
            new TransferableAddOnLibraryDto { Namespace = "example", Version = "1", AssetKey = "asset-one" },
            new TransferableAddOnLibraryDto { Namespace = "other", Version = "2", AssetKey = "asset-two" }
        } } });
        Assert.AreEqual(2, cache.AddOnLibraries.Count);
        cache.Apply(new Message { RemoveAddOnLibraryMsg = new RemoveAddOnLibraryMsg { Namespaces = { "EXAMPLE" } } });
        Assert.AreEqual("asset-two", cache.AddOnLibraries.Values.Single().AssetKey);
        cache.Apply(new Message { RemoveAllAddOnLibrariesMsg = new RemoveAllAddOnLibrariesMsg() });
        Assert.AreEqual(0, cache.AddOnLibraries.Count);
    }

    [TestMethod]
    public void ConditionsAndHealthBarsUseNativeStateSemantics()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var map = cache.Campaign.Zones[0];
        var token = map.Tokens[0];
        var initiative = map.Initiative.Clone();
        var properties = new CampaignPropertiesDto();
        properties.TokenStates.Add(new BooleanTokenOverlayDto { Common = new TokenOverlayDto { Name = "Dead" } });
        properties.TokenStates.Add(new BooleanTokenOverlayDto { Common = new TokenOverlayDto { Name = "Prone" } });
        cache.Apply(new Message { UpdateCampaignMsg = new UpdateCampaignMsg { Properties = properties } });
        Apply(cache, TokenUpdateDto.SetState, Str("HP bar"), Num(0.5));
        Apply(cache, TokenUpdateDto.SetState, Str("Dead"), Bool(true));
        Apply(cache, TokenUpdateDto.SetAllStates, Bool(true));
        Assert.IsTrue(token.State["Dead"].BoolValue);
        Assert.IsTrue(token.State["Prone"].BoolValue);
        Assert.AreEqual(0.5, token.State["HP bar"].DoubleValue);
        Apply(cache, TokenUpdateDto.SetAllStates, Num(0.25));
        Assert.AreEqual(0.25, token.State["Dead"].DoubleValue);
        Assert.AreEqual(0.25, token.State["Prone"].DoubleValue);
        Assert.AreEqual(0.5, token.State["HP bar"].DoubleValue);
        Apply(cache, TokenUpdateDto.SetAllStates, Bool(false));
        Assert.IsFalse(token.State.ContainsKey("Dead"));
        Assert.IsFalse(token.State.ContainsKey("Prone"));
        Assert.AreEqual(0.5, token.State["HP bar"].DoubleValue);
        Apply(cache, TokenUpdateDto.SetState, Str("HP bar"), Bool(false));
        Assert.IsFalse(token.State.ContainsKey("HP bar"));
        Apply(cache, TokenUpdateDto.SetState, Str("HP bar"), Bool(true));
        Assert.IsTrue(token.State["HP bar"].BoolValue);
        Apply(cache, TokenUpdateDto.SetState, Str("Dead"), Bool(true));
        Apply(cache, TokenUpdateDto.SetState, Str("Dead"), Bool(false));
        Assert.IsFalse(token.State.ContainsKey("Dead"));
        Assert.AreEqual(initiative, map.Initiative);
        Assert.AreEqual("17", token.Properties["HP"]);
    }

    [TestMethod]
    public void PropertyNamesMatchIgnoringCaseAndKeepLatestNativeSpelling()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var token = cache.Campaign.Zones[0].Tokens[0];
        Apply(cache, TokenUpdateDto.SetProperty, Str("hp"), Str("10"));
        Assert.AreEqual(2, token.Properties.Count);
        Assert.AreEqual("10", token.Properties["hp"]);
        Assert.IsFalse(token.Properties.ContainsKey("HP"));
        Apply(cache, TokenUpdateDto.ResetProperty, Str("Hp"));
        Assert.AreEqual(1, token.Properties.Count);
        Assert.AreEqual("42", token.Properties["AC"]);
    }

    [TestMethod]
    public void PositionUpdatesPreservePreviousCoordinatesAndPreviewsDoNotMoveTokens()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var map = cache.Campaign.Zones[0];
        var token = map.Tokens[0];
        var baseline = token.Clone();
        Apply(cache, TokenUpdateDto.SetX, Int(200));
        Assert.AreEqual(123, token.LastX);
        Assert.AreEqual(baseline.LastY, token.LastY);
        Apply(cache, TokenUpdateDto.SetY, Int(300));
        Assert.AreEqual(456, token.LastY);
        Apply(cache, TokenUpdateDto.SetXy, Int(200), Int(400));
        Assert.AreEqual(200, token.LastX);
        Assert.AreEqual(300, token.LastY);
        Apply(cache, TokenUpdateDto.SetSnapToGridAndXy, Bool(true), Int(500), Int(600));
        Assert.IsTrue(token.SnapToGrid);
        Assert.AreEqual(200, token.LastX);
        Assert.AreEqual(400, token.LastY);
        Assert.AreEqual(500, token.X);
        Assert.AreEqual(600, token.Y);
        var beforePreviews = cache.Campaign.Clone();
        Message[] previews =
        [
            new() { StartTokenMoveMsg = new StartTokenMoveMsg { ZoneGuid = map.Id, KeyTokenId = token.Id } },
            new() { UpdateTokenMoveMsg = new UpdateTokenMoveMsg { ZoneGuid = map.Id, KeyTokenId = token.Id, Point = new IntPointDto { X = 999, Y = 999 } } },
            new() { ToggleTokenMoveWaypointMsg = new ToggleTokenMoveWaypointMsg { ZoneGuid = map.Id, KeyTokenId = token.Id } },
            new() { StopTokenMoveMsg = new StopTokenMoveMsg { ZoneGuid = map.Id, KeyTokenId = token.Id } }
        ];
        foreach (var preview in previews)
        {
            StringAssert.Contains(cache.Apply(preview, out var warning), "Transient");
            Assert.IsFalse(warning);
            Assert.AreEqual(beforePreviews, cache.Campaign);
        }
        cache.Apply(new Message { PutTokenMsg = new PutTokenMsg { ZoneGuid = map.Id, Token = baseline } });
        Assert.AreEqual(baseline, map.Tokens[0]);
        Assert.AreEqual(beforePreviews.Zones[0].Initiative, map.Initiative);
    }

    [TestMethod]
    public void EssentialTokenUpdatesPreserveAllUnrelatedData()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var expected = cache.Campaign.Clone();
        var token = expected.Zones[0].Tokens[0];
        void Check(TokenUpdateDto operation, Action mutateExpected, params TokenPropertyValueDto[] values)
        {
            mutateExpected();
            Apply(cache, operation, values);
            Assert.AreEqual(expected, cache.Campaign, operation.ToString());
        }
        Check(TokenUpdateDto.SetPropertyType, () => token.PropertyType = "Creature", Str("Creature"));
        Check(TokenUpdateDto.SetPc, () => { token.TokenType = "PC"; token.HasSight = true; });
        Check(TokenUpdateDto.SetNpc, () => token.TokenType = "NPC");
        Check(TokenUpdateDto.SetName, () => token.Name = "New name", Str("New name"));
        Check(TokenUpdateDto.SetLayer, () => token.Layer = "GM", Str("GM"));
        Check(TokenUpdateDto.SetShape, () => token.TokenShape = "CIRCLE", Str("CIRCLE"));
        Check(TokenUpdateDto.SetLayerShape, () => { token.Layer = "TOKEN"; token.TokenShape = "SQUARE"; }, Str("TOKEN"), Str("SQUARE"));
        Check(TokenUpdateDto.SetSnapToGrid, () => token.SnapToGrid = true, Bool(true));
        Check(TokenUpdateDto.SetSnapToScale, () => token.SnapToScale = true, Bool(true));
        Check(TokenUpdateDto.SetScaleX, () => { token.SnapToScale = false; token.ScaleX = 1.5; }, Num(1.5));
        Check(TokenUpdateDto.SetSnapToScale, () => token.SnapToScale = true, Bool(true));
        Check(TokenUpdateDto.SetScaleY, () => { token.SnapToScale = false; token.ScaleY = 2.5; }, Num(2.5));
        Check(TokenUpdateDto.SetSnapToScale, () => token.SnapToScale = true, Bool(true));
        Check(TokenUpdateDto.SetScaleXy, () => { token.SnapToScale = false; token.ScaleX = 2; token.ScaleY = 3; }, Num(2), Num(3));
        Check(TokenUpdateDto.SetFacing, () => token.Facing = 180, Int(-180));
        Check(TokenUpdateDto.SetFacing, () => token.Facing = -179, Int(181));
        Check(TokenUpdateDto.RemoveFacing, () => token.Facing = null);
        Check(TokenUpdateDto.SetOwnedByAll, () => token.OwnerType = 1, Bool(true));
        Check(TokenUpdateDto.ClearAllOwners, () => token.OwnerList.Clear());
        Check(TokenUpdateDto.AddOwner, () => { token.OwnerType = 0; token.OwnerList.Add("Player"); }, Str("Player"));
        Check(TokenUpdateDto.AddOwner, () => { }, Str("Player"));
        Check(TokenUpdateDto.SetOwnedByAll, () => { token.OwnerType = 1; token.OwnerList.Clear(); }, Bool(true));
        Check(TokenUpdateDto.SetOwnedByAll, () => token.OwnerType = 0, Bool(false));
        Check(TokenUpdateDto.AddOwner, () => token.OwnerList.Add("Other"), Str("Other"));
        Check(TokenUpdateDto.ClearAllOwners, () => token.OwnerList.Clear());
        Check(TokenUpdateDto.SetVisible, () => token.IsVisible = true, Bool(true));
        Check(TokenUpdateDto.SetVisibleOnlyToOwner, () => token.VisibleOnlyToOwner = true, Bool(true));
        Check(TokenUpdateDto.SetIsAlwaysVisible, () => token.IsAlwaysVisible = true, Bool(true));
        Check(TokenUpdateDto.SetHasSight, () => token.HasSight = false, Bool(false));
        Check(TokenUpdateDto.SetSightType, () => token.SightType = "Darkvision", Str("Darkvision"));
        Check(TokenUpdateDto.SetTerrainModifier, () => token.TerrainModifier = 2, Num(2));
        Check(TokenUpdateDto.SetTerrainModifierOperation, () => token.TerrainModifierOperation = TerrainModifierOperationDto.Multiply, Str("MULTIPLY"));
        Check(TokenUpdateDto.SetTerrainModifiersIgnored, () => token.TerrainModifiersIgnored.Add(TerrainModifierOperationDto.Block),
            new TokenPropertyValueDto { StringValues = new StringListDto { Values = { "BLOCK", "BLOCK" } } });
        Check(TokenUpdateDto.SetTerrainModifiersIgnored, () => { token.TerrainModifiersIgnored.Clear(); token.TerrainModifiersIgnored.Add(TerrainModifierOperationDto.None); },
            new TokenPropertyValueDto { StringValues = new StringListDto { Values = { "ADD", "NONE" } } });
        cache.Apply(new Message { SetZoneVisibilityMsg = new SetZoneVisibilityMsg { ZoneGuid = "map-a", IsVisible = true } });
        expected.Zones[0].IsVisible = true;
        Assert.AreEqual(expected, cache.Campaign);
    }

    [TestMethod]
    public void MalformedAndUnsupportedUpdatesWarnWithoutChangingCacheOrExposingArguments()
    {
        var cache = new CampaignStateCache(CreateCampaign());
        var before = cache.Campaign.Clone();
        var cases = new[]
        {
            Property("token-a", TokenUpdateDto.SetLayerShape, Str("GM"), Str("private-value")),
            Property("token-a", TokenUpdateDto.SetXy, Int(999), Str("private-value")),
            Property("token-a", TokenUpdateDto.SetSnapToGridAndXy, Bool(true), Int(999)),
            Property("token-a", TokenUpdateDto.SetScaleXy, Num(2), Num(double.NaN)),
            Property("token-a", TokenUpdateDto.SetState, Str("Dead"), Int(1)),
            Property("token-a", TokenUpdateDto.SetProperty, Str("HP"), Int(99)),
            Property("token-a", TokenUpdateDto.SetAllStates, Bool(true)),
            Property("token-a", TokenUpdateDto.SetTerrainModifiersIgnored, new TokenPropertyValueDto { StringValues = new StringListDto { Values = { "BLOCK", "private-value" } } }),
            Property("token-a", TokenUpdateDto.SetImageAsset, Str("private-value"), Str("private-value")),
            Property("token-a", (TokenUpdateDto)999, Str("private-value"))
        };
        foreach (var update in cases)
        {
            var diagnostic = cache.Apply(new Message { UpdateTokenPropertyMsg = update }, out var warning);
            Assert.IsTrue(warning, update.Property.ToString());
            StringAssert.Contains(diagnostic, "map-a");
            StringAssert.Contains(diagnostic, "token-a");
            StringAssert.Contains(diagnostic, ((int)update.Property).ToString());
            Assert.IsFalse(diagnostic.Contains("private-value"));
            Assert.AreEqual(before, cache.Campaign);
        }
        var unsupported = cache.Apply(new Message { UpdateTokenPropertyMsg = cases[^2] }, out _);
        StringAssert.Contains(unsupported, "SetImageAsset");
        StringAssert.Contains(unsupported, "StringValue");
        StringAssert.Contains(unsupported, "cached attributes may be stale");
        StringAssert.Contains(cache.Apply(new Message { UpdateTokenPropertyMsg = cases[^1] }, out _), "Unknown (999)");
    }

    private static void Apply(CampaignStateCache cache, TokenUpdateDto operation, params TokenPropertyValueDto[] values)
    {
        var diagnostic = cache.Apply(new Message { UpdateTokenPropertyMsg = Property("token-a", operation, values) }, out var warning);
        Assert.IsNotNull(diagnostic);
        Assert.IsFalse(warning, diagnostic);
    }

    private static TokenPropertyValueDto Str(string value) => new() { StringValue = value };
    private static TokenPropertyValueDto Bool(bool value) => new() { BoolValue = value };
    private static TokenPropertyValueDto Int(int value) => new() { IntValue = value };
    private static TokenPropertyValueDto Num(double value) => new() { DoubleValue = value };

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
