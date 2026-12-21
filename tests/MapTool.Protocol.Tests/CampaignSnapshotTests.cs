// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net;
using System.Net.Sockets;
using System.Text;
using Google.Protobuf;
using Maptool;
using MapTool.ConsoleApp;
using MapTool.Protocol.Authentication;
using MapTool.Protocol.Snapshots;
using MapTool.Protocol.Transport;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class CampaignSnapshotTests
{
    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task InspectTokensUsesOneRefreshAndPreservesCompleteDtos(bool multiple)
    {
        var campaign = CreateCampaign();
        var refreshed = campaign.Zones[0].Clone();
        refreshed.Tokens[0].X = 777;
        refreshed.Tokens[0].LastX = 123;
        refreshed.Tokens[0].Facing = 90;
        refreshed.Tokens[0].GmName = "Private name";
        refreshed.Tokens[0].Properties["JSON"] = "{\"data\":\"" + new string('x', 100_000) + "\"}";
        refreshed.Tokens[0].State["Dead"] = new TokenDto.Types.State { BoolValue = true };
        refreshed.Tokens[1].Name = "Changed even if unrequested";
        var other = campaign.Zones[1].Clone();
        other.Name = "Updated other map";
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { RenameZoneMsg = new RenameZoneMsg { ZoneGuid = "map-a", Name = "Interim" } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = other } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = refreshed } }.ToByteArray(), token);
            // EOF proves there were no further requests or mutation messages.
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var ids = multiple ? new[] { "TOKEN-A", "token-b", "missing" } : new[] { "token-a" };
            var result = await InspectAsync(port, ids);
            Assert.AreEqual(refreshed, result.Map);
            Assert.AreEqual(refreshed, result.Cache.Campaign.Zones[0]);
            Assert.AreEqual(other, result.Cache.Campaign.Zones[1]);
            Assert.AreEqual(multiple ? 2 : 1, result.Tokens.Count);
            Assert.AreEqual(refreshed.Tokens[0], result.Tokens[0]);
            if (multiple)
            {
                Assert.AreEqual(refreshed.Tokens[1], result.Tokens[1]);
                CollectionAssert.AreEqual(new[] { "missing" }, result.MissingTokenIds.ToArray());
            }
            else Assert.AreEqual(0, result.MissingTokenIds.Count);
            using var output = new StringWriter();
            TokenInspectionPrinter.Print(result.Tokens[0], output);
            StringAssert.Contains(output.ToString(), "777");
            StringAssert.Contains(output.ToString(), "Dead");
            StringAssert.Contains(output.ToString(), new string('x', 100_000));
        });
    }

    [TestMethod]
    public async Task InspectionMissingMapDoesNotSendRequest()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var result = await new MapToolSession().InspectTokensAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "absent", ["token-a"]);
            Assert.IsNull(result.Map);
            Assert.AreEqual(0, result.Tokens.Count);
        });
    }

    [TestMethod]
    public async Task InspectionAcceptsFirstMatchingMapWithoutCorrelationId()
    {
        var campaign = CreateCampaign();
        var first = campaign.Zones[0].Clone();
        first.Tokens.Clear();
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            await AssertInspectionRequestAsync(frames, token);
            // A same-map broadcast is indistinguishable from a solicited response.
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = first } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var result = await InspectAsync(port, ["token-a"]);
            Assert.AreEqual(first, result.Map);
            Assert.AreEqual(0, result.Tokens.Count);
            CollectionAssert.AreEqual(new[] { "token-a" }, result.MissingTokenIds.ToArray());
        });
    }

    [TestMethod]
    [DataRow("timeout")]
    [DataRow("cancel")]
    [DataRow("disconnect")]
    [DataRow("compressed")]
    [DataRow("decompressed")]
    public async Task InspectionHandlesRefreshFailures(string failure)
    {
        using var cancel = new CancellationTokenSource();
        await WithServerAsync(async (frames, stream, token) =>
        {
            var campaign = CreateCampaign();
            await SendInspectionBaselineAsync(frames, campaign, token);
            await AssertInspectionRequestAsync(frames, token);
            if (failure == "disconnect") return;
            if (failure == "cancel") cancel.Cancel();
            if (failure == "compressed")
            {
                var header = new byte[4];
                System.Buffers.Binary.BinaryPrimitives.WriteInt32BigEndian(header, 65537);
                await stream.WriteAsync(header, token);
            }
            if (failure == "decompressed")
            {
                campaign.Zones[0].Tokens[0].Properties["Large"] = new string('a', 100_000);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var session = new MapToolSession(null, new MapToolMessageLimits(65536, 65536));
            Task<TokenInspectionResult> Run() => session.InspectTokensAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", ["token-a"], cancel.Token,
                refreshTimeout: failure == "timeout" ? TimeSpan.FromMilliseconds(250) : TimeSpan.FromSeconds(3));
            switch (failure)
            {
                case "timeout": await Assert.ThrowsAsync<TimeoutException>(Run); break;
                case "cancel": await Assert.ThrowsAsync<OperationCanceledException>(Run); break;
                case "disconnect": await Assert.ThrowsAsync<EndOfStreamException>(Run); break;
                default: await Assert.ThrowsAsync<MessageSizeLimitException>(Run); break;
            }
        });
    }

    [TestMethod]
    public async Task ReconciliationComparesInterveningEventsAndRepeatsWithoutMutations()
    {
        var campaign = CreateCampaign();
        var refreshed = campaign.Zones[0].Clone();
        refreshed.Tokens[0].Properties["HP"] = "12";
        refreshed.Tokens[0].X = 999;
        var other = campaign.Zones[1].Clone();
        other.Name = "Updated other map";
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(TokenPropertyCommand.Create("map-a", "token-a", "HP", "12").ToByteArray(), token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = other } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = refreshed } }.ToByteArray(), token);
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = refreshed } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            CampaignStateCache? cache = null;
            var results = new List<MapCacheComparison>();
            await new MapToolSession().WatchCampaignAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, initialized => cache = initialized,
                _ => { }, warning => Assert.Fail(warning),
                reconciliationMapId: "MAP-A", requestReconciliation: _ => Task.FromResult(results.Count < 2),
                onComparison: result =>
                {
                    results.Add(result);
                    Assert.AreEqual(refreshed, cache!.Campaign.Zones[0]);
                    Assert.AreEqual(other, cache.Campaign.Zones[1]);
                });
            Assert.AreEqual(2, results.Count);
            Assert.AreEqual(1, results[0].Differences.Count);
            Assert.AreEqual("token token-a.x", results[0].Differences[0].Field);
            Assert.AreEqual(123, results[0].Differences[0].Cached);
            Assert.AreEqual(999, results[0].Differences[0].Authoritative);
            Assert.IsTrue(results[1].Matches);
        });
    }

    [TestMethod]
    [DataRow("timeout")]
    [DataRow("cancel")]
    [DataRow("disconnect")]
    public async Task ReconciliationHandlesRefreshFailures(string failure)
    {
        using var cancel = new CancellationTokenSource();
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
            await AssertInspectionRequestAsync(frames, token);
            if (failure == "disconnect") return;
            if (failure == "cancel") cancel.Cancel();
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            Task Run() => new MapToolSession().WatchCampaignAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, _ => { }, _ => { }, _ => { },
                cancel.Token, TimeSpan.FromSeconds(1), reconciliationMapId: "map-a",
                requestReconciliation: _ => Task.FromResult(true), onComparison: _ => Assert.Fail("Unexpected comparison."));
            if (failure == "timeout") await Assert.ThrowsAsync<TimeoutException>(Run);
            else if (failure == "disconnect") await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(Run);
            else await Run();
        });
    }

    [TestMethod]
    public async Task PersistentMacroDiscoveryUsesCurrentSelection()
    {
        var campaign = CreateCampaign();
        var map = campaign.Zones[0];
        var target = map.Tokens[0];
        var script = "[h: x = 1]\r\n" + new string('x', 100_000);
        target.MacroProperties[3] = new MacroButtonPropertiesDto { Index = 3, MacroId = "id-three", Label = "Attack", Command = script };
        target.MacroProperties[4] = new MacroButtonPropertiesDto { Index = 4, Label = "Attack" };
        campaign.MacroButtonProperties.Add(new MacroButtonPropertiesDto { Index = 3, Label = "Campaign" });
        campaign.MacroButtonProperties.Add(new MacroButtonPropertiesDto { Index = 9, Label = "Ambiguous one" });
        campaign.MacroButtonProperties.Add(new MacroButtonPropertiesDto { Index = 9, Label = "Ambiguous two" });
        campaign.GmMacroButtonProperties.Add(new MacroButtonPropertiesDto { Index = 3, Label = "GM" });
        campaign.Zones[1].Tokens.Add(new TokenDto { Id = "library", Name = "Lib:Example" });
        campaign.Zones[1].Tokens.Add(new TokenDto { Id = "other", Name = target.Name });
        var refreshed = map.Clone();
        refreshed.Tokens[0].Name = "Renamed";
        var removed = refreshed.Clone();
        removed.Tokens.RemoveAt(0);
        await WithServerAsync(async (frames, stream, token) =>
        {
            var libraries = new AddOnLibraryListDto { Libraries =
            {
                new AddOnLibraryListDto.Types.AddOnLibraryEntryDto
                {
                    Details = new AddOnLibraryDto { Namespace = "example", Version = "1" }, Md5Hash = "asset"
                }
            } };
            await SendInspectionBaselineAsync(frames, campaign, token, libraries);
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = refreshed } }.ToByteArray(), token);
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = removed } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            Assert.IsNull(session.GetSelectedToken());
            Assert.AreEqual("example", session.GetAddOnLibraries().Single().Namespace);
            Assert.ThrowsExactly<ArgumentException>(() => session.ListMacros(MacroScope.Token));
            Assert.ThrowsExactly<ArgumentException>(() => session.SelectToken("missing", target.Id));
            Assert.ThrowsExactly<ArgumentException>(() => session.SelectToken(map.Id, "other"));
            Assert.AreEqual("other", session.SelectToken("map-b", "other").TokenId);
            Assert.AreEqual(0, session.ListMacros(MacroScope.Token).Count);
            Assert.AreEqual("library", session.GetLibraryTokens().Single().TokenId);
            Assert.AreEqual(target.Id, session.SelectToken("MAP-A", target.Id.ToUpperInvariant()).TokenId);
            Assert.AreEqual(2, session.ListMacros(MacroScope.Token, "attack").Count);
            CollectionAssert.AreEqual(new[] { 3, 4 }, session.ListMacros(MacroScope.Token).Select(m => m.Index).ToArray());
            Assert.AreEqual(script, session.InspectMacro(MacroScope.Token, 3).Command);
            Assert.AreEqual("", session.InspectMacro(MacroScope.Token, 4).Command);
            Assert.AreEqual("", session.ListMacros(MacroScope.Token)[1].MacroId);
            Assert.AreEqual("Campaign", session.InspectMacro(MacroScope.Campaign, 3).Label);
            Assert.ThrowsExactly<ArgumentException>(() => session.InspectMacro(MacroScope.Campaign, 9));
            Assert.AreEqual("GM", session.InspectMacro(MacroScope.Gm, 3).Label);
            Assert.ThrowsExactly<ArgumentException>(() => session.InspectMacro(MacroScope.Token, 9));
            session.InspectMacro(MacroScope.Token, 3).Command = "changed";
            Assert.AreEqual(script, session.InspectMacro(MacroScope.Token, 3).Command);
            await session.RefreshMapAsync(map.Id);
            Assert.AreEqual("Renamed", session.GetSelectedToken()!.TokenName);
            await session.RefreshMapAsync(map.Id);
            Assert.IsNull(session.GetSelectedToken());
            Assert.ThrowsExactly<ArgumentException>(() => session.ListMacros(MacroScope.Token));
            await session.DisposeAsync();
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetSelectedToken());
            Assert.ThrowsExactly<InvalidOperationException>(() => session.ListMacros(MacroScope.Gm));
        });
    }

    [TestMethod]
    public async Task PersistentMacroDiscoveryClearsSelectionWhenTokenIsRemovedAndRecreated()
    {
        var campaign = CreateCampaign();
        var map = campaign.Zones[0];
        var target = map.Tokens[0];
        var selected = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var recreated = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            await selected.Task.WaitAsync(token);
            await frames.WriteAsync(new Message { RemoveTokenMsg = new RemoveTokenMsg { ZoneGuid = map.Id, TokenGuid = target.Id } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { PutTokenMsg = new PutTokenMsg { ZoneGuid = map.Id, Token = target } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password,
                onObservation: observation =>
                {
                    if (observation.Message.PutTokenMsg is not null) recreated.TrySetResult();
                });
            session.SelectToken(map.Id, target.Id);
            selected.SetResult();
            await recreated.Task.WaitAsync(TimeSpan.FromSeconds(3));
            Assert.IsNull(session.GetSelectedToken());
            Assert.AreEqual(target.Id, session.SelectToken(map.Id, target.Id).TokenId);
        });
    }

    [TestMethod]
    public async Task PersistentSessionProcessesEventsAndCoordinatesRepeatedRefreshes()
    {
        var campaign = CreateCampaign();
        campaign.Zones[1].Initiative = new InitiativeListDto { ZoneId = "map-b" };
        campaign.Zones.Add(new ZoneDto { Id = "map-c", Name = "No initiative" });
        var refreshed = campaign.Zones[0].Clone();
        refreshed.Tokens[0].X = 999;
        refreshed.Tokens[0].Properties["HP"] = "12";
        var observed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var allowResponse = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            await frames.WriteAsync(new Message { RenameZoneMsg = new RenameZoneMsg { ZoneGuid = "map-b", Name = "Changed" } }.ToByteArray(), token);
            await AssertInspectionRequestAsync(frames, token);
            await allowResponse.Task.WaitAsync(token);
            await frames.WriteAsync(TokenPropertyCommand.Create("map-a", "token-a", "HP", "12").ToByteArray(), token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = refreshed } }.ToByteArray(), token);
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = refreshed } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password,
                onObservation: observation =>
                {
                    if (observation.Message.RenameZoneMsg is not null) observed.TrySetResult();
                });
            Assert.IsTrue(session.IsActive);
            var maps = session.GetMaps();
            Assert.AreEqual(3, maps.Count);
            Assert.AreEqual("map-a", maps[0].Id);
            var tokens = session.GetTokens("MAP-A");
            Assert.AreEqual("token-a", tokens[0].Id);
            Assert.ThrowsExactly<ArgumentException>(() => session.GetTokens("missing-map"));
            Assert.ThrowsExactly<ArgumentException>(() => session.GetTokens(" "));
            Assert.ThrowsExactly<ArgumentException>(() => session.InspectTokens("map-a", Array.Empty<string>()));
            var inspection = session.InspectTokens("map-a", new[] { "token-a", "missing", "token-b" });
            Assert.AreEqual(2, inspection.Tokens.Count);
            CollectionAssert.AreEqual(new[] { "missing" }, inspection.MissingTokenIds.ToArray());
            inspection.Tokens[0].Name = "detached";
            Assert.AreNotEqual("detached", session.InspectTokens("map-a", new[] { "token-a" }).Tokens[0].Name);
            var initiativeSnapshot = session.GetInitiative("map-a");
            Assert.IsNotNull(initiativeSnapshot);
            initiativeSnapshot!.Round = 999;
            Assert.AreNotEqual(999, session.GetInitiative("map-a")!.Round);
            var emptyMap = session.GetTokens("map-b");
            Assert.AreEqual(0, emptyMap.Count);
            Assert.IsNotNull(session.GetInitiative("map-b"));
            Assert.AreEqual(0, session.GetInitiative("map-b")!.Tokens.Count);
            Assert.IsNull(session.GetInitiative("map-c"));
            await observed.Task.WaitAsync(TimeSpan.FromSeconds(3));
            Assert.AreEqual("Changed", session.GetMaps()[1].Name, "A read after the incoming event must observe the updated cache.");
            var snapshot = session.GetCampaignSnapshot();
            Assert.AreEqual("Changed", snapshot.Zones[1].Name);
            snapshot.Zones[0].Tokens[0].X = -1;
            Assert.AreEqual(123, session.GetCampaignSnapshot().Zones[0].Tokens[0].X);
            Assert.ThrowsExactly<ArgumentException>(() => session.RefreshMapAsync("missing"));
            var first = session.RefreshMapAsync("MAP-A");
            Assert.ThrowsExactly<InvalidOperationException>(() => session.RefreshMapAsync("map-b"));
            allowResponse.SetResult();
            var result = await first;
            Assert.AreEqual(1, result.Differences.Count);
            Assert.AreEqual("token token-a.x", result.Differences[0].Field);
            Assert.AreEqual(refreshed, session.GetCampaignSnapshot().Zones[0]);
            Assert.AreEqual(999, session.GetTokens("map-a")[0].X, "A read after authoritative reconciliation must observe the replacement map.");
            Assert.IsTrue((await session.RefreshMapAsync("map-a")).Matches);
            await session.DisposeAsync();
            await session.Completion;
            Assert.IsFalse(session.IsActive);
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetCampaignSnapshot());
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetMaps());
            Assert.ThrowsExactly<InvalidOperationException>(() => session.RefreshMapAsync("map-a"));
        });
    }

    [TestMethod]
    public async Task PersistentTokenMutationsAndChatReuseConnection()
    {
        var campaign = CreateCampaign();
        var zone = campaign.Zones[0];
        zone.Tokens[0].Properties["Unrelated"] = "preserved";
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            async Task Refresh()
            {
                await AssertInspectionRequestAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            }
            await Refresh(); // Invalid token.
            await Refresh(); // No-op.
            await Refresh(); // Cancelled.
            await Refresh(); // Move baseline.
            await Refresh(); // Post-confirmation validation.
            Assert.AreEqual(TokenMovementCommand.Create("map-a", "token-a", 600, 500),
                Message.Parser.ParseFrom(await frames.ReadAsync(token)));
            zone.Tokens[0].X = 600;
            zone.Tokens[0].Y = 500;
            await frames.WriteAsync(new Message { RenameZoneMsg = new RenameZoneMsg { ZoneGuid = "map-b", Name = "Observed" } }.ToByteArray(), token);
            await Refresh();
            await Refresh(); // Property baseline.
            await Refresh(); // Post-confirmation validation.
            Assert.AreEqual(TokenPropertyCommand.Create("map-a", "token-a", "HP", "value with spaces"),
                Message.Parser.ParseFrom(await frames.ReadAsync(token)));
            zone.Tokens[0].Properties["HP"] = "value with spaces";
            await Refresh();
            await Refresh(); // Property no-op.
            await Refresh(); // Empty property baseline.
            await Refresh(); // Post-confirmation validation.
            Assert.AreEqual(TokenPropertyCommand.Create("map-a", "token-a", "HP", ""),
                Message.Parser.ParseFrom(await frames.ReadAsync(token)));
            zone.Tokens[0].Properties["HP"] = "";
            await Refresh();
            var chat = Message.Parser.ParseFrom(await frames.ReadAsync(token)).MessageMsg.Message;
            Assert.AreEqual(2, chat.Channel);
            Assert.AreEqual("MCP-GM", chat.Source);
            Assert.AreEqual("&lt;b&gt;literal&lt;/b&gt;", chat.Message);
            Assert.IsNull(chat.Target);
            Assert.AreEqual(0, chat.Transform.Count);
            await Refresh();
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            Task<bool> Approve(TokenMoveConfirmation _, CancellationToken __) => Task.FromResult(true);
            await Assert.ThrowsExactlyAsync<ArgumentException>(() => session.MoveTokenAsync("missing", "token-a", 1, 2, Approve));
            await Assert.ThrowsExactlyAsync<ArgumentException>(() => session.MoveTokenAsync("map-a", "missing", 1, 2, Approve));
            var noOp = await session.MoveTokenAsync("map-a", "token-a", 123, 456, (_, _) => throw new AssertFailedException());
            Assert.IsTrue(noOp.Confirmed);
            Assert.IsFalse(noOp.CommandSent);
            var cancelled = await session.MoveTokenAsync("map-a", "token-a", 600, 500, (_, _) => Task.FromResult(false));
            Assert.IsTrue(cancelled.Cancelled);
            Assert.IsFalse(cancelled.CommandSent);
            var moved = await session.MoveTokenAsync("map-a", "token-a", 600, 500, Approve);
            Assert.IsTrue(moved.Confirmed);
            Assert.IsTrue(moved.CommandSent);
            Assert.AreEqual("Observed", session.GetMaps()[1].Name);
            var property = await session.SetTokenPropertyAsync("map-a", "token-a", "HP", "value with spaces",
                (_, _) => Task.FromResult(true));
            Assert.IsTrue(property.Confirmed);
            Assert.AreEqual("preserved", session.InspectTokens("map-a", ["token-a"]).Tokens[0].Properties["Unrelated"]);
            var noOpProperty = await session.SetTokenPropertyAsync("map-a", "token-a", "HP", "value with spaces",
                (_, _) => throw new AssertFailedException());
            Assert.IsTrue(noOpProperty.Confirmed);
            Assert.IsFalse(noOpProperty.CommandSent);
            var empty = await session.SetTokenPropertyAsync("map-a", "token-a", "HP", "",
                (_, _) => Task.FromResult(true));
            Assert.IsTrue(empty.Confirmed);
            Assert.IsTrue(empty.ServerValueExists);
            Assert.AreEqual("", empty.ServerRawValue);
            await session.SendChatAsync("<b>literal</b>");
            Assert.IsTrue((await session.RefreshMapAsync("map-a")).Matches);
            await session.DisposeAsync();
            await Assert.ThrowsExactlyAsync<InvalidOperationException>(() => session.SendChatAsync("closed"));
        });
    }

    [TestMethod]
    public async Task PersistentPropertyLookupIsCaseInsensitiveAndRechecksConcurrentValue()
    {
        var campaign = CreateCampaign();
        campaign.Zones[0].Tokens[0].Properties["HP"] = "25";
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            var noOp = await session.SetTokenPropertyAsync("map-a", "token-a", "hp", "25", (_, _) => throw new AssertFailedException());
            Assert.IsTrue(noOp.Confirmed);
            Assert.IsFalse(noOp.CommandSent);
            Assert.IsTrue(noOp.ServerValueExists);
            Assert.AreEqual("25", noOp.ServerRawValue);
        });
    }

    [TestMethod]
    public async Task PersistentPropertyRejectsConcurrentChangeDuringConfirmationWithDifferentNameCase()
    {
        var campaign = CreateCampaign();
        var zone = campaign.Zones[0];
        zone.Tokens[0].Properties["HP"] = "25";
        var confirming = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var changed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            await confirming.Task.WaitAsync(token);
            zone.Tokens[0].Properties["HP"] = "15";
            changed.SetResult();
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token), "No outgoing command may follow the rejected mutation.");
            Assert.AreEqual("15", zone.Tokens[0].Properties["HP"]);
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            var error = await Assert.ThrowsExactlyAsync<MutationTargetValidationException>(() =>
                session.SetTokenPropertyAsync("map-a", "token-a", "hp", "20", async (request, ct) =>
                {
                    Assert.IsTrue(request.CurrentValueExists);
                    Assert.AreEqual("25", request.CurrentRawValue);
                    Assert.AreEqual("20", request.RequestedRawValue);
                    confirming.SetResult();
                    await changed.Task.WaitAsync(ct);
                    return true;
                }));
            StringAssert.Contains(error.Message, "Token property changed during confirmation; no command sent.");
            Assert.IsTrue(session.IsActive);
            var properties = session.InspectTokens("map-a", ["token-a"]).Tokens[0].Properties;
            Assert.AreEqual("15", properties["HP"]);
            Assert.IsFalse(properties.ContainsKey("hp"));
            Assert.AreEqual("42", properties["AC"]);
        });
    }

    [TestMethod]
    public void TokenPropertyLookupDistinguishesCaseEmptyAndAbsent()
    {
        var properties = new Dictionary<string, string> { ["HP"] = "25", ["Empty"] = "" };
        Assert.IsTrue(TokenPropertyLookup.TryGetValue(properties, "hp", out var hp));
        Assert.AreEqual("25", hp);
        Assert.IsTrue(TokenPropertyLookup.TryGetValue(properties, "empty", out var empty));
        Assert.AreEqual("", empty);
        Assert.IsFalse(TokenPropertyLookup.TryGetValue(properties, "Missing", out var absent));
        Assert.IsNull(absent);
    }


    [TestMethod]
    public async Task StandalonePropertyLookupHandlesCaseAndNativeSpellingReplacement()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            campaign.Zones[0].Tokens[0].Properties["HP"] = "25";
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            var command = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual("hp", command.UpdateTokenPropertyMsg.Values[0].StringValue);
            await frames.ReadAsync(token);
            campaign.Zones[0].Tokens[0].Properties.Remove("HP");
            campaign.Zones[0].Tokens[0].Properties["hp"] = "26";
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var result = await new MapToolSession().SetTokenPropertyAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", "hp", "26",
                (request, _) =>
                {
                    Assert.IsTrue(request.CurrentValueExists);
                    Assert.AreEqual("25", request.CurrentRawValue);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed);
            Assert.IsTrue(result.CommandSent);
            Assert.IsTrue(result.ServerValueExists);
            Assert.AreEqual("26", result.ServerRawValue);
            Assert.AreEqual("hp", result.Cache.Campaign.Zones[0].Tokens[0].Properties.Keys.Single(k => k.Equals("hp", StringComparison.OrdinalIgnoreCase)));
            Assert.AreEqual("42", result.Cache.Campaign.Zones[0].Tokens[0].Properties["AC"]);
        });
    }
    [TestMethod]
    public async Task PersistentInitiativeOperationsReuseConnectionAndReconcile()
    {
        var campaign = CreateCampaign();
        var zone = campaign.Zones[0];
        zone.Initiative.Tokens[0].State = "20";
        zone.Initiative.Tokens[1].State = "10";
        zone.Initiative.Tokens.Add(new TokenInitiativeDto { TokenId = "token-b", State = "15" });
        zone.Initiative.Current = 2;
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            async Task Refresh()
            {
                await AssertInitiativeRefreshAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            }
            await Refresh(); // Invalid index.
            await Refresh(); // Cancelled.
            await Refresh(); // Concurrent change before confirmation.
            zone.Initiative.Round++;
            await Refresh();
            for (var operation = 0; operation < 8; operation++)
            {
                await Refresh();
                await Refresh();
                await ApplyInitiativeMutationAsync(frames, zone, token);
                if (operation == 0) await ApplyInitiativeMutationAsync(frames, zone, token);
                await frames.WriteAsync(new Message { RenameZoneMsg = new RenameZoneMsg
                    { ZoneGuid = "map-b", Name = "Observed" } }.ToByteArray(), token);
                await Refresh();
            }
            await Refresh(); // No-op.
            await Refresh(); // Explicit refresh.
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            Task<bool> Approve(PersistentInitiativeConfirmation _, CancellationToken __)
            {
                Assert.ThrowsExactly<InvalidOperationException>(() => session.RefreshMapAsync("map-a"));
                return Task.FromResult(true);
            }
            await Assert.ThrowsExactlyAsync<ArgumentOutOfRangeException>(() => session.MoveInitiativeEntryAsync("map-a", 99, InitiativeMoveDirection.Up, Approve));
            Assert.IsTrue((await session.AdvanceInitiativeAsync("map-a", (_, _) => Task.FromResult(false))).Cancelled);
            Assert.IsTrue((await session.AdvanceInitiativeAsync("map-a", Approve)).ConcurrentChange);
            Assert.IsTrue((await session.SetInitiativeValueAsync("map-a", "token-b", "13.11", Approve)).Confirmed);
            Assert.AreEqual(2, session.GetInitiative("map-a")!.Tokens.Count(e => e.State == "13.11"));
            Assert.IsTrue((await session.AdvanceInitiativeAsync("map-a", Approve)).Confirmed);
            Assert.AreEqual(8, session.GetInitiative("map-a")!.Round);
            Assert.AreEqual(0, session.GetInitiative("map-a")!.Current);
            Assert.IsTrue((await session.SortInitiativeAsync("map-a", InitiativeSortDirection.Ascending, Approve)).Confirmed);
            Assert.AreEqual(1, session.GetInitiative("map-a")!.Current);
            Assert.IsTrue((await session.SortInitiativeAsync("map-a", InitiativeSortDirection.Descending, Approve)).Confirmed);
            Assert.AreEqual(0, session.GetInitiative("map-a")!.Current);
            Assert.IsTrue((await session.MoveInitiativeEntryAsync("map-a", 2, InitiativeMoveDirection.Up, Approve)).Confirmed);
            Assert.IsTrue((await session.SetInitiativeHoldingAsync("map-a", 0, true, Approve)).Confirmed);
            Assert.IsTrue((await session.AddTokenToInitiativeAsync("map-a", "token-a", "12", Approve)).Confirmed);
            Assert.IsTrue((await session.RemoveTokenFromInitiativeAsync("map-a", "token-a", Approve)).Confirmed);
            Assert.AreEqual(2, session.GetInitiative("map-a")!.Tokens.Count);
            Assert.IsTrue((await session.SetInitiativeHoldingAsync("map-a", 0, true, (_, _) => throw new AssertFailedException())).NoChange);
            Assert.AreEqual("Observed", session.GetMaps()[1].Name);
            Assert.AreEqual("17", session.InspectTokens("map-a", ["token-a"]).Tokens[0].Properties["HP"]);
            Assert.IsTrue((await session.RefreshMapAsync("map-a")).Matches);
            await session.DisposeAsync();
            await Assert.ThrowsExactlyAsync<InvalidOperationException>(() => session.AdvanceInitiativeAsync("map-a", Approve));
        });
    }
    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task PersistentCombinedOperationsPreserveStateAndClassifyInterruption(bool interrupt)
    {
        var campaign = CreateCampaign();
        var zone = campaign.Zones[0];
        var baseline = zone.Clone();
        using var cancellation = new CancellationTokenSource();
        var transmitted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            async Task Refresh()
            {
                await AssertInspectionRequestAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            }
            await Refresh(); // Explicit baseline.
            await Refresh(); // Move proposal.
            await Refresh(); // Post-confirmation validation.
            Assert.AreEqual(TokenMovementCommand.Create("map-a", "token-a", 600, 500),
                Message.Parser.ParseFrom(await frames.ReadAsync(token)));
            zone.Tokens[0].X = 600;
            zone.Tokens[0].Y = 500;
            await Refresh();
            var chat = Message.Parser.ParseFrom(await frames.ReadAsync(token)).MessageMsg.Message;
            Assert.AreEqual(2, chat.Channel);
            Assert.AreEqual("Movement verified", chat.Message);
            await AssertInspectionRequestAsync(frames, token);
            // Exercise heartbeat and an unrelated event between mutations.
            var heartbeat = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual("MCP-GM", heartbeat.HeartbeatMsg.Data);
            await frames.WriteAsync(new Message { HeartbeatMsg = heartbeat.HeartbeatMsg }.ToByteArray(), token);
            await frames.WriteAsync(new Message { RenameZoneMsg = new RenameZoneMsg
                { ZoneGuid = "map-b", Name = "Observed" } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            await Refresh(); // Holding proposal.
            await Refresh();
            await ApplyInitiativeMutationAsync(frames, zone, token);
            Assert.IsTrue(zone.Initiative.Tokens[0].Holding);
            await Refresh();
            await Refresh(); // Property proposal declined.
            await Refresh(); // Property proposal accepted.
            await Refresh();
            Assert.AreEqual(TokenPropertyCommand.Create("map-a", "token-a", "HP", "18"),
                Message.Parser.ParseFrom(await frames.ReadAsync(token)));
            zone.Tokens[0].Properties["HP"] = "18";
            if (interrupt)
            {
                await AssertInspectionRequestAsync(frames, token);
                transmitted.SetResult();
            }
            else
            {
                await Refresh();
                await Refresh(); // Holding no-op.
                await Refresh(); // Final reconciliation.
            }
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, snapshotTimeout: TimeSpan.FromSeconds(40));
            Assert.IsTrue((await session.RefreshMapAsync("map-a")).Matches);
            Assert.IsTrue((await session.MoveTokenAsync("map-a", "token-a", 600, 500, (_, _) => Task.FromResult(true))).Confirmed);
            Assert.AreEqual(baseline.Initiative, session.GetInitiative("map-a"));
            await session.SendChatAsync("Movement verified");
            Assert.IsTrue((await session.RefreshMapAsync("map-a")).Matches);
            Assert.IsTrue((await session.SetInitiativeHoldingAsync("map-a", 0, true, async (_, _) =>
            {
                await Assert.ThrowsExactlyAsync<InvalidOperationException>(() => session.SendChatAsync("busy"));
                return true;
            })).Confirmed);
            Assert.AreEqual("Observed", session.GetMaps()[1].Name);
            Assert.AreEqual(600, session.GetTokens("map-a")[0].X);
            Assert.IsTrue((await session.SetTokenPropertyAsync("map-a", "token-a", "HP", "18", (_, _) => Task.FromResult(false))).Cancelled);
            var property = session.SetTokenPropertyAsync("map-a", "token-a", "HP", "18", (_, _) => Task.FromResult(true), cancellation.Token);
            if (interrupt)
            {
                await transmitted.Task.WaitAsync(TimeSpan.FromSeconds(5));
                cancellation.Cancel();
                await Assert.ThrowsExactlyAsync<TokenMutationUncertainException>(() => property);
                Assert.IsFalse(session.IsActive);
                Assert.ThrowsExactly<InvalidOperationException>(() => session.GetCampaignSnapshot());
            }
            else
            {
                Assert.IsTrue((await property).Confirmed);
                Assert.IsTrue((await session.SetInitiativeHoldingAsync("map-a", 0, true, (_, _) => throw new AssertFailedException())).NoChange);
                Assert.IsTrue((await session.RefreshMapAsync("map-a")).Matches);
                var expected = baseline.Clone();
                expected.Tokens[0].X = 600;
                expected.Tokens[0].Y = 500;
                expected.Tokens[0].Properties["HP"] = "18";
                expected.Initiative.Tokens[0].Holding = true;
                Assert.AreEqual(expected, session.GetCampaignSnapshot().Zones[0]);
                await session.DisposeAsync();
                await session.Completion;
                Assert.IsFalse(session.IsActive);
            }
        }, TimeSpan.FromSeconds(50));
    }

    [TestMethod]
    public async Task PersistentInitiativeEmptyUnstartedAndInvalidTargets()
    {
        var campaign = CreateCampaign();
        var zone = campaign.Zones[0];
        zone.Initiative.Tokens.Clear();
        zone.Initiative.Current = -1;
        zone.Initiative.Round = -1;
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            async Task Refresh()
            {
                await AssertInitiativeRefreshAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            }
            await Refresh(); // Empty list.
            await Refresh(); // Missing token.
            await Refresh(); // Missing initiative entry.
            await Refresh(); // Add baseline.
            await Refresh();
            await ApplyInitiativeMutationAsync(frames, zone, token);
            await Refresh();
            await Refresh(); // Start baseline.
            var heartbeat = await CampaignSnapshotReader.ReadMessageAsync(frames, token);
            Assert.AreEqual(Message.MessageTypeOneofCase.HeartbeatMsg, heartbeat.MessageTypeCase);
            await frames.WriteAsync(new Message { HeartbeatMsg = new HeartbeatMsg { Data = "MCP-GM" } }.ToByteArray(), token);
            await Refresh();
            await ApplyInitiativeMutationAsync(frames, zone, token);
            await Refresh();
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var heartbeat = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            await using var session = await new MapToolSession(message =>
            {
                if (message == "Heartbeat received.") heartbeat.TrySetResult();
            }).OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password);
            Task<bool> Reject(PersistentInitiativeConfirmation _, CancellationToken __) => throw new AssertFailedException();
            await Assert.ThrowsExactlyAsync<ArgumentException>(() => session.AdvanceInitiativeAsync("missing", Reject));
            Assert.IsTrue((await session.AdvanceInitiativeAsync("map-a", Reject)).NoChange);
            await Assert.ThrowsExactlyAsync<MutationTargetValidationException>(() => session.AddTokenToInitiativeAsync("map-a", "missing", "1", Reject));
            await Assert.ThrowsExactlyAsync<MutationTargetValidationException>(() => session.SetInitiativeValueAsync("map-a", "token-a", "1", Reject));
            Assert.IsTrue((await session.AddTokenToInitiativeAsync("map-a", "token-a", null, (_, _) => Task.FromResult(true))).Confirmed);
            Assert.AreEqual(-1, session.GetInitiative("map-a")!.Current);
            var started = await session.AdvanceInitiativeAsync("map-a", async (_, token) =>
            {
                Assert.ThrowsExactly<InvalidOperationException>(() => session.RefreshMapAsync("map-a"));
                await heartbeat.Task.WaitAsync(token);
                return true;
            });
            Assert.IsTrue(started.Confirmed);
            Assert.AreEqual(1, session.GetInitiative("map-a")!.Round);
            Assert.AreEqual(0, session.GetInitiative("map-a")!.Current);
        }, TimeSpan.FromSeconds(45));
    }
    [TestMethod]
    [DataRow("cancel")]
    [DataRow("disconnect")]
    [DataRow("timeout")]
    public async Task PersistentInitiativeInterruptedAfterTransmissionIsUncertain(string ending)
    {
        var campaign = CreateCampaign();
        using var cancellation = new CancellationTokenSource();
        var transmitted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            for (var i = 0; i < 2; i++)
            {
                await AssertInitiativeRefreshAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            await ApplyInitiativeMutationAsync(frames, campaign.Zones[0], token);
            await AssertInitiativeRefreshAsync(frames, token);
            transmitted.SetResult();
            if (ending == "disconnect") return;
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, snapshotTimeout: TimeSpan.FromSeconds(2));
            var operation = session.AdvanceInitiativeAsync("map-a", (_, _) => Task.FromResult(true), cancellation.Token);
            await transmitted.Task.WaitAsync(TimeSpan.FromSeconds(3));
            if (ending == "cancel") cancellation.Cancel();
            var error = await Assert.ThrowsExactlyAsync<PersistentInitiativeUncertainException>(() => operation);
            AssertCancellationOrTimeout(ending, error, cancellation.Token);
            Assert.IsFalse(session.IsActive);
        });
    }
    [TestMethod]
    [DataRow("cancel")]
    [DataRow("disconnect")]
    [DataRow("timeout")]
    public async Task PersistentMutationInterruptedAfterTransmissionIsUncertain(string ending)
    {
        var campaign = CreateCampaign();
        using var cancellation = new CancellationTokenSource();
        var transmitted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            for (var i = 0; i < 2; i++)
            {
                await AssertInspectionRequestAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            Assert.AreEqual(TokenMovementCommand.Create("map-a", "token-a", 600, 500),
                Message.Parser.ParseFrom(await frames.ReadAsync(token)));
            await AssertInspectionRequestAsync(frames, token);
            transmitted.SetResult();
            if (ending == "disconnect") return;
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, snapshotTimeout: TimeSpan.FromSeconds(2));
            var operation = session.MoveTokenAsync("map-a", "token-a", 600, 500,
                (_, _) =>
                {
                    Assert.ThrowsExactly<InvalidOperationException>(() => session.RefreshMapAsync("map-a"));
                    return Task.FromResult(true);
                }, cancellation.Token);
            await transmitted.Task.WaitAsync(TimeSpan.FromSeconds(3));
            if (ending == "cancel") cancellation.Cancel();
            var error = await Assert.ThrowsExactlyAsync<TokenMutationUncertainException>(() => operation);
            AssertCancellationOrTimeout(ending, error, cancellation.Token);
            Assert.IsFalse(session.IsActive);
        });
    }
    private static void AssertCancellationOrTimeout(string ending, Exception error, CancellationToken caller)
    {
        if (ending == "cancel")
        {
            Assert.IsInstanceOfType<OperationCanceledException>(error.InnerException);
            Assert.AreEqual(caller, ((OperationCanceledException)error.InnerException!).CancellationToken);
            StringAssert.Contains(OperationFailureDiagnostics.Describe(error, true, error is PersistentInitiativeUncertainException), "Operation cancelled.");
        }
        else if (ending == "timeout")
        {
            Assert.IsInstanceOfType<TimeoutException>(error.InnerException);
            StringAssert.Contains(OperationFailureDiagnostics.Describe(error, true, error is PersistentInitiativeUncertainException), "Operation timed out.");
        }
    }

    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task PersistentCancellationBeforeBaselineCompletesIsDefinite(bool alreadyCancelled)
    {
        using var caller = new CancellationTokenSource();
        var requested = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
            if (!alreadyCancelled)
            {
                await AssertInspectionRequestAsync(frames, token);
                requested.SetResult();
            }
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            if (alreadyCancelled) caller.Cancel();
            var operation = session.MoveTokenAsync("map-a", "token-a", 600, 500,
                (_, _) => throw new AssertFailedException(), caller.Token);
            if (!alreadyCancelled)
            {
                await requested.Task.WaitAsync(TimeSpan.FromSeconds(3));
                caller.Cancel();
            }
            var error = await Assert.ThrowsAsync<OperationCanceledException>(() => operation);
            Assert.AreEqual(caller.Token, error.CancellationToken);
            Assert.AreEqual(alreadyCancelled, session.IsActive);
            if (!alreadyCancelled) await session.Completion;
        });
    }

    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task PersistentCancellationDuringMutationWriteRetainsUncertainty(bool initiative)
    {
        var campaign = CreateCampaign();
        using var caller = new CancellationTokenSource();
        await WithServerAsync(async (frames, stream, token) =>
        {
            for (var i = 0; i < 2; i++)
            {
                await AssertInspectionRequestAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            using var client = new TcpClient();
            await client.ConnectAsync(IPAddress.Loopback, port);
            using var stream = new MutationFaultStream(client.GetStream(), -1, cancelWrite: caller);
            await using var session = new PersistentMapToolSession(client, new MapToolFrameStream(stream), "MCP-GM",
                new CampaignStateCache(campaign), TimeSpan.FromSeconds(5), CancellationToken.None,
                null, null, null, null, null);
            if (initiative)
            {
                var error = await Assert.ThrowsExactlyAsync<PersistentInitiativeUncertainException>(() =>
                    session.SetInitiativeValueAsync("map-a", "token-a", "18", (_, _) => Task.FromResult(true), caller.Token));
                Assert.IsTrue(error.WriteInProgress);
                Assert.AreEqual(0, error.CompletedWrites);
                AssertCancellationOrTimeout("cancel", error, caller.Token);
            }
            else
            {
                var error = await Assert.ThrowsExactlyAsync<TokenMutationUncertainException>(() =>
                    session.SetTokenPropertyAsync("map-a", "token-a", "HP", "18", (_, _) => Task.FromResult(true), caller.Token));
                Assert.IsTrue(error.WriteInProgress);
                Assert.AreEqual(0, error.CompletedWrites);
                AssertCancellationOrTimeout("cancel", error, caller.Token);
            }
            Assert.IsFalse(session.IsActive);
            await session.Completion;
        });
    }

    [TestMethod]
    [DataRow(false, "size")]
    [DataRow(true, "size")]
    [DataRow(false, "first-write")]
    [DataRow(true, "first-write")]
    [DataRow(true, "partial-write")]
    [DataRow(false, "refresh-write")]
    [DataRow(true, "refresh-write")]
    [DataRow(false, "missing-zone")]
    [DataRow(true, "missing-zone")]
    [DataRow(false, "duplicate-token")]
    [DataRow(true, "duplicate-token")]
    [DataRow(false, "application")]
    [DataRow(true, "application")]
    [DataRow(false, "observation")]
    [DataRow(true, "observation")]
    public async Task PersistentMutationClassifiesTransmissionFailures(bool initiative, string failure)
    {
        var campaign = CreateCampaign();
        var zone = campaign.Zones[0];
        // Setting the value updates both occurrences in separate indexed frames.
        if (initiative) zone.Initiative.Tokens.Add(new TokenInitiativeDto { TokenId = "token-a" });
        var mutationCount = initiative ? 2 : 1;
        var receivedMutations = 0;
        var callbackFailure = new ApplicationException("Test observation failure.");
        await WithServerAsync(async (frames, stream, token) =>
        {
            for (var i = 0; i < 2; i++)
            {
                await AssertInspectionRequestAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            }

            var expectedWrites = failure switch
            {
                "size" or "first-write" => 0,
                "partial-write" => 1,
                _ => mutationCount
            };
            for (var i = 0; i < expectedWrites; i++)
            {
                var command = await CampaignSnapshotReader.ReadMessageAsync(frames, token);
                Assert.AreEqual(initiative ? Message.MessageTypeOneofCase.UpdateTokenInitiativeMsg :
                    Message.MessageTypeOneofCase.UpdateTokenPropertyMsg, command.MessageTypeCase);
                receivedMutations++;
            }
            if (failure is "missing-zone" or "duplicate-token" or "application" or "observation")
            {
                await AssertInspectionRequestAsync(frames, token);
                Message response;
                if (failure == "missing-zone") response = new Message { PutZoneMsg = new PutZoneMsg() };
                else if (failure == "duplicate-token")
                {
                    var malformed = zone.Clone();
                    malformed.Tokens.Add(malformed.Tokens[0].Clone());
                    response = new Message { PutZoneMsg = new PutZoneMsg { Zone = malformed } };
                }
                else if (failure == "application") response = new Message { PlayerConnectedMsg = new PlayerConnectedMsg() };
                else response = new Message { RenameZoneMsg = new RenameZoneMsg { ZoneGuid = "map-b", Name = "Observed" } };
                await frames.WriteAsync(response.ToByteArray(), token);
            }
            if (failure is "first-write" or "partial-write")
            {
                var header = new byte[4];
                await stream.ReadExactlyAsync(header, token);
                Assert.IsTrue(System.Buffers.Binary.BinaryPrimitives.ReadInt32BigEndian(header) > 0);
            }
            // Any retry or further frame would violate the expected terminal outcome.
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            using var client = new TcpClient();
            await client.ConnectAsync(IPAddress.Loopback, port);
            var failWrite = failure switch
            {
                "first-write" => 6,
                "partial-write" => 8,
                "refresh-write" => 5 + mutationCount * 2,
                _ => -1
            };
            using var stream = new MutationFaultStream(client.GetStream(), failWrite);
            var frames = new MapToolFrameStream(stream, failure == "size" ? 1024 : MapToolFrameStream.DefaultMaximumMessageBytes);
            await using var session = new PersistentMapToolSession(client, frames, "MCP-GM",
                new CampaignStateCache(campaign), TimeSpan.FromSeconds(3), CancellationToken.None,
                _ => { }, null, null, null, _ => throw callbackFailure);
            var value = failure == "size" ? new string('x', 2048) : "18";
            Task operation = initiative
                ? session.SetInitiativeValueAsync("map-a", "token-a", value, (_, _) => Task.FromResult(true))
                : session.SetTokenPropertyAsync("map-a", "token-a", "HP", value, (_, _) => Task.FromResult(true));
            if (failure == "size")
            {
                var error = await Assert.ThrowsExactlyAsync<MutationTransmissionFailedException>(() => operation);
                Assert.IsInstanceOfType<MessageSizeLimitException>(error.InnerException!.InnerException);
                var diagnostic = OperationFailureDiagnostics.Describe(error, true, initiative);
                StringAssert.Contains(diagnostic, "No mutation frame was sent.");
                StringAssert.Contains(diagnostic, "Outgoing uncompressed message size limit exceeded");
                Assert.AreEqual(4, stream.WriteCalls);
            }
            else
            {
                Exception error;
                int completed;
                bool inProgress;
                if (initiative)
                {
                    var uncertain = await Assert.ThrowsExactlyAsync<PersistentInitiativeUncertainException>(() => operation);
                    error = uncertain;
                    completed = uncertain.CompletedWrites;
                    Assert.AreEqual(mutationCount, uncertain.PlannedWrites);
                    inProgress = uncertain.WriteInProgress;
                }
                else
                {
                    var uncertain = await Assert.ThrowsExactlyAsync<TokenMutationUncertainException>(() => operation);
                    error = uncertain;
                    completed = uncertain.CompletedWrites;
                    Assert.AreEqual(mutationCount, uncertain.PlannedWrites);
                    inProgress = uncertain.WriteInProgress;
                }
                Assert.AreEqual(failure == "first-write" ? 0 : failure == "partial-write" ? 1 : mutationCount, completed);
                Assert.AreEqual(failure is "first-write" or "partial-write", inProgress);
                var diagnostic = OperationFailureDiagnostics.Describe(error, true, initiative);
                StringAssert.Contains(diagnostic, $"Completed local mutation writes: {completed} of {mutationCount}.");
                Assert.AreEqual(inProgress, diagnostic.Contains("Delivery of the current frame is uncertain."));
                Assert.IsNotNull(error.InnerException);
                if (failure == "missing-zone") Assert.IsInstanceOfType<InvalidDataException>(error.InnerException);
                if (failure == "duplicate-token") Assert.IsInstanceOfType<ArgumentException>(error.InnerException);
                if (failure == "application") Assert.IsInstanceOfType<NullReferenceException>(error.InnerException);
                if (failure == "observation") Assert.AreSame(callbackFailure, error.InnerException);
                if (failWrite > 0) Assert.AreEqual(failWrite, stream.WriteCalls);
            }
            Assert.IsFalse(session.IsActive);
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetCampaignSnapshot());
            await Assert.ThrowsAsync<Exception>(() => session.Completion);
        });
        Assert.AreEqual(failure is "size" or "first-write" ? 0 : failure == "partial-write" ? 1 : mutationCount,
            receivedMutations);
    }

    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task PersistentQueuedMutationCancellationPreventsFirstWrite(bool initiative)
    {
        var campaign = CreateCampaign();
        using var caller = new CancellationTokenSource();
        using var release = new ManualResetEventSlim();
        var blocked = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            for (var i = 0; i < 2; i++)
            {
                await AssertInspectionRequestAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            using var client = new TcpClient();
            await client.ConnectAsync(IPAddress.Loopback, port);
            using var stream = new MutationFaultStream(client.GetStream(), -1, () =>
            {
                blocked.SetResult();
                if (!release.Wait(TimeSpan.FromSeconds(5)))
                    throw new TimeoutException("Test did not release the receive loop.");
            });
            await using var session = new PersistentMapToolSession(client, new MapToolFrameStream(stream), "MCP-GM",
                new CampaignStateCache(campaign), TimeSpan.FromSeconds(5), CancellationToken.None,
                null, null, null, null, null);
            Task operation = initiative
                ? session.SetInitiativeValueAsync("map-a", "token-a", "18", (_, _) => Task.FromResult(true), caller.Token)
                : session.SetTokenPropertyAsync("map-a", "token-a", "HP", "18", (_, _) => Task.FromResult(true), caller.Token);
            try
            {
                await blocked.Task.WaitAsync(TimeSpan.FromSeconds(3));
                // The receive loop is paused just after reconciling the second refresh.
                // Observe its existing request signal to cancel only after the mutation is queued.
                var field = typeof(PersistentMapToolSession).GetField("nextRequest",
                    System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic)!;
                var signal = field.GetValue(session)!;
                var queued = (Task)signal.GetType().GetProperty("Task")!.GetValue(signal)!;
                await queued.WaitAsync(TimeSpan.FromSeconds(3));
                caller.Cancel();
            }
            finally { release.Set(); }
            var error = await Assert.ThrowsAsync<OperationCanceledException>(() => operation);
            Assert.AreEqual(caller.Token, error.CancellationToken);
            Assert.AreEqual(4, stream.WriteCalls);
            Assert.IsFalse(session.IsActive);
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetCampaignSnapshot());
        });
    }

    [TestMethod]
    [DataRow("move", "disconnect")]
    [DataRow("property", "disconnect")]
    [DataRow("initiative", "disconnect")]
    [DataRow("move", "event")]
    [DataRow("property", "event")]
    [DataRow("initiative", "event")]
    [DataRow("move", "noop")]
    [DataRow("property", "noop")]
    [DataRow("initiative", "noop")]
    [DataRow("move", "decline")]
    [DataRow("property", "decline")]
    [DataRow("initiative", "decline")]
    public async Task PersistentMutationPreservesHistoricalObservation(string operation, string scenario)
    {
        var campaign = CreateCampaign();
        var zone = campaign.Zones[0];
        var expected = zone.Clone();
        var sent = scenario is "disconnect" or "event";
        var declined = scenario == "decline";
        var noChange = scenario == "noop";
        var context = new PausedMutationContext();
        var observed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var resultObtained = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var laterObserved = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var confirmation = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        using var stop = new CancellationTokenSource();
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            async Task Refresh(bool pause = false)
            {
                await AssertInspectionRequestAsync(frames, token);
                if (pause) context.Pause();
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            }
            await Refresh(noChange);
            if (declined)
            {
                await confirmation.Task.WaitAsync(token);
                Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
                return;
            }
            if (noChange) return;
            await Refresh();
            if (operation == "initiative")
                await ApplyInitiativeMutationAsync(frames, zone, token);
            else
            {
                var command = await CampaignSnapshotReader.ReadMessageAsync(frames, token);
                if (operation == "move")
                {
                    Assert.AreEqual(TokenMovementCommand.Create("map-a", "token-a", 600, 500), command);
                    zone.Tokens[0].X = 600;
                    zone.Tokens[0].Y = 500;
                }
                else
                {
                    Assert.AreEqual(TokenPropertyCommand.Create("map-a", "token-a", "HP", "18"), command);
                    zone.Tokens[0].Properties["HP"] = "18";
                }
            }
            expected = zone.Clone();
            await Refresh(true);
            if (scenario == "disconnect") return;

            var changed = zone.Tokens[0].Clone();
            changed.X = 999;
            changed.Properties["HP"] = "later";
            await frames.WriteAsync(new Message { PutTokenMsg = new PutTokenMsg { ZoneGuid = zone.Id, Token = changed } }.ToByteArray(), token);
            await resultObtained.Task.WaitAsync(token);
            changed.X = 1000;
            await frames.WriteAsync(new Message { PutTokenMsg = new PutTokenMsg { ZoneGuid = zone.Id, Token = changed } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, cancellationToken: stop.Token,
                onObservation: observation =>
                {
                    if (observation.Message.PutTokenMsg.Token.X == 999) observed.TrySetResult();
                    else laterObserved.TrySetResult();
                });
            async Task<bool> Confirm()
            {
                if (noChange) throw new AssertFailedException("No-op should not prompt.");
                if (!declined) return true;
                confirmation.SetResult();
                stop.Cancel();
                await session.Completion;
                return false;
            }

            Task<TokenMoveResult>? move = null;
            Task<TokenPropertyResult>? property = null;
            Task<PersistentInitiativeResult>? initiative = null;
            context.Run(() =>
            {
                if (operation == "move")
                    move = session.MoveTokenAsync("map-a", "token-a", noChange ? 123 : 600, noChange ? 456 : 500, (_, _) => Confirm());
                else if (operation == "property")
                    property = session.SetTokenPropertyAsync("map-a", "token-a", "HP", noChange ? "17" : "18", (_, _) => Confirm());
                else
                    initiative = session.SetInitiativeHoldingAsync("map-a", 1, noChange, (_, _) => Confirm());
            });

            try
            {
                if (scenario == "event")
                {
                    await observed.Task.WaitAsync(TimeSpan.FromSeconds(5));
                    Assert.AreEqual(999, session.InspectTokens("map-a", ["token-a"]).Tokens[0].X);
                    Assert.AreEqual("later", session.InspectTokens("map-a", ["token-a"]).Tokens[0].Properties["HP"]);
                }
                else if (declined)
                    await session.Completion.WaitAsync(TimeSpan.FromSeconds(5));
                else
                    await Assert.ThrowsExactlyAsync<MapToolSession.MapToolConnectionLostException>(
                        () => session.Completion.WaitAsync(TimeSpan.FromSeconds(5)));
                if (!declined)
                    Assert.IsFalse(((Task?)move ?? (Task?)property ?? initiative!).IsCompleted);
            }
            finally { context.Release(); }

            CampaignStateCache historical;
            if (move is not null)
            {
                var result = await move.WaitAsync(TimeSpan.FromSeconds(5));
                Assert.AreEqual(!declined, result.Confirmed);
                Assert.AreEqual(declined, result.Cancelled);
                Assert.AreEqual(sent, result.CommandSent);
                historical = result.Cache;
                Assert.AreEqual(historical.Campaign.Zones[0].Tokens[0].X, result.ServerX);
                Assert.AreEqual(historical.Campaign.Zones[0].Tokens[0].Y, result.ServerY);
            }
            else if (property is not null)
            {
                var result = await property.WaitAsync(TimeSpan.FromSeconds(5));
                Assert.AreEqual(!declined, result.Confirmed);
                Assert.AreEqual(declined, result.Cancelled);
                Assert.AreEqual(sent, result.CommandSent);
                historical = result.Cache;
                Assert.IsTrue(result.ServerValueExists);
                Assert.AreEqual(historical.Campaign.Zones[0].Tokens[0].Properties["HP"], result.ServerRawValue);
            }
            else
            {
                var result = await initiative!.WaitAsync(TimeSpan.FromSeconds(5));
                Assert.AreEqual(!declined, result.Confirmed);
                Assert.AreEqual(declined, result.Cancelled);
                Assert.AreEqual(sent, result.CommandSent);
                Assert.AreEqual(noChange, result.NoChange);
                Assert.IsFalse(result.ConcurrentChange);
                historical = result.Cache;
            }
            Assert.AreEqual(expected, historical.Campaign.Zones[0]);
            if (scenario == "event")
            {
                resultObtained.SetResult();
                await laterObserved.Task.WaitAsync(TimeSpan.FromSeconds(5));
                Assert.AreEqual(1000, session.InspectTokens("map-a", ["token-a"]).Tokens[0].X);
                Assert.AreEqual(expected, historical.Campaign.Zones[0]);
            }
            await session.DisposeAsync();
            Assert.IsFalse(session.IsActive);
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetCampaignSnapshot());
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetMaps());
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetTokens("map-a"));
            Assert.ThrowsExactly<InvalidOperationException>(() => session.InspectTokens("map-a", ["token-a"]));
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetInitiative("map-a"));
            Assert.ThrowsExactly<InvalidOperationException>(() => session.RefreshMapAsync("map-a"));
            Assert.AreEqual(expected, historical.Campaign.Zones[0]);
        });
    }

    // Only the mutation's continuations use this context. The receive loop remains
    // free to process the next event or EOF before result construction resumes.
    private sealed class PausedMutationContext : SynchronizationContext
    {
        private readonly object gate = new();
        private bool paused;
        private readonly TaskCompletionSource release = new(TaskCreationOptions.RunContinuationsAsynchronously);

        public void Pause()
        {
            // Wait for the code that queued the request to reach its await.
            lock (gate) paused = true;
        }
        public void Release() => release.TrySetResult();

        public void Run(Action action)
        {
            lock (gate)
            {
                var previous = Current;
                SetSynchronizationContext(this);
                try { action(); }
                finally { SetSynchronizationContext(previous); }
            }
        }

        public override void Post(SendOrPostCallback callback, object? state)
        {
            _ = Task.Run(async () =>
            {
                bool wait;
                lock (gate)
                {
                    wait = paused;
                    if (!wait) Run(() => callback(state));
                }
                if (wait)
                {
                    await release.Task;
                    Run(() => callback(state));
                }
            });
        }
    }

    private sealed class MutationFaultStream(Stream inner, int failWrite, Action? beforeThirdRead = null, CancellationTokenSource? cancelWrite = null) : MemoryStream
    {
        public int WriteCalls { get; private set; }

        private int readCalls;

        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
        {
            if (++readCalls == 5) beforeThirdRead?.Invoke();
            await inner.ReadExactlyAsync(buffer, cancellationToken);
            return buffer.Length;
        }

        public override ValueTask WriteAsync(ReadOnlyMemory<byte> buffer, CancellationToken cancellationToken = default)
        {
            if (++WriteCalls == failWrite) throw new IOException("Test frame write failure.");
            if (WriteCalls == 5 && cancelWrite is not null)
            {
                cancelWrite.Cancel();
                cancellationToken.ThrowIfCancellationRequested();
            }
            return inner.WriteAsync(buffer, cancellationToken);
        }

        public override Task FlushAsync(CancellationToken cancellationToken) => inner.FlushAsync(cancellationToken);
    }

    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task InteractiveConsoleObservesTerminationAndDrainsPendingInput(bool inputFaults)
    {
        var reading = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var inputExited = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var inputFailure = new InvalidOperationException("Input failure.");
        await WithServerAsync(async (frames, _, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
            await reading.Task.WaitAsync(token);
            // EOF while the console is waiting for a line.
        }, async port =>
        {
            var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            async Task<string?> Read(CancellationToken token)
            {
                reading.SetResult();
                try { await Task.Delay(Timeout.Infinite, token); }
                catch (OperationCanceledException) when (inputFaults) { throw inputFailure; }
                finally { inputExited.SetResult(); }
                return null;
            }
            var console = InteractiveConsoleLifecycle.RunAsync(session, Read, (_, _) => throw new AssertFailedException(),
                _ => throw new AssertFailedException(), CancellationToken.None);
            if (inputFaults)
                Assert.AreSame(inputFailure, await Assert.ThrowsExactlyAsync<InvalidOperationException>(() => console));
            else
                await Assert.ThrowsExactlyAsync<MapToolSession.MapToolConnectionLostException>(() => console);
            Assert.IsTrue(inputExited.Task.IsCompletedSuccessfully);
            Assert.IsTrue(session.Completion.IsFaulted);
            Assert.IsFalse(session.IsActive);
        });
    }

    [TestMethod]
    public async Task InteractiveConsoleRecoversFromInvalidCommandsAndValidationThenQuits()
    {
        var campaign = CreateCampaign();
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            // Three invalid targets, an explicit refresh and two pre-mutation reads.
            for (var i = 0; i < 6; i++)
            {
                await AssertInspectionRequestAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            Assert.AreEqual(TokenMovementCommand.Create("map-a", "token-a", 600, 500),
                await CampaignSnapshotReader.ReadMessageAsync(frames, token));
            campaign.Zones[0].Tokens[0].X = 600;
            campaign.Zones[0].Tokens[0].Y = 500;
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            var commands = new Queue<string>(["move map-a token-a nope 1", "sort-initiative map-a invalid",
                "tokens missing", "move map-a missing 1 2", "move-initiative-entry map-a 99 up", "add-to-initiative map-a missing",
                "tokens map-a", "status", "refresh map-a", "move map-a token-a 600 500", "quit"]);
            var errors = new List<string>();
            var executed = new List<string>();
            var code = await InteractiveConsoleLifecycle.RunAsync(session, _ => Task.FromResult<string?>(commands.Dequeue()),
                async (line, token) =>
                {
                    var result = await InteractiveCommands.ExecuteAsync(session, line, _ =>
                    {
                        Assert.AreEqual("move map-a token-a 600 500", line);
                        return Task.FromResult(true);
                    }, token, errors.Add);
                    if (line == "move map-a token-a 600 500")
                        Assert.AreEqual(600, session.GetTokens("map-a")[0].X);
                    executed.Add(line);
                    return result;
                }, errors.Add, CancellationToken.None);
            Assert.AreEqual(0, code);
            Assert.AreEqual(0, commands.Count);
            CollectionAssert.AreEqual(new[] { "move map-a token-a nope 1", "sort-initiative map-a invalid",
                "tokens map-a", "status", "refresh map-a", "move map-a token-a 600 500", "quit" }, executed);
            Assert.AreEqual(6, errors.Count);
            StringAssert.Contains(errors[0], "integer");
            StringAssert.Contains(errors[1], "Invalid initiative");
            StringAssert.Contains(errors[2], "map");
            StringAssert.Contains(errors[3], "token");
            StringAssert.Contains(errors[4], "index");
            StringAssert.Contains(errors[5], "target token");
            Assert.IsTrue(session.Completion.IsCompletedSuccessfully);
            Assert.IsFalse(session.IsActive);
        });
    }

    [TestMethod]
    public async Task InteractiveConsoleCtrlCCancelsOutstandingOperationAndDisposes()
    {
        using var stop = new CancellationTokenSource();
        var requested = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
            await AssertInspectionRequestAsync(frames, token);
            requested.SetResult();
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, stop.Token);
            var console = InteractiveConsoleLifecycle.RunAsync(session, _ => Task.FromResult<string?>("refresh map-a"),
                (line, token) => InteractiveCommands.ExecuteAsync(session, line, _ => throw new AssertFailedException(), token),
                _ => throw new AssertFailedException(), stop.Token);
            await requested.Task.WaitAsync(TimeSpan.FromSeconds(3));
            stop.Cancel();
            await Assert.ThrowsAsync<OperationCanceledException>(() => console);
            Assert.IsTrue(session.Completion.IsCompletedSuccessfully);
            Assert.IsFalse(session.IsActive);
        });
    }

    [TestMethod]
    [DataRow("cancel")]
    [DataRow("disconnect")]
    [DataRow("protocol")]
    public async Task InteractiveMutationVerificationTerminationPreservesUncertainty(string ending)
    {
        var campaign = CreateCampaign();
        using var stop = new CancellationTokenSource();
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            for (var i = 0; i < 2; i++)
            {
                await AssertInspectionRequestAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            Assert.AreEqual(TokenMovementCommand.Create("map-a", "token-a", 600, 500),
                await CampaignSnapshotReader.ReadMessageAsync(frames, token));
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { RenameZoneMsg = new RenameZoneMsg
                { ZoneGuid = "map-b", Name = "During verification" } }.ToByteArray(), token);
            if (ending == "disconnect") return;
            if (ending == "protocol")
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg() }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var observed = false;
            var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, stop.Token, onStateChange: _ =>
                {
                    observed = true;
                    if (ending == "cancel") stop.Cancel();
                });
            var reads = 0;
            var console = InteractiveConsoleLifecycle.RunAsync(session,
                _ => { reads++; return Task.FromResult<string?>("move map-a token-a 600 500"); },
                (line, token) => InteractiveCommands.ExecuteAsync(session, line, _ => Task.FromResult(true), token),
                _ => throw new AssertFailedException(), stop.Token);
            var error = await Assert.ThrowsExactlyAsync<TokenMutationUncertainException>(() => console);
            Assert.AreEqual(1, error.CompletedWrites);
            Assert.IsFalse(error.WriteInProgress);
            Assert.AreEqual(1, reads);
            Assert.IsTrue(observed);
            Assert.IsFalse(session.IsActive);
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetCampaignSnapshot());
            if (ending == "cancel")
            {
                AssertCancellationOrTimeout(ending, error, stop.Token);
                Assert.IsTrue(session.Completion.IsCompletedSuccessfully);
            }
            else if (ending == "disconnect")
            {
                Assert.IsInstanceOfType<MapToolSession.MapToolConnectionLostException>(error.InnerException);
                Assert.IsTrue(session.Completion.IsFaulted);
            }
            else
            {
                Assert.IsInstanceOfType<InvalidDataException>(error.InnerException);
                Assert.IsTrue(session.Completion.IsFaulted);
            }
        });
    }

    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task InteractiveConsoleDoesNotRecoverFromProtocolFailure(bool duplicateToken)
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
            await AssertInspectionRequestAsync(frames, token);
            var zone = CreateCampaign().Zones[0];
            zone.Tokens.Add(zone.Tokens[0].Clone());
            var response = duplicateToken ? new PutZoneMsg { Zone = zone } : new PutZoneMsg();
            await frames.WriteAsync(new Message { PutZoneMsg = response }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            var reads = 0;
            var console = InteractiveConsoleLifecycle.RunAsync(session,
                _ => { reads++; return Task.FromResult<string?>("refresh map-a"); },
                (line, token) => InteractiveCommands.ExecuteAsync(session, line, _ => throw new AssertFailedException(), token),
                _ => throw new AssertFailedException(), CancellationToken.None);
            if (duplicateToken) await Assert.ThrowsExactlyAsync<ArgumentException>(() => console);
            else await Assert.ThrowsExactlyAsync<InvalidDataException>(() => console);
            Assert.AreEqual(1, reads);
            Assert.IsTrue(session.Completion.IsFaulted);
            Assert.IsFalse(session.IsActive);
        });
    }

    [TestMethod]
    [DataRow("cancel")]
    [DataRow("disconnect")]
    [DataRow("dispose")]
    [DataRow("timeout")]
    public async Task PersistentSessionInvalidatesCacheAndCompletesPendingRefresh(string ending)
    {
        using var stop = new CancellationTokenSource();
        var requested = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
            await AssertInspectionRequestAsync(frames, token);
            requested.SetResult();
            if (ending == "disconnect") return;
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, stop.Token,
                snapshotTimeout: ending == "timeout" ? TimeSpan.FromSeconds(1) : TimeSpan.FromSeconds(5));
            var refresh = session.RefreshMapAsync("map-a");
            await requested.Task.WaitAsync(TimeSpan.FromSeconds(3));
            if (ending == "cancel") stop.Cancel();
            if (ending == "dispose") await session.DisposeAsync();
            if (ending == "disconnect")
            {
                await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() => refresh);
                await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() => session.Completion);
            }
            else if (ending == "timeout")
            {
                await Assert.ThrowsAsync<TimeoutException>(() => refresh);
                await Assert.ThrowsAsync<TimeoutException>(() => session.Completion);
            }
            else
            {
                await Assert.ThrowsAsync<OperationCanceledException>(() => refresh);
                await session.Completion;
            }
            Assert.IsFalse(session.IsActive);
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetCampaignSnapshot());
            Assert.ThrowsExactly<InvalidOperationException>(() => session.RefreshMapAsync("map-a"));
        });
    }

    [TestMethod]
    [DataRow("refresh")]
    [DataRow("chat")]
    [DataRow("property")]
    [DataRow("cancel")]
    [DataRow("heartbeat")]
    public async Task PersistentRequestsProgressDuringBufferedEvents(string operation)
    {
        var campaign = CreateCampaign();
        var zone = campaign.Zones[0].Clone();
        zone.Tokens[0].Properties["HP"] = "25";
        campaign.Zones[0].Tokens[0].Properties["HP"] = "25";
        const int burstLength = 32;
        using var burst = new MemoryStream();
        var bufferedFrames = new MapToolFrameStream(burst);
        Message Rename(int index) => new() { RenameZoneMsg = new RenameZoneMsg
            { ZoneGuid = "map-b", Name = $"Burst {index}" } };
        for (var i = 1; i <= burstLength; i++)
            await bufferedFrames.WriteAsync(Rename(i).ToByteArray());
        burst.Position = 0;
        var opened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var blocked = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var drained = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        using var release = new ManualResetEventSlim();
        using var stop = new CancellationTokenSource();
        var observations = new List<string>();
        var writeObservationCounts = new List<int>();
        var heartbeatClock = new ManualHeartbeatTimeProvider();
        await WithServerAsync(async (frames, stream, token) =>
        {
            await opened.Task.WaitAsync(token);
            await frames.WriteAsync(Rename(0).ToByteArray(), token);
            if (operation == "heartbeat")
            {
                var heartbeat = await CampaignSnapshotReader.ReadMessageAsync(frames, token);
                Assert.AreEqual("MCP-GM", heartbeat.HeartbeatMsg.Data);
            }
            if (operation == "chat")
            {
                var chat = await CampaignSnapshotReader.ReadMessageAsync(frames, token);
                Assert.AreEqual("during burst", chat.MessageMsg.Message.Message);
            }
            else
            {
                await AssertInspectionRequestAsync(frames, token);
                if (operation != "cancel")
                    await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
                if (operation == "property")
                {
                    await AssertInspectionRequestAsync(frames, token);
                    await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
                    Assert.AreEqual(TokenPropertyCommand.Create("map-a", "token-a", "hp", "18"),
                        await CampaignSnapshotReader.ReadMessageAsync(frames, token));
                    zone.Tokens[0].Properties["HP"] = "18";
                    await AssertInspectionRequestAsync(frames, token);
                    await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
                }
            }
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            using var client = new TcpClient();
            await client.ConnectAsync(IPAddress.Loopback, port);
            using var stream = new BufferedEventStream(client.GetStream(), burst, () =>
            {
                blocked.SetResult();
                if (!release.Wait(TimeSpan.FromSeconds(5))) throw new TimeoutException("Test did not release the burst.");
            }, () => writeObservationCounts.Add(observations.Count));
            await using var session = new PersistentMapToolSession(client, new MapToolFrameStream(stream), "MCP-GM",
                new CampaignStateCache(campaign), TimeSpan.FromSeconds(5), stop.Token, null, change =>
                {
                    observations.Add(change);
                    if (operation == "cancel" && observations.Count == 5) stop.Cancel();
                    if (observations.Count == burstLength + 1) drained.SetResult();
                }, null, null, null, heartbeatClock);
            opened.SetResult();
            await blocked.Task.WaitAsync(TimeSpan.FromSeconds(3));
            Task request;
            try
            {
                request = operation switch
                {
                    "chat" => session.SendChatAsync("during burst"),
                    "property" => session.SetTokenPropertyAsync("map-a", "token-a", "hp", "18", (proposal, _) =>
                    {
                        Assert.IsTrue(proposal.CurrentValueExists);
                        Assert.AreEqual("25", proposal.CurrentRawValue);
                        return Task.FromResult(true);
                    }),
                    _ => session.RefreshMapAsync("map-a")
                };
                Assert.ThrowsExactly<InvalidOperationException>(() => session.RefreshMapAsync("map-a"));
                if (operation == "heartbeat") heartbeatClock.Tick();
            }
            finally { release.Set(); }
            if (operation == "cancel")
            {
                await Assert.ThrowsAsync<OperationCanceledException>(() => request);
                await session.Completion;
                Assert.AreEqual(5, observations.Count);
                Assert.IsFalse(session.IsActive);
                Assert.ThrowsExactly<InvalidOperationException>(() => session.GetCampaignSnapshot());
            }
            else
            {
                await request;
                await drained.Task.WaitAsync(TimeSpan.FromSeconds(3));
                Assert.AreEqual($"Burst {burstLength}", session.GetMaps()[1].Name);
                for (var i = 0; i <= burstLength; i++)
                    StringAssert.EndsWith(observations[i], $"-> 'Burst {i}'.");
                if (request is Task<TokenPropertyResult> property)
                {
                    Assert.IsTrue(property.Result.Confirmed);
                    Assert.AreEqual("18", property.Result.ServerRawValue);
                }
            }
            var requestIndex = operation == "heartbeat" ? 1 : 0;
            if (operation == "heartbeat") Assert.AreEqual(1, writeObservationCounts[0]);
            var requestObservationCount = writeObservationCounts[requestIndex];
            Assert.IsTrue(requestObservationCount is >= 1 and <= 2,
                $"Request must be written during the buffered burst, observed {requestObservationCount} events before transmission.");
        });
    }

    [TestMethod]
    public async Task BufferedMapEventCannotSatisfyNewRefresh()
    {
        var campaign = CreateCampaign();
        var original = campaign.Zones[0].Clone();
        var unsolicited = original.Clone();
        unsolicited.Tokens[0].X = 999;
        using var burst = new MemoryStream();
        await new MapToolFrameStream(burst).WriteAsync(new Message
            { PutZoneMsg = new PutZoneMsg { Zone = unsolicited } }.ToByteArray());
        burst.Position = 0;
        var opened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var blocked = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        using var release = new ManualResetEventSlim();
        await WithServerAsync(async (frames, stream, token) =>
        {
            await opened.Task.WaitAsync(token);
            await frames.WriteAsync(new Message { RenameZoneMsg = new RenameZoneMsg
                { ZoneGuid = "map-b", Name = "First event" } }.ToByteArray(), token);
            await AssertInspectionRequestAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = original } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            using var client = new TcpClient();
            await client.ConnectAsync(IPAddress.Loopback, port);
            using var stream = new BufferedEventStream(client.GetStream(), burst, () =>
            {
                blocked.SetResult();
                if (!release.Wait(TimeSpan.FromSeconds(5))) throw new TimeoutException("Test did not release the burst.");
            }, () => { });
            await using var session = new PersistentMapToolSession(client, new MapToolFrameStream(stream), "MCP-GM",
                new CampaignStateCache(campaign), TimeSpan.FromSeconds(5), CancellationToken.None,
                null, null, null, null, null);
            opened.SetResult();
            await blocked.Task.WaitAsync(TimeSpan.FromSeconds(3));
            Task<MapCacheComparison> refresh;
            try { refresh = session.RefreshMapAsync("map-a"); }
            finally { release.Set(); }
            var comparison = await refresh;
            Assert.IsFalse(comparison.Matches);
            Assert.AreEqual(original, session.GetCampaignSnapshot().Zones[0]);
            Assert.AreEqual("First event", session.GetMaps()[1].Name);
        });
    }

    // The first event arrives over TCP. Subsequent frames are synchronously readable,
    // guaranteeing that receive and a queued request are both ready on each turn.
    private sealed class BufferedEventStream(Stream inner, MemoryStream burst, Action beforeBurst, Action frameWrite) : MemoryStream
    {
        private int readCalls;
        private int writeCalls;

        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
        {
            if (++readCalls == 3) beforeBurst();
            if (readCalls >= 3 && burst.Position < burst.Length)
                return await burst.ReadAsync(buffer, cancellationToken);
            await inner.ReadExactlyAsync(buffer, cancellationToken);
            return buffer.Length;
        }

        public override ValueTask WriteAsync(ReadOnlyMemory<byte> buffer, CancellationToken cancellationToken = default)
        {
            if (++writeCalls % 2 == 1) frameWrite();
            return inner.WriteAsync(buffer, cancellationToken);
        }

        public override Task FlushAsync(CancellationToken cancellationToken) => inner.FlushAsync(cancellationToken);
    }

    // A manually triggered PeriodicTimer tick makes the heartbeat, request and
    // receive tasks simultaneously ready without waiting for wall-clock time.
    private sealed class ManualHeartbeatTimeProvider : TimeProvider
    {
        private TimerCallback? callback;
        private object? state;

        public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan dueTime, TimeSpan period)
        {
            Assert.AreEqual(TimeSpan.FromSeconds(20), dueTime);
            Assert.AreEqual(dueTime, period);
            this.callback = callback;
            this.state = state;
            return new ManualTimer();
        }

        public void Tick() => callback!(state);

        private sealed class ManualTimer : ITimer
        {
            public bool Change(TimeSpan dueTime, TimeSpan period) => true;
            public void Dispose() { }
            public ValueTask DisposeAsync() => ValueTask.CompletedTask;
        }
    }

    [TestMethod]
    public async Task PersistentSessionSendsHeartbeatWhileAwaitingRefresh()
    {
        var campaign = CreateCampaign();
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, campaign, token);
            await AssertInspectionRequestAsync(frames, token);
            var heartbeat = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.HeartbeatMsg, heartbeat.MessageTypeCase);
            Assert.AreEqual("MCP-GM", heartbeat.HeartbeatMsg.Data);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, snapshotTimeout: TimeSpan.FromSeconds(40));
            Assert.IsTrue((await session.RefreshMapAsync("map-a")).Matches);
        }, TimeSpan.FromSeconds(45));
    }

    [TestMethod]
    public async Task PersistentSessionDetectsRemoteDisconnectionWhileIdle()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
        }, async port =>
        {
            await using var session = await new MapToolSession().OpenPersistentSessionAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password);
            await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() => session.Completion);
            Assert.IsFalse(session.IsActive);
            Assert.ThrowsExactly<InvalidOperationException>(() => session.GetCampaignSnapshot());
            Assert.ThrowsExactly<InvalidOperationException>(() => session.RefreshMapAsync("map-a"));
        });
    }

    [TestMethod]
    public async Task PersistentSessionCancellationDuringInitializationClosesConnection()
    {
        using var stop = new CancellationTokenSource();
        var authenticated = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await authenticated.Task.WaitAsync(token);
            stop.Cancel();
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            var session = new MapToolSession();
            session.Authenticated += () => authenticated.TrySetResult();
            await Assert.ThrowsAsync<OperationCanceledException>(() => session.OpenPersistentSessionAsync(
                "127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password, stop.Token));
        });
    }

    private static Task<TokenInspectionResult> InspectAsync(int port, string[] ids)
        => new MapToolSession().InspectTokensAsync("127.0.0.1", port, "MCP-GM",
            AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", ids, refreshTimeout: TimeSpan.FromSeconds(3));

    private static async Task SendInspectionBaselineAsync(MapToolFrameStream frames, CampaignDto campaign, CancellationToken token,
        AddOnLibraryListDto? libraries = null)
    {
        await ReadHandshakeAsync(frames, token);
        await SendAuthMethodAsync(frames, token);
        await ReadHandshakeAsync(frames, token);
        await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm, AddOnLibraryListDto = libraries } }.ToByteArray(), token);
        await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
    }

    private static async Task AssertInspectionRequestAsync(MapToolFrameStream frames, CancellationToken token)
    {
        var request = Message.Parser.ParseFrom(await frames.ReadAsync(token));
        Assert.AreEqual(Message.MessageTypeOneofCase.GetZoneMsg, request.MessageTypeCase);
        Assert.AreEqual("map-a", request.GetZoneMsg.ZoneGuid);
    }

    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task WatchObservationPresentationPreservesMessagesAndChat(bool verbose)
    {
        var large = new string('q', 1000);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
            foreach (var value in new[] { "-2", "-2", "0", "5" })
                await frames.WriteAsync(TokenPropertyCommand.Create("map-a", "token-a", "HP", value).ToByteArray(), token);
            await frames.WriteAsync(TokenPropertyCommand.Create("map-a", "token-a", "Data", large).ToByteArray(), token);
            await frames.WriteAsync(new Message { UpdateTokenPropertyMsg = new UpdateTokenPropertyMsg
            {
                ZoneGuid = "map-a", TokenGuid = "token-a", Property = TokenUpdateDto.SetImageAsset,
                Values = { new TokenPropertyValueDto { StringValue = "private-argument" } }
            }}.ToByteArray(), token);
            // Identical chat messages must both reach the presentation callback.
            var chat = new Message { MessageMsg = new MessageMsg { Message = new TextMessageDto { Message = "Damage announcement" } } };
            await frames.WriteAsync(chat.ToByteArray(), token);
            await frames.WriteAsync(chat.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            using var stop = new CancellationTokenSource();
            var formatter = new WatchConsoleFormatter(verbose);
            var observations = new List<CampaignObservation>();
            var output = new List<string>();
            var warnings = new List<string>();
            var chats = new List<string>();
            CampaignStateCache? cache = null;
            await new MapToolSession().WatchCampaignAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, initialized => cache = initialized,
                _ => Assert.Fail("Structured observations replace the legacy callback."), warnings.Add,
                stop.Token, onChatMessage: chat =>
                {
                    chats.Add(ChatConsoleFormatter.Format(chat));
                    if (chats.Count == 2) stop.Cancel();
                },
                onObservation: observation =>
                {
                    observations.Add(observation);
                    if (formatter.Format(observation) is { } line) output.Add(line);
                });
            Assert.IsNotNull(cache);
            Assert.AreEqual(5, observations.Count);
            CollectionAssert.AreEqual(new[] { "-2", "-2", "0", "5", large },
                observations.Select(observation => observation.Properties[0].After).ToArray());
            Assert.AreEqual(verbose ? 5 : 4, output.Count);
            Assert.AreEqual("5", cache.Campaign.Zones[0].Tokens[0].Properties["HP"]);
            Assert.AreEqual(large, cache.Campaign.Zones[0].Tokens[0].Properties["Data"]);
            Assert.AreEqual(1, warnings.Count);
            StringAssert.Contains(warnings[0], "SetImageAsset");
            Assert.IsFalse(warnings[0].Contains("private-argument"));
            Assert.AreEqual(2, chats.Count);
            Assert.AreEqual(chats[0], chats[1]);
            StringAssert.Contains(chats[0], "Damage announcement");
            StringAssert.Contains(output[^1], verbose ? large : "1000 UTF-16 code units");
        });
    }

    [TestMethod]
    public async Task WatchRoutesPersistentWarningsAndMovementPreviewsSeparately()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await SendInspectionBaselineAsync(frames, CreateCampaign(), token);
            await frames.WriteAsync(new Message { UpdateTokenPropertyMsg = new UpdateTokenPropertyMsg
            {
                ZoneGuid = "map-a", TokenGuid = "token-a", Property = TokenUpdateDto.SetImageAsset,
                Values = { new TokenPropertyValueDto { StringValue = "private-asset-value" } }
            }}.ToByteArray(), token);
            await frames.WriteAsync(new Message { UpdateTokenMoveMsg = new UpdateTokenMoveMsg
            {
                ZoneGuid = "map-a", KeyTokenId = "token-a", Point = new IntPointDto { X = 999, Y = 999 }
            }}.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async port =>
        {
            using var stop = new CancellationTokenSource();
            var warnings = new List<string>();
            var changes = new List<string>();
            CampaignStateCache? cache = null;
            await new MapToolSession().WatchCampaignAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, initialized => cache = initialized,
                change => { changes.Add(change); stop.Cancel(); }, warnings.Add, stop.Token);
            Assert.IsNotNull(cache);
            Assert.AreEqual(123, cache.Campaign.Zones[0].Tokens[0].X);
            Assert.AreEqual(1, warnings.Count);
            StringAssert.Contains(warnings[0], "SetImageAsset (42)");
            StringAssert.Contains(warnings[0], "StringValue");
            Assert.IsFalse(warnings[0].Contains("private-asset-value"));
            Assert.AreEqual(1, changes.Count);
            StringAssert.Contains(changes[0], "Transient movement preview");
        });
    }

    [TestMethod]
    public async Task DecodesCampaignMapsTokensPropertiesAndInitiative()
    {
        var source = CreateCampaign();
        var frames = new MapToolFrameStream(new MemoryStream(await FrameAsync(new Message
        {
            SetCampaignMsg = new SetCampaignMsg { Campaign = source }
        })));
        var decoded = await new CampaignSnapshotReader(frames).ReceiveAsync();
        Assert.AreEqual("campaign-1", decoded.Id);
        Assert.AreEqual("The Test Campaign", decoded.Name);
        Assert.AreEqual(2, decoded.Zones.Count);
        Assert.AreEqual("map-a", decoded.Zones[0].Id);
        Assert.AreEqual("Hall", decoded.Zones[0].Name);
        Assert.AreEqual(2, decoded.Zones[0].Tokens.Count);
        var token = decoded.Zones[0].Tokens[0];
        Assert.AreEqual("token-a", token.Id);
        Assert.AreEqual("Rogue", token.Name);
        Assert.AreEqual(123, token.X);
        Assert.AreEqual(456, token.Y);
        Assert.AreEqual("TOKEN", token.Layer);
        Assert.AreEqual("17", token.Properties["HP"]);
        Assert.AreEqual("42", token.Properties["AC"]);
        Assert.AreEqual(1, decoded.Zones[0].Initiative.Current);
        Assert.AreEqual(6, decoded.Zones[0].Initiative.Round);
        Assert.AreEqual("token-b", decoded.Zones[0].Initiative.Tokens[0].TokenId);

        using var output = new StringWriter();
        CampaignSnapshotPrinter.Print(decoded, output);
        StringAssert.Contains(output.ToString(), "Campaign: The Test Campaign (ID: campaign-1)");
        StringAssert.Contains(output.ToString(), "Token: Rogue (ID: token-a) | X=123, Y=456 | Layer=TOKEN");
        StringAssert.Contains(output.ToString(), "HP");
        StringAssert.Contains(output.ToString(), "round 6, current entry 1");
    }

    [TestMethod]
    public async Task SkipsExpectedInterveningMessagesAndRetainsDecodedDto()
    {
        using var wire = new MemoryStream();
        var writer = new MapToolFrameStream(wire);
        await writer.WriteAsync(new Message { HeartbeatMsg = new HeartbeatMsg { Data = "keepalive" } }.ToByteArray());
        await writer.WriteAsync(new Message { PlayerConnectedMsg = new PlayerConnectedMsg { Player = new PlayerDto { Name = "guest" } } }.ToByteArray());
        await writer.WriteAsync(new Message { PlayerDisconnectedMsg = new PlayerDisconnectedMsg { Player = new PlayerDto { Name = "former guest" } } }.ToByteArray());
        await writer.WriteAsync(new Message { MessageMsg = new MessageMsg { Message = new TextMessageDto { Message = "welcome" } } }.ToByteArray());
        var expected = CreateCampaign();
        await writer.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = expected } }.ToByteArray());
        wire.Position = 0;
        var logs = new List<string>();
        var decoded = await new CampaignSnapshotReader(new MapToolFrameStream(wire), logs.Add).ReceiveAsync();
        Assert.AreEqual(expected.Id, decoded.Id);
        Assert.IsTrue(logs.Any(s => s.StartsWith("Heartbeat", StringComparison.Ordinal)));
        Assert.IsTrue(logs.Any(s => s.StartsWith("PlayerConnected", StringComparison.Ordinal)));
        Assert.IsTrue(logs.Any(s => s.StartsWith("PlayerDisconnected", StringComparison.Ordinal)));
        Assert.IsTrue(logs.Any(s => s.StartsWith("MessageMsg", StringComparison.Ordinal)));
    }

    [TestMethod]
    public async Task UnexpectedApplicationMessageIsRejected()
    {
        var bytes = await FrameAsync(new Message { GetZoneMsg = new GetZoneMsg { ZoneGuid = "map" } });
        await Assert.ThrowsAsync<InvalidDataException>(() =>
            new CampaignSnapshotReader(new MapToolFrameStream(new MemoryStream(bytes))).ReceiveAsync());
    }

    [TestMethod]
    public async Task SnapshotWaitHonorsTimeoutAndDisconnect()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            try { await Task.Delay(Timeout.InfiniteTimeSpan, token); } catch (OperationCanceledException) { }
        }, async port =>
        {
            var ex = await Assert.ThrowsAsync<TimeoutException>(() =>
                new MapToolSession().AuthenticateGmAsync("127.0.0.1", port, "MCP-GM",
                    AuthenticationTests.Fixtures.Vectors[0].Password, receiveSnapshot: true,
                    snapshotTimeout: TimeSpan.FromMilliseconds(150)));
            StringAssert.Contains(ex.Message, "campaign snapshot");
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
        }, async port =>
        {
            await Assert.ThrowsAsync<EndOfStreamException>(() =>
                new MapToolSession().AuthenticateGmAsync("127.0.0.1", port, "MCP-GM",
                    AuthenticationTests.Fixtures.Vectors[0].Password, snapshotTimeout: TimeSpan.FromSeconds(2)));
        });
    }

    [TestMethod]
    public async Task AuthenticationOnlyOptionDoesNotWaitForSnapshot()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
        }, async port =>
        {
            var result = await new MapToolSession().AuthenticateGmAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, receiveSnapshot: false);
            Assert.IsNull(result);
        });
    }

    [TestMethod]
    public async Task WatchInitializesCacheAppliesUpdatesInOrderAndCancelsCleanly()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { DrawMsg = new DrawMsg { ZoneGuid = "map-a" } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { UpdateTokenPropertyMsg = new UpdateTokenPropertyMsg
            {
                ZoneGuid = "map-a", TokenGuid = "token-a", Property = TokenUpdateDto.SetX,
                Values = { new TokenPropertyValueDto { IntValue = 222 } }
            }}.ToByteArray(), token);
            var buffer = new byte[1];
            while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            using var stop = new CancellationTokenSource();
            CampaignStateCache? retained = null;
            var warnings = new List<string>();
            var changes = new List<string>();
            await new MapToolSession().WatchCampaignAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password,
                cache => retained = cache,
                change => { changes.Add(change); stop.Cancel(); }, warnings.Add,
                stop.Token, TimeSpan.FromSeconds(2));
            Assert.IsNotNull(retained);
            Assert.AreEqual(222, retained.Campaign.Zones[0].Tokens[0].X);
            Assert.AreEqual(1, warnings.Count);
            StringAssert.Contains(warnings[0], "DrawMsg");
            Assert.AreEqual(1, changes.Count);
            StringAssert.Contains(changes[0], "token-a");
            StringAssert.Contains(changes[0], "123 -> 222");
        });
    }

    [TestMethod]
    public async Task WatchReportsUnexpectedServerDisconnection()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
        }, async port =>
        {
            var ex = await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() =>
                new MapToolSession().WatchCampaignAsync("127.0.0.1", port, "MCP-GM",
                    AuthenticationTests.Fixtures.Vectors[0].Password, _ => { }, _ => { }, _ => { },
                    snapshotTimeout: TimeSpan.FromSeconds(2)));
            StringAssert.Contains(ex.Message, "no longer current");
        });
    }

    [TestMethod]
    public async Task MoveTokenUsesAuthoritativeTargetedMapRefreshAndReconcilesCache()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);

            var move = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.UpdateTokenPropertyMsg, move.MessageTypeCase);
            Assert.AreEqual(TokenUpdateDto.SetXy, move.UpdateTokenPropertyMsg.Property);
            Assert.AreEqual("map-a", move.UpdateTokenPropertyMsg.ZoneGuid);
            Assert.AreEqual("token-a", move.UpdateTokenPropertyMsg.TokenGuid);
            Assert.AreEqual(600, move.UpdateTokenPropertyMsg.Values[0].IntValue);
            Assert.AreEqual(500, move.UpdateTokenPropertyMsg.Values[1].IntValue);

            var refresh = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.GetZoneMsg, refresh.MessageTypeCase);
            Assert.AreEqual("map-a", refresh.GetZoneMsg.ZoneGuid);
            campaign.Zones[0].Tokens[0].X = 600;
            campaign.Zones[0].Tokens[0].Y = 500;
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1];
            while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().MoveTokenAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", 600, 500,
                (confirmation, _) =>
                {
                    Assert.AreEqual("Rogue", confirmation.TokenName);
                    Assert.AreEqual(123, confirmation.CurrentX);
                    Assert.AreEqual(456, confirmation.CurrentY);
                    Assert.AreEqual(600, confirmation.RequestedX);
                    Assert.AreEqual(500, confirmation.RequestedY);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed);
            Assert.IsTrue(result.CommandSent);
            Assert.AreEqual(600, result.ServerX);
            Assert.AreEqual(500, result.ServerY);
            Assert.AreEqual(600, result.Cache.Campaign.Zones[0].Tokens[0].X);
            Assert.AreEqual(500, result.Cache.Campaign.Zones[0].Tokens[0].Y);
        });
    }

    [TestMethod]
    public async Task SetTokenPropertySendsNativeUpdateAndVerifiesAuthoritativeValuePreservingOthers()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            var command = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(TokenUpdateDto.SetProperty, command.UpdateTokenPropertyMsg.Property);
            Assert.AreEqual("HP", command.UpdateTokenPropertyMsg.Values[0].StringValue);
            Assert.AreEqual("25", command.UpdateTokenPropertyMsg.Values[1].StringValue);
            var refresh = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual("map-a", refresh.GetZoneMsg.ZoneGuid);
            campaign.Zones[0].Tokens[0].Properties["HP"] = "25";
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1];
            while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().SetTokenPropertyAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", "HP", "25",
                (request, _) =>
                {
                    Assert.AreEqual("Rogue", request.TokenName);
                    Assert.IsTrue(request.CurrentValueExists);
                    Assert.AreEqual("17", request.CurrentRawValue);
                    Assert.AreEqual("25", request.RequestedRawValue);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed);
            Assert.AreEqual("25", result.Cache.Campaign.Zones[0].Tokens[0].Properties["HP"]);
            Assert.AreEqual("42", result.Cache.Campaign.Zones[0].Tokens[0].Properties["AC"]);
        });
    }

    [TestMethod]
    public async Task SetTokenPropertyCanCreateMissingKeyAndDistinguishesEmptyValue()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            var command = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual("New Key", command.UpdateTokenPropertyMsg.Values[0].StringValue);
            Assert.AreEqual("", command.UpdateTokenPropertyMsg.Values[1].StringValue);
            await frames.ReadAsync(token);
            campaign.Zones[0].Tokens[0].Properties["New Key"] = "";
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().SetTokenPropertyAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", "New Key", "",
                (request, _) => { Assert.IsFalse(request.CurrentValueExists); Assert.IsNull(request.CurrentRawValue); return Task.FromResult(true); },
                verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed);
            Assert.IsTrue(result.ServerValueExists);
            Assert.AreEqual("", result.ServerRawValue);
        });
    }

    [TestMethod]
    public async Task DecliningPropertyUpdateSendsNoCommand()
    {
        var commandReceived = false;
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); commandReceived = true; } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().SetTokenPropertyAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", "HP", "25", (_, _) => Task.FromResult(false));
            Assert.IsTrue(result.Cancelled); Assert.IsFalse(result.CommandSent);
        });
        Assert.IsFalse(commandReceived);
    }

    [TestMethod]
    public async Task SetTokenPropertyValidatesMapAndToken()
    {
        foreach (var (map, token) in new[] { ("missing-map", "token-a"), ("map-a", "missing-token") })
        {
            await WithServerAsync(async (frames, _, ct) =>
            {
                await ReadHandshakeAsync(frames, ct); await SendAuthMethodAsync(frames, ct); await ReadHandshakeAsync(frames, ct);
                await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), ct);
                await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), ct);
                try { await CampaignSnapshotReader.ReadMessageAsync(frames, ct); Assert.Fail("Unexpected update command."); } catch (EndOfStreamException) { }
            }, async port => await Assert.ThrowsAsync<InvalidOperationException>(() =>
                new MapToolSession().SetTokenPropertyAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                    map, token, "HP", "25", (_, _) => Task.FromResult(true))));
        }
    }

    [TestMethod]
    public async Task SetTokenPropertyTimeoutAndDisconnectAreNotReportedAsSuccess()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.ReadAsync(token);
            await Task.Delay(500, token);
        }, async port => await Assert.ThrowsAsync<TimeoutException>(() =>
            new MapToolSession().SetTokenPropertyAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", "token-a", "HP", "25", (_, _) => Task.FromResult(true), verificationTimeout: TimeSpan.FromMilliseconds(100))));

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.ReadAsync(token);
        }, async port => await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() =>
            new MapToolSession().SetTokenPropertyAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", "token-a", "HP", "25", (_, _) => Task.FromResult(true), verificationTimeout: TimeSpan.FromSeconds(2))));
    }

    [TestMethod]
    public async Task AdvanceInitiativeSendsNativeListAndVerifiesAuthoritativeRollover()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            campaign.Zones[0].Initiative.Current = 1;
            campaign.Zones[0].Initiative.Round = 1;
            campaign.Zones[0].Initiative.HideNpc = true;
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            var initialRefresh = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.GetZoneMsg, initialRefresh.MessageTypeCase);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var preflight = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.GetZoneMsg, preflight.MessageTypeCase);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var command = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.UpdateInitiativeMsg, command.MessageTypeCase);
            Assert.AreEqual(0, command.UpdateInitiativeMsg.List.Current);
            Assert.AreEqual(2, command.UpdateInitiativeMsg.List.Round);
            Assert.IsTrue(command.UpdateInitiativeMsg.List.HideNpc);
            Assert.AreEqual(2, command.UpdateInitiativeMsg.List.Tokens.Count);
            Assert.IsTrue(command.UpdateInitiativeMsg.List.Tokens[1].Holding);
            campaign.Zones[0].Initiative = command.UpdateInitiativeMsg.List;
            var verificationRefresh = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual("map-a", verificationRefresh.GetZoneMsg.ZoneGuid);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().AdvanceInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", (request, _) =>
                {
                    Assert.AreEqual("Hall", request.MapName);
                    Assert.AreEqual("Rogue", request.CurrentTokenName);
                    Assert.AreEqual("Goblin", request.ProposedTokenName);
                    Assert.AreEqual(1, request.CurrentRound);
                    Assert.AreEqual(2, request.ProposedRound);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed);
            Assert.AreEqual(2, result.Cache.Campaign.Zones[0].Initiative.Round);
            Assert.AreEqual(0, result.Cache.Campaign.Zones[0].Initiative.Current);
            Assert.IsTrue(result.Cache.Campaign.Zones[0].Initiative.HideNpc);
        });
    }

    [TestMethod]
    public async Task AdvanceInitiativeEmptyListIsNativeNoOpAndConfirmationCanCancel()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); campaign.Zones[0].Initiative.Tokens.Clear();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            var get = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.GetZoneMsg, get.MessageTypeCase);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().AdvanceInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", (_, _) => throw new AssertFailedException("Empty list should not prompt."));
            Assert.IsTrue(result.NoEntries); Assert.IsFalse(result.CommandSent);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Cancelled operation sent an update."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().AdvanceInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", (_, _) => Task.FromResult(false));
            Assert.IsTrue(result.Cancelled); Assert.IsFalse(result.CommandSent);
        });
    }

    [TestMethod]
    public async Task AdvanceInitiativeRejectsInvalidMapAndDetectsInterveningChange()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Unexpected refresh request."); } catch (EndOfStreamException) { }
        }, async port => await Assert.ThrowsAsync<InvalidOperationException>(() =>
            new MapToolSession().AdvanceInitiativeAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "missing-map", (_, _) => Task.FromResult(true))));

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token);
            campaign.Zones[0].Initiative.Tokens[0].Holding = true;
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Concurrent change should abort before command."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().AdvanceInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", (_, _) => Task.FromResult(true));
            Assert.IsTrue(result.ConcurrentChange); Assert.IsFalse(result.CommandSent);
        });
    }

    [TestMethod]
    public async Task AdvanceInitiativeTimesOutAndReportsDisconnectBeforeVerification()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.ReadAsync(token); // update and authoritative refresh request
            await Task.Delay(500, token);
        }, async port =>
        {
            var result = await new MapToolSession().AdvanceInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", (_, _) => Task.FromResult(true),
                verificationTimeout: TimeSpan.FromMilliseconds(100));
            Assert.IsTrue(result.CommandSent);
            Assert.IsFalse(result.Confirmed);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.ReadAsync(token);
        }, async port => await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() =>
            new MapToolSession().AdvanceInitiativeAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", (_, _) => Task.FromResult(true), verificationTimeout: TimeSpan.FromSeconds(2))));
    }

    [TestMethod]
    public async Task AddTokenToInitiativeAddsStringValueAndVerifiesFullList()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            campaign.Zones[0].Initiative.Current = 1;
            campaign.Zones[0].Initiative.Round = 6;
            campaign.Zones[0].Initiative.HideNpc = true;
            campaign.Zones[0].Initiative.Tokens[0].State = "ready";
            campaign.Zones[0].Initiative.Tokens[1].Holding = true;
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var update = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.UpdateInitiativeMsg, update.MessageTypeCase);
            var list = update.UpdateInitiativeMsg.List;
            Assert.AreEqual(3, list.Tokens.Count);
            Assert.AreEqual("token-b", list.Tokens[2].TokenId);
            Assert.AreEqual("10", list.Tokens[2].State);
            Assert.IsFalse(list.Tokens[2].Holding);
            Assert.AreEqual(1, list.Current); Assert.AreEqual(6, list.Round); Assert.IsTrue(list.HideNpc);
            Assert.AreEqual("ready", list.Tokens[0].State); Assert.IsTrue(list.Tokens[1].Holding);
            campaign.Zones[0].Initiative = list;
            await frames.ReadAsync(token); // authoritative GetZone
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().AddTokenToInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-b", "10", (request, _) =>
                {
                    Assert.AreEqual("Hall", request.MapName); Assert.AreEqual("Goblin", request.TokenName);
                    Assert.AreEqual("token-b", request.TokenId); Assert.AreEqual("10", request.InitiativeValue);
                    Assert.AreEqual(1, request.CurrentState.Current); Assert.AreEqual(1, request.ProposedState.Current);
                    Assert.AreEqual("Rogue", request.CurrentActiveTokenName); Assert.AreEqual("Rogue", request.ProposedActiveTokenName);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed); Assert.IsTrue(result.CommandSent);
            Assert.AreEqual(2, result.Cache.Campaign.Zones[0].Tokens.Count, "The initiative add must not create a map token.");
            Assert.AreEqual(3, result.Cache.Campaign.Zones[0].Initiative.Tokens.Count);
        });
    }

    [TestMethod]
    public async Task RemoveTokenFromInitiativePreservesMapTokenAndVerifiesActiveAdjustment()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); campaign.Zones[0].Initiative.Current = 1; campaign.Zones[0].Initiative.Round = 9;
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var update = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.UpdateInitiativeMsg, update.MessageTypeCase);
            Assert.AreEqual(1, update.UpdateInitiativeMsg.List.Tokens.Count);
            Assert.AreEqual("token-b", update.UpdateInitiativeMsg.List.Tokens[0].TokenId);
            Assert.AreEqual(0, update.UpdateInitiativeMsg.List.Current);
            Assert.AreEqual(9, update.UpdateInitiativeMsg.List.Round);
            campaign.Zones[0].Initiative = update.UpdateInitiativeMsg.List;
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().RemoveTokenFromInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", (request, _) =>
                {
                    Assert.AreEqual("Rogue", request.TokenName); Assert.AreEqual(1, request.CurrentState.Current);
                    Assert.AreEqual(0, request.ProposedState.Current); Assert.AreEqual("Goblin", request.ProposedActiveTokenName);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed); Assert.AreEqual(2, result.Cache.Campaign.Zones[0].Tokens.Count);
            Assert.IsTrue(result.Cache.Campaign.Zones[0].Tokens.Any(item => item.Id == "token-a"), "Removing initiative must retain the map token.");
        });
    }

    [TestMethod]
    public async Task InitiativeEntryChangesHandleCancellationNoOpAndConcurrentChange()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Cancelled request sent another message."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().AddTokenToInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-b", "10", (_, _) => Task.FromResult(false));
            Assert.IsTrue(result.Cancelled); Assert.IsFalse(result.CommandSent);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            campaign.Zones[0].Tokens.Add(new TokenDto { Id = "token-c", Name = "Elf", Layer = "TOKEN" });
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("No-op removal should not send a replacement."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().RemoveTokenFromInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-c", (_, _) => Task.FromResult(true));
            Assert.IsTrue(result.Confirmed); Assert.IsTrue(result.NoChange); Assert.IsFalse(result.CommandSent);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); campaign.Zones[0].Initiative.Tokens[0].State = "changed";
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Concurrent change must prevent replacement."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().RemoveTokenFromInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", (_, _) => Task.FromResult(true));
            Assert.IsTrue(result.ConcurrentChange); Assert.IsFalse(result.CommandSent);
        });
    }

    [TestMethod]
    public async Task InitiativeEntryChangesValidateIdsAndHandleTimeoutAndDisconnect()
    {
        await AssertInitiativeEntryRejectedAsync("missing-map", "token-a");
        await AssertInitiativeEntryRejectedAsync("map-a", "missing-token");

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.ReadAsync(token); await Task.Delay(500, token);
        }, async port =>
        {
            var result = await new MapToolSession().AddTokenToInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-b", "10", (_, _) => Task.FromResult(true),
                verificationTimeout: TimeSpan.FromMilliseconds(100));
            Assert.IsTrue(result.CommandSent); Assert.IsFalse(result.Confirmed);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.ReadAsync(token);
        }, async port => await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() =>
            new MapToolSession().RemoveTokenFromInitiativeAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", "token-a", (_, _) => Task.FromResult(true), verificationTimeout: TimeSpan.FromSeconds(2))));
    }

    private static async Task AssertInitiativeEntryRejectedAsync(string mapId, string tokenId)
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Invalid target caused a refresh or update."); } catch (EndOfStreamException) { }
        }, async port => await Assert.ThrowsAsync<InvalidOperationException>(() =>
            new MapToolSession().AddTokenToInitiativeAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                mapId, tokenId, "10", (_, _) => Task.FromResult(true))));
    }

    [TestMethod]
    public async Task SetInitiativeValueAsyncUpdatesActiveAndDuplicateEntriesWithoutSorting()
    {
        var ownerValues = new List<string>();
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            campaign.Zones[0].Initiative.Current = 2;
            campaign.Zones[0].Initiative.Round = 8;
            campaign.Zones[0].Initiative.Tokens[0].State = "12.00";
            campaign.Zones[0].Initiative.Tokens[1].State = "13.11";
            campaign.Zones[0].Initiative.Tokens.Add(new TokenInitiativeDto { TokenId = "token-a", State = "14.1", Holding = false });
            campaign.Zones[0].Initiative.Tokens[1].Holding = true;
            campaign.Zones[0].Initiative.Tokens[2].Holding = false;
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);

            var first = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            var second = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            CollectionAssert.AreEqual(new[] { 2, 1 }, new[] { first.UpdateTokenInitiativeMsg.Index, second.UpdateTokenInitiativeMsg.Index });
            foreach (var message in new[] { first, second })
            {
                Assert.AreEqual(Message.MessageTypeOneofCase.UpdateTokenInitiativeMsg, message.MessageTypeCase);
                var update = message.UpdateTokenInitiativeMsg;
                Assert.AreEqual("map-a", update.ZoneGuid); Assert.AreEqual("token-a", update.TokenGuid);
                Assert.AreEqual("13.2", update.State);
                var entry = campaign.Zones[0].Initiative.Tokens[update.Index];
                Assert.AreEqual(entry.Holding, update.IsHolding);
                entry.State = update.State;
                ownerValues.Add(entry.State);
            }
            Assert.AreEqual("12.00", campaign.Zones[0].Initiative.Tokens[0].State);
            Assert.AreEqual(2, campaign.Zones[0].Initiative.Current);
            Assert.AreEqual(8, campaign.Zones[0].Initiative.Round);

            await frames.ReadAsync(token); // authoritative map refresh
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().SetInitiativeValueAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", "13.2", (request, _) =>
                {
                    Assert.AreEqual(InitiativeEntryOperation.SetValue, request.Operation);
                    Assert.AreEqual("Rogue", request.TokenName); Assert.AreEqual("13.11", request.CurrentState.Tokens[1].State);
                    Assert.AreEqual("14.1", request.CurrentState.Tokens[2].State);
                    Assert.AreEqual("13.2", request.ProposedState.Tokens[1].State);
                    Assert.AreEqual("13.2", request.ProposedState.Tokens[2].State);
                    Assert.AreEqual(2, request.ProposedState.Current); Assert.AreEqual(8, request.ProposedState.Round);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed); Assert.IsTrue(result.CommandSent);
            Assert.AreEqual(2, result.Cache.Campaign.Zones[0].Initiative.Tokens.Count(entry => entry.TokenId == "token-a"));
            Assert.AreEqual(2, result.Cache.Campaign.Zones[0].Initiative.Current);
            Assert.AreEqual(8, result.Cache.Campaign.Zones[0].Initiative.Round);
        });
        CollectionAssert.AreEqual(new[] { "13.2", "13.2" }, ownerValues.ToArray());
    }

    [TestMethod]
    public async Task SortInitiativeAsyncSendsFullListAndVerifiesActiveEntryAndCache()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            var list = campaign.Zones[0].Initiative;
            list.Current = 1; list.Round = 4;
            list.Tokens[0].State = "13.11"; list.Tokens[1].State = "14.2";
            list.Tokens[1].Holding = true;
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var update = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.UpdateInitiativeMsg, update.MessageTypeCase);
            var proposed = update.UpdateInitiativeMsg.List;
            CollectionAssert.AreEqual(new[] { "token-a", "token-b" }, proposed.Tokens.Select(entry => entry.TokenId).ToArray());
            Assert.AreEqual(0, proposed.Current); Assert.AreEqual(4, proposed.Round); Assert.IsTrue(proposed.Tokens[0].Holding); Assert.IsFalse(proposed.Tokens[1].Holding);
            campaign.Zones[0].Initiative = proposed;
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().SortInitiativeAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", InitiativeSortDirection.Descending,
                (request, _) =>
                {
                    Assert.AreEqual("Rogue", request.CurrentActiveTokenName);
                    Assert.AreEqual("Rogue", request.ProposedActiveTokenName);
                    Assert.AreEqual(4, request.ProposedState.Round);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed); Assert.IsTrue(result.CommandSent);
            Assert.AreEqual("token-a", result.Cache.Campaign.Zones[0].Initiative.Tokens[result.Cache.Campaign.Zones[0].Initiative.Current].TokenId);
        });
    }

    [TestMethod]
    public async Task SortInitiativeAsyncNoOpCancellationAndConcurrentChangeDoNotSendUpdate()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); campaign.Zones[0].Initiative.Tokens[0].State = "2"; campaign.Zones[0].Initiative.Tokens[1].State = "1";
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            for (var i = 0; i < 1; i++)
            {
                await frames.ReadAsync(token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("No-op must not send a mutation."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var called = false;
            var result = await new MapToolSession().SortInitiativeAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", InitiativeSortDirection.Descending, (_, _) => { called = true; return Task.FromResult(true); });
            Assert.IsTrue(result.NoChange); Assert.IsFalse(result.CommandSent); Assert.IsFalse(called);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            campaign.Zones[0].Initiative.Tokens[0].State = "1";
            campaign.Zones[0].Initiative.Tokens[1].State = "2";
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            for (var i = 0; i < 2; i++)
            {
                await frames.ReadAsync(token);
                if (i == 1) campaign.Zones[0].Initiative.Tokens[0].State = "intervening";
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Concurrent update must abort mutation."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().SortInitiativeAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", InitiativeSortDirection.Descending, (_, _) => Task.FromResult(true));
            Assert.IsTrue(result.ConcurrentChange); Assert.IsFalse(result.CommandSent);
        });
    }

    [TestMethod]
    public async Task MoveInitiativeEntryAsyncSendsConfirmedIndexedMoveAndVerifiesAuthority()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            var list = campaign.Zones[0].Initiative; list.Current = 1; list.Round = 6;
            list.Tokens[0].TokenId = "token-a"; list.Tokens[0].State = "10"; list.Tokens[0].Holding = true;
            list.Tokens[1].TokenId = "token-a"; list.Tokens[1].State = "11"; list.Tokens[1].Holding = false;
            list.Tokens.Add(new TokenInitiativeDto { TokenId = "token-b", State = "12", Holding = true });
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var update = Message.Parser.ParseFrom(await frames.ReadAsync(token)).UpdateInitiativeMsg.List;
            CollectionAssert.AreEqual(new[] { "token-a", "token-b", "token-a" }, update.Tokens.Select(entry => entry.TokenId).ToArray());
            Assert.AreEqual(2, update.Current); Assert.AreEqual(6, update.Round);
            Assert.AreEqual("10", update.Tokens[0].State); Assert.IsTrue(update.Tokens[0].Holding);
            Assert.AreEqual("11", update.Tokens[2].State); Assert.IsFalse(update.Tokens[2].Holding);
            Assert.AreEqual("12", update.Tokens[1].State); Assert.IsTrue(update.Tokens[1].Holding);
            campaign.Zones[0].Initiative = update;
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().MoveInitiativeEntryAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", 2, InitiativeMoveDirection.Up,
                (request, _) =>
                {
                    Assert.AreEqual(2, request.EntryIndex); Assert.AreEqual(InitiativeMoveDirection.Up, request.Direction);
                    Assert.AreEqual(1, request.CurrentState.Current); Assert.AreEqual(2, request.ProposedState.Current);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed); Assert.IsTrue(result.CommandSent); Assert.IsFalse(result.ConcurrentChange);
            Assert.AreEqual("token-a", result.Cache.Campaign.Zones[0].Initiative.Tokens[0].TokenId);
            Assert.AreEqual(2, result.Cache.Campaign.Zones[0].Initiative.Current);
        });
    }

    [TestMethod]
    public async Task MoveInitiativeEntryCancellationAndConcurrentChangeDoNotSendUpdate()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Cancellation must not send an update."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().MoveInitiativeEntryAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", 0, InitiativeMoveDirection.Down,
                (_, _) => Task.FromResult(false));
            Assert.IsTrue(result.Cancelled); Assert.IsFalse(result.CommandSent);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            for (var i = 0; i < 2; i++)
            {
                await frames.ReadAsync(token);
                if (i == 1) campaign.Zones[0].Initiative.Tokens[0].State = "intervening";
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Concurrent modification must not send an update."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().MoveInitiativeEntryAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", 0, InitiativeMoveDirection.Down,
                (_, _) => Task.FromResult(true));
            Assert.IsTrue(result.ConcurrentChange); Assert.IsFalse(result.CommandSent);
        });
    }

    [TestMethod]
    public async Task SetInitiativeHoldingAsyncUpdatesOneActiveOrDuplicateOccurrenceAndVerifiesAuthority()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); var list = campaign.Zones[0].Initiative;
            list.Current = 1; list.Round = 8; list.HideNpc = true;
            list.Tokens[0].TokenId = "token-a"; list.Tokens[0].State = "13.11"; list.Tokens[0].Holding = false;
            list.Tokens[1].TokenId = "token-a"; list.Tokens[1].State = "ready"; list.Tokens[1].Holding = false;
            list.Tokens.Add(new TokenInitiativeDto { TokenId = "token-b", State = "22", Holding = true });
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var update = Message.Parser.ParseFrom(await frames.ReadAsync(token)).UpdateTokenInitiativeMsg;
            Assert.AreEqual("map-a", update.ZoneGuid); Assert.AreEqual("token-a", update.TokenGuid);
            Assert.AreEqual(0, update.Index); Assert.IsTrue(update.IsHolding); Assert.AreEqual("13.11", update.State);
            campaign.Zones[0].Initiative.Tokens[update.Index].Holding = update.IsHolding;
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().SetInitiativeHoldingAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", 0, true,
                (request, _) =>
                {
                    Assert.AreEqual(0, request.EntryIndex); Assert.IsFalse(request.CurrentState.Tokens[0].Holding);
                    Assert.IsTrue(request.ProposedState.Tokens[0].Holding);
                    Assert.IsFalse(request.ProposedState.Tokens[1].Holding, "The duplicate row stays unchanged.");
                    Assert.AreEqual("13.11", request.ProposedState.Tokens[0].State);
                    Assert.AreEqual(1, request.ProposedState.Current); Assert.AreEqual(8, request.ProposedState.Round);
                    Assert.IsTrue(request.ProposedState.HideNpc);
                    return Task.FromResult(true);
                }, verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed); Assert.IsTrue(result.CommandSent); Assert.IsFalse(result.NoChange);
            var verified = result.Cache.Campaign.Zones[0].Initiative;
            Assert.IsTrue(verified.Tokens[0].Holding); Assert.IsFalse(verified.Tokens[1].Holding);
            Assert.AreEqual("13.11", verified.Tokens[0].State); Assert.AreEqual(1, verified.Current); Assert.AreEqual(8, verified.Round);
        });

        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); campaign.Zones[0].Initiative.Current = 1;
            campaign.Zones[0].Initiative.Tokens[1].Holding = true;
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var update = Message.Parser.ParseFrom(await frames.ReadAsync(token)).UpdateTokenInitiativeMsg;
            Assert.AreEqual(1, update.Index); Assert.IsFalse(update.IsHolding); Assert.IsNull(update.State);
            campaign.Zones[0].Initiative.Tokens[update.Index].Holding = update.IsHolding;
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().SetInitiativeHoldingAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", 1, false, (_, _) => Task.FromResult(true),
                verificationTimeout: TimeSpan.FromSeconds(2));
            Assert.IsTrue(result.Confirmed); Assert.IsTrue(result.CommandSent);
            Assert.IsFalse(result.Cache.Campaign.Zones[0].Initiative.Tokens[1].Holding);
        });
    }

    [TestMethod]
    public async Task SetInitiativeHoldingAsyncNoOpCancellationAndConcurrentChangeDoNotSendUpdate()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("No-op must not send a mutation."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var called = false;
            var result = await new MapToolSession().SetInitiativeHoldingAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", 1, true,
                (_, _) => { called = true; return Task.FromResult(true); });
            Assert.IsTrue(result.NoChange); Assert.IsFalse(result.CommandSent); Assert.IsFalse(called);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            for (var i = 0; i < 2; i++)
            {
                await frames.ReadAsync(token);
                if (i == 1) campaign.Zones[0].Initiative.Tokens[0].State = "intervening";
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            }
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Concurrent change must prevent update."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().SetInitiativeHoldingAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", 1, false, (_, _) => Task.FromResult(true));
            Assert.IsTrue(result.ConcurrentChange); Assert.IsFalse(result.CommandSent);
        });
    }

    [TestMethod]
    public async Task SetInitiativeHoldingAsyncReportsTimeoutAndDisconnectBeforeVerification()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.ReadAsync(token); await Task.Delay(500, token);
        }, async port =>
        {
            var result = await new MapToolSession().SetInitiativeHoldingAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", 0, true, (_, _) => Task.FromResult(true),
                verificationTimeout: TimeSpan.FromMilliseconds(100));
            Assert.IsTrue(result.CommandSent); Assert.IsFalse(result.Confirmed);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.ReadAsync(token);
        }, async port =>
        {
            var error = await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() =>
                new MapToolSession().SetInitiativeHoldingAsync("127.0.0.1", port, "MCP-GM",
                    AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", 0, true, (_, _) => Task.FromResult(true),
                    verificationTimeout: TimeSpan.FromSeconds(2)));
            StringAssert.Contains(error.Message, "before initiative holding could be verified");
        });
    }

    [TestMethod]
    public async Task SetInitiativeValueAsyncUpdatesNonActiveEntryAndSupportsFractionalStrings()
    {
        var values = new[] { "10", "13.11", "14.1", "14.11", "14.2" };
        foreach (var value in values)
        {
            await WithServerAsync(async (frames, stream, token) =>
            {
                await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
                await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
                var campaign = CreateCampaign(); campaign.Zones[0].Initiative.Current = 1; campaign.Zones[0].Initiative.Round = 6;
                await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
                await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
                await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
                var update = Message.Parser.ParseFrom(await frames.ReadAsync(token)).UpdateTokenInitiativeMsg;
                Assert.AreEqual(0, update.Index); Assert.AreEqual("token-b", update.TokenGuid); Assert.AreEqual(value, update.State);
                campaign.Zones[0].Initiative.Tokens[0].State = update.State;
                await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
                var buffer = new byte[1]; while (await stream.ReadAsync(buffer, token) > 0) { }
            }, async port =>
            {
                var result = await new MapToolSession().SetInitiativeValueAsync("127.0.0.1", port, "MCP-GM",
                    AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-b", value, (_, _) => Task.FromResult(true),
                    verificationTimeout: TimeSpan.FromSeconds(2));
                Assert.IsTrue(result.Confirmed); Assert.AreEqual(value, result.Cache.Campaign.Zones[0].Initiative.Tokens[0].State);
                Assert.AreEqual(1, result.Cache.Campaign.Zones[0].Initiative.Current); Assert.AreEqual(6, result.Cache.Campaign.Zones[0].Initiative.Round);
            });
        }
    }

    [TestMethod]
    public async Task SetInitiativeValueAsyncCancellationAndConcurrentChangePreventUpdate()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Cancelled update sent a second refresh or mutation."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().SetInitiativeValueAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", "token-a", "13.2", (_, _) => Task.FromResult(false));
            Assert.IsTrue(result.Cancelled); Assert.IsFalse(result.CommandSent);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); campaign.Zones[0].Initiative.Tokens[0].State = "intervening";
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Concurrent change must prevent the update."); } catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().SetInitiativeValueAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", "token-a", "13.2", (_, _) => Task.FromResult(true));
            Assert.IsTrue(result.ConcurrentChange); Assert.IsFalse(result.CommandSent);
        });
    }

    [TestMethod]
    public async Task SetInitiativeValueAsyncRejectsMissingEntriesAndHandlesTimeoutAndDisconnect()
    {
        await AssertSetInitiativeValueRejectedAsync("missing-map", "token-a");
        await AssertSetInitiativeValueRejectedAsync("map-a", "missing-token");

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); campaign.Zones[0].Initiative.Tokens.Clear();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Missing initiative entry must not send an update."); } catch (EndOfStreamException) { }
        }, async port => await Assert.ThrowsAsync<InvalidOperationException>(() =>
            new MapToolSession().SetInitiativeValueAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", "token-a", "13.2", (_, _) => Task.FromResult(true))));

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await Task.Delay(500, token);
        }, async port =>
        {
            var result = await new MapToolSession().SetInitiativeValueAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", "token-a", "13.2", (_, _) => Task.FromResult(true), verificationTimeout: TimeSpan.FromMilliseconds(100));
            Assert.IsTrue(result.CommandSent); Assert.IsFalse(result.Confirmed);
        });

        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign(); await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token); await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            await frames.ReadAsync(token);
        }, async port => await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() =>
            new MapToolSession().SetInitiativeValueAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                "map-a", "token-a", "13.2", (_, _) => Task.FromResult(true), verificationTimeout: TimeSpan.FromSeconds(2))));
    }

    private static async Task AssertSetInitiativeValueRejectedAsync(string mapId, string tokenId)
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token); await SendAuthMethodAsync(frames, token); await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); Assert.Fail("Invalid target must not trigger a map refresh or update."); } catch (EndOfStreamException) { }
        }, async port => await Assert.ThrowsAsync<InvalidOperationException>(() =>
            new MapToolSession().SetInitiativeValueAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                mapId, tokenId, "13.2", (_, _) => Task.FromResult(true))));
    }

    [TestMethod]
    public async Task MoveValidatesMapAndTokenBeforeSendingAnyCommand()
    {
        await AssertMoveRejectedAsync("missing-map", "token-a");
        await AssertMoveRejectedAsync("map-a", "missing-token");
    }

    [TestMethod]
    public async Task DecliningMoveSendsNoMovementCommand()
    {
        var receivedCommand = false;
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            try { await CampaignSnapshotReader.ReadMessageAsync(frames, token); receivedCommand = true; }
            catch (EndOfStreamException) { }
        }, async port =>
        {
            var result = await new MapToolSession().MoveTokenAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", 600, 500,
                (_, _) => Task.FromResult(false));
            Assert.IsTrue(result.Cancelled);
            Assert.IsFalse(result.CommandSent);
            Assert.AreEqual(123, result.Cache.Campaign.Zones[0].Tokens[0].X);
        });
        Assert.IsFalse(receivedCommand);
    }

    [TestMethod]
    public async Task StaleAuthoritativeRefreshIsNotReportedAsConfirmed()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await frames.ReadAsync(token); // Persistent movement command.
            var refresh = Message.Parser.ParseFrom(await frames.ReadAsync(token));
            Assert.AreEqual(Message.MessageTypeOneofCase.GetZoneMsg, refresh.MessageTypeCase);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = campaign.Zones[0] } }.ToByteArray(), token);
            var buffer = new byte[1];
            while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            var result = await new MapToolSession().MoveTokenAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", 600, 500,
                (_, _) => Task.FromResult(true), verificationTimeout: TimeSpan.FromMilliseconds(150));
            Assert.IsTrue(result.CommandSent);
            Assert.IsFalse(result.Confirmed);
            Assert.AreEqual(123, result.ServerX);
            Assert.AreEqual(456, result.ServerY);
            Assert.AreEqual(123, result.Cache.Campaign.Zones[0].Tokens[0].X);
        });
    }

    private static async Task AssertMoveRejectedAsync(string mapId, string tokenId)
    {
        var receivedCommand = false;
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            try
            {
                await CampaignSnapshotReader.ReadMessageAsync(frames, token);
                receivedCommand = true;
            }
            catch (EndOfStreamException) { }
        }, async port =>
        {
            await Assert.ThrowsAsync<InvalidOperationException>(() =>
                new MapToolSession().MoveTokenAsync("127.0.0.1", port, "MCP-GM",
                    AuthenticationTests.Fixtures.Vectors[0].Password, mapId, tokenId, 1, 2,
                    (_, _) => Task.FromResult(true), snapshotTimeout: TimeSpan.FromSeconds(2)));
        });
        Assert.IsFalse(receivedCommand, "A move command was sent despite an unknown map ID.");
    }

    [TestMethod]
    public async Task MoveTimesOutWithoutAuthoritativeMapResponse()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            await frames.ReadAsync(token); // Persistent movement command.
            await frames.ReadAsync(token); // Targeted GetZone request.
            var buffer = new byte[1];
            while (await stream.ReadAsync(buffer, token) > 0) { }
        }, async port =>
        {
            await Assert.ThrowsAsync<TimeoutException>(() =>
                new MapToolSession().MoveTokenAsync("127.0.0.1", port, "MCP-GM",
                    AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", 600, 500,
                    (_, _) => Task.FromResult(true), verificationTimeout: TimeSpan.FromMilliseconds(150)));
        });
    }

    [TestMethod]
    public async Task MoveReportsDisconnectBeforeVerification()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = CreateCampaign() } }.ToByteArray(), token);
            await frames.ReadAsync(token); // Persistent movement command.
            await frames.ReadAsync(token); // Targeted GetZone request.
        }, async port =>
        {
            var error = await Assert.ThrowsAsync<MapToolSession.MapToolConnectionLostException>(() =>
                new MapToolSession().MoveTokenAsync("127.0.0.1", port, "MCP-GM",
                    AuthenticationTests.Fixtures.Vectors[0].Password, "map-a", "token-a", 600, 500,
                    (_, _) => Task.FromResult(true), verificationTimeout: TimeSpan.FromSeconds(2)));
            StringAssert.Contains(error.Message, "disconnected before movement could be verified");
        });
    }

    private static CampaignDto CreateCampaign()
    {
        var campaign = new CampaignDto { Id = "campaign-1", Name = "The Test Campaign" };
        var map = new ZoneDto { Id = "map-a", Name = "Hall" };
        var rogue = new TokenDto { Id = "token-a", Name = "Rogue", X = 123, Y = 456, Layer = "TOKEN" };
        rogue.Properties.Add("HP", "17");
        rogue.Properties.Add("AC", "42");
        map.Tokens.Add(rogue);
        map.Tokens.Add(new TokenDto { Id = "token-b", Name = "Goblin", X = 12, Y = 34, Layer = "OBJECT" });
        map.Initiative = new InitiativeListDto { Current = 1, Round = 6, ZoneId = "map-a" };
        map.Initiative.Tokens.Add(new TokenInitiativeDto { TokenId = "token-b", State = "ready" });
        map.Initiative.Tokens.Add(new TokenInitiativeDto { TokenId = "token-a", Holding = true });
        campaign.Zones.Add(map);
        campaign.Zones.Add(new ZoneDto { Id = "map-b", Name = "Cellar" });
        return campaign;
    }

    [TestMethod]
    [DataRow("advance", "before")]
    [DataRow("advance", "during")]
    [DataRow("advance", "wrong-zone")]
    [DataRow("advance", "changed-zone")]
    [DataRow("advance", "valid")]
    [DataRow("add", "before")]
    [DataRow("add", "during")]
    [DataRow("add", "wrong-zone")]
    [DataRow("add", "changed-zone")]
    [DataRow("add", "valid")]
    [DataRow("remove", "before")]
    [DataRow("remove", "during")]
    [DataRow("remove", "wrong-zone")]
    [DataRow("remove", "changed-zone")]
    [DataRow("remove", "valid")]
    [DataRow("value", "before")]
    [DataRow("value", "during")]
    [DataRow("value", "wrong-zone")]
    [DataRow("value", "changed-zone")]
    [DataRow("value", "valid")]
    [DataRow("sort", "before")]
    [DataRow("sort", "during")]
    [DataRow("sort", "wrong-zone")]
    [DataRow("sort", "changed-zone")]
    [DataRow("sort", "valid")]
    [DataRow("move", "before")]
    [DataRow("move", "during")]
    [DataRow("move", "wrong-zone")]
    [DataRow("move", "changed-zone")]
    [DataRow("move", "valid")]
    [DataRow("holding", "before")]
    [DataRow("holding", "during")]
    [DataRow("holding", "wrong-zone")]
    [DataRow("holding", "changed-zone")]
    [DataRow("holding", "valid")]
    public async Task InitiativeAuthoritativeTargetsAreValidated(string operation, string scenario)
    {
        var confirmationCalled = false;
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            var zone = campaign.Zones[0];
            zone.Initiative.Tokens[0].State = "10";
            zone.Initiative.Tokens[1].State = "20";
            var original = zone.Initiative.Clone();
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);

            await AssertInitiativeRefreshAsync(frames, token);
            if (scenario == "before") zone.Tokens.RemoveAt(1);
            if (scenario == "wrong-zone") zone.Initiative.ZoneId = "map-b";
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            if (scenario is "before" or "wrong-zone")
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }

            await AssertInitiativeRefreshAsync(frames, token);
            Assert.IsTrue(confirmationCalled);
            if (scenario == "during")
            {
                zone.Tokens.RemoveAt(1);
                Assert.AreEqual(original, zone.Initiative);
            }
            if (scenario == "changed-zone") zone.Initiative.ZoneId = "map-b";
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            if (scenario != "valid")
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }

            await ApplyInitiativeMutationAsync(frames, zone, token);
            await AssertInitiativeRefreshAsync(frames, token);
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
        }, async port =>
        {
            Task<bool> Confirm(CancellationToken _)
            {
                confirmationCalled = true;
                return Task.FromResult(true);
            }
            if (scenario is "before" or "wrong-zone")
            {
                await Assert.ThrowsAsync<InvalidOperationException>(() =>
                    RunInitiativeMutationAsync(port, operation, Confirm, TimeSpan.FromSeconds(2)));
                Assert.IsFalse(confirmationCalled);
                return;
            }
            var result = await RunInitiativeMutationAsync(port, operation, Confirm, TimeSpan.FromSeconds(2));
            Assert.IsTrue(confirmationCalled);
            Assert.AreEqual(scenario == "valid", result.Confirmed);
            Assert.AreEqual(scenario == "valid", result.CommandSent);
            Assert.AreEqual(scenario != "valid", result.ConcurrentChange);
        });
    }

    [TestMethod]
    [DataRow("advance", "slow-approval")]
    [DataRow("advance", "initial-timeout")]
    [DataRow("advance", "pre-send-timeout")]
    [DataRow("advance", "verification-timeout")]
    [DataRow("advance", "decline")]
    [DataRow("advance", "caller-cancel")]
    [DataRow("add", "slow-approval")]
    [DataRow("add", "initial-timeout")]
    [DataRow("add", "pre-send-timeout")]
    [DataRow("add", "verification-timeout")]
    [DataRow("add", "decline")]
    [DataRow("add", "caller-cancel")]
    [DataRow("remove", "slow-approval")]
    [DataRow("remove", "initial-timeout")]
    [DataRow("remove", "pre-send-timeout")]
    [DataRow("remove", "verification-timeout")]
    [DataRow("remove", "decline")]
    [DataRow("remove", "caller-cancel")]
    [DataRow("value", "slow-approval")]
    [DataRow("value", "initial-timeout")]
    [DataRow("value", "pre-send-timeout")]
    [DataRow("value", "verification-timeout")]
    [DataRow("value", "decline")]
    [DataRow("value", "caller-cancel")]
    [DataRow("sort", "slow-approval")]
    [DataRow("sort", "initial-timeout")]
    [DataRow("sort", "pre-send-timeout")]
    [DataRow("sort", "verification-timeout")]
    [DataRow("sort", "decline")]
    [DataRow("sort", "caller-cancel")]
    [DataRow("move", "slow-approval")]
    [DataRow("move", "initial-timeout")]
    [DataRow("move", "pre-send-timeout")]
    [DataRow("move", "verification-timeout")]
    [DataRow("move", "decline")]
    [DataRow("move", "caller-cancel")]
    [DataRow("holding", "slow-approval")]
    [DataRow("holding", "initial-timeout")]
    [DataRow("holding", "pre-send-timeout")]
    [DataRow("holding", "verification-timeout")]
    [DataRow("holding", "decline")]
    [DataRow("holding", "caller-cancel")]
    public async Task InitiativeConfirmationHasSeparateDeadline(string operation, string scenario)
    {
        var timeout = TimeSpan.FromMilliseconds(500);
        using var caller = new CancellationTokenSource();
        var confirmationCalled = false;
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            var zone = campaign.Zones[0];
            zone.Initiative.Tokens[0].State = "10";
            zone.Initiative.Tokens[1].State = "20";
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);

            await AssertInitiativeRefreshAsync(frames, token);
            if (scenario == "initial-timeout")
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            if (scenario is "decline" or "caller-cancel")
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }

            await AssertInitiativeRefreshAsync(frames, token);
            if (scenario == "pre-send-timeout")
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            await ApplyInitiativeMutationAsync(frames, zone, token);
            await AssertInitiativeRefreshAsync(frames, token);
            if (scenario == "verification-timeout")
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
        }, async port =>
        {
            async Task<bool> Confirm(CancellationToken token)
            {
                confirmationCalled = true;
                Assert.AreEqual(caller.Token, token);
                if (scenario is "slow-approval" or "decline")
                    await Task.Delay(timeout + TimeSpan.FromMilliseconds(250), token);
                if (scenario == "caller-cancel")
                {
                    caller.Cancel();
                    token.ThrowIfCancellationRequested();
                }
                return scenario != "decline";
            }

            if (scenario is "initial-timeout" or "pre-send-timeout")
            {
                await Assert.ThrowsAsync<TimeoutException>(() =>
                    RunInitiativeMutationAsync(port, operation, Confirm, timeout, caller.Token));
                Assert.AreEqual(scenario == "pre-send-timeout", confirmationCalled);
                return;
            }
            if (scenario == "caller-cancel")
            {
                await Assert.ThrowsAsync<OperationCanceledException>(() =>
                    RunInitiativeMutationAsync(port, operation, Confirm, timeout, caller.Token));
                Assert.IsTrue(confirmationCalled);
                return;
            }

            var result = await RunInitiativeMutationAsync(port, operation, Confirm, timeout, caller.Token);
            Assert.IsTrue(confirmationCalled);
            Assert.AreEqual(scenario == "slow-approval", result.Confirmed);
            Assert.AreEqual(scenario != "decline", result.CommandSent);
            Assert.AreEqual(scenario == "decline", result.Cancelled);
            Assert.IsFalse(result.ConcurrentChange);
        });
    }

    [TestMethod]
    [DataRow("advance", "before-confirmation")]
    [DataRow("advance", "before-send")]
    [DataRow("advance", "pre-send-refresh")]
    [DataRow("advance", "verification")]
    [DataRow("advance", "verified")]
    [DataRow("add", "before-confirmation")]
    [DataRow("add", "before-send")]
    [DataRow("add", "pre-send-refresh")]
    [DataRow("add", "verification")]
    [DataRow("add", "verified")]
    [DataRow("remove", "before-confirmation")]
    [DataRow("remove", "before-send")]
    [DataRow("remove", "pre-send-refresh")]
    [DataRow("remove", "verification")]
    [DataRow("remove", "verified")]
    [DataRow("value", "before-confirmation")]
    [DataRow("value", "before-send")]
    [DataRow("value", "pre-send-refresh")]
    [DataRow("value", "verification")]
    [DataRow("value", "verified")]
    [DataRow("sort", "before-confirmation")]
    [DataRow("sort", "before-send")]
    [DataRow("sort", "pre-send-refresh")]
    [DataRow("sort", "verification")]
    [DataRow("sort", "verified")]
    [DataRow("move", "before-confirmation")]
    [DataRow("move", "before-send")]
    [DataRow("move", "pre-send-refresh")]
    [DataRow("move", "verification")]
    [DataRow("move", "verified")]
    [DataRow("holding", "before-confirmation")]
    [DataRow("holding", "before-send")]
    [DataRow("holding", "pre-send-refresh")]
    [DataRow("holding", "verification")]
    [DataRow("holding", "verified")]
    public async Task InitiativeCancellationReportsTransmissionOutcome(string operation, string scenario)
    {
        using var caller = new CancellationTokenSource();
        var confirmationCalled = false;
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            var zone = campaign.Zones[0];
            zone.Initiative.Tokens[0].State = "10";
            zone.Initiative.Tokens[1].State = "20";
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            await AssertInitiativeRefreshAsync(frames, token);
            if (scenario == "before-confirmation")
            {
                caller.Cancel();
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            if (scenario == "before-send")
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }
            await AssertInitiativeRefreshAsync(frames, token);
            if (scenario == "pre-send-refresh")
            {
                caller.Cancel();
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            await ApplyInitiativeMutationAsync(frames, zone, token);
            await AssertInitiativeRefreshAsync(frames, token);
            if (scenario == "verification")
            {
                caller.Cancel();
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
        }, async port =>
        {
            Task<bool> Confirm(CancellationToken _)
            {
                confirmationCalled = true;
                if (scenario == "before-send") caller.Cancel();
                return Task.FromResult(true);
            }
            if (scenario is "before-confirmation" or "before-send" or "pre-send-refresh")
            {
                var error = await Assert.ThrowsAsync<OperationCanceledException>(() =>
                    RunInitiativeMutationAsync(port, operation, Confirm, TimeSpan.FromSeconds(2), caller.Token));
                Assert.IsFalse(error is InitiativeMutationInterruptedException);
                Assert.AreEqual(scenario != "before-confirmation", confirmationCalled);
                return;
            }
            if (scenario == "verification")
            {
                var error = await Assert.ThrowsAsync<InitiativeMutationInterruptedException>(() =>
                    RunInitiativeMutationAsync(port, operation, Confirm, TimeSpan.FromSeconds(2), caller.Token));
                Assert.AreEqual(1, error.CompletedWrites);
                Assert.IsFalse(error.WriteInProgress);
                StringAssert.Contains(error.Message, "Campaign state may have changed");
                StringAssert.Contains(error.Message, "Reconcile authoritative state before retrying");
                var diagnostic = OperationFailureDiagnostics.Describe(error, authenticated: true, initiativeOperation: true);
                StringAssert.Contains(diagnostic, "cancelled before authoritative verification");
                StringAssert.Contains(diagnostic, "Completed local mutation writes: 1");
                StringAssert.Contains(diagnostic, "Reconcile authoritative state before retrying");
                return;
            }
            var result = await RunInitiativeMutationAsync(port, operation, Confirm, TimeSpan.FromSeconds(2), caller.Token,
                diagnostic: message =>
                {
                    // These workflows announce verification immediately before returning a confirmed result.
                    if (message.StartsWith("Authoritative initiative state confirms", StringComparison.Ordinal) ||
                        message.StartsWith("Authoritative initiative list confirms", StringComparison.Ordinal))
                        caller.Cancel();
                });
            if (operation is "advance" or "add" or "remove" or "value")
                Assert.IsTrue(caller.IsCancellationRequested);
            caller.Cancel();
            Assert.IsTrue(result.Confirmed);
            Assert.IsTrue(result.CommandSent);
            Assert.IsFalse(result.Cancelled);
        });
    }

    [TestMethod]
    public async Task CancellationBetweenDuplicateValueUpdatesReportsPartialApplication()
    {
        using var caller = new CancellationTokenSource();
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            var zone = campaign.Zones[0];
            zone.Initiative.Tokens[0].State = "10";
            zone.Initiative.Tokens.Add(new TokenInitiativeDto { TokenId = "token-b", State = "20" });
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            for (var i = 0; i < 2; i++)
            {
                await AssertInitiativeRefreshAsync(frames, token);
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            }
            var message = await CampaignSnapshotReader.ReadMessageAsync(frames, token);
            Assert.AreEqual(Message.MessageTypeOneofCase.UpdateTokenInitiativeMsg, message.MessageTypeCase);
            Assert.AreEqual(2, message.UpdateTokenInitiativeMsg.Index);
            zone.Initiative.Tokens[2].State = message.UpdateTokenInitiativeMsg.State;
            await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
            Assert.AreEqual("10", zone.Initiative.Tokens[0].State);
            Assert.AreEqual("15", zone.Initiative.Tokens[2].State);
        }, async port =>
        {
            var session = new MapToolSession(message =>
            {
                if (message.StartsWith("Initiative value update 1 of 2 written", StringComparison.Ordinal))
                    caller.Cancel();
            });
            var error = await Assert.ThrowsAsync<InitiativeMutationInterruptedException>(() =>
                session.SetInitiativeValueAsync("127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password,
                    "map-a", "token-b", "15", (_, _) => Task.FromResult(true), caller.Token,
                    verificationTimeout: TimeSpan.FromSeconds(2)));
            Assert.AreEqual(1, error.CompletedWrites);
            Assert.IsFalse(error.WriteInProgress);
            StringAssert.Contains(error.Message, "possibly partially");
        });
    }

    [TestMethod]
    [DataRow("missing-map", "selected map was not present", true)]
    [DataRow("missing-token", "requested token was not present", true)]
    [DataRow("invalid-index", "entry index is outside", true)]
    [DataRow("missing-list", "no initiative list in the campaign snapshot", true)]
    [DataRow("missing-authoritative-list", "no authoritative initiative list", true)]
    [DataRow("wrong-zone", "belongs to a different map", true)]
    [DataRow("deleted-token", "target token is missing", true)]
    [DataRow("missing-entry", "has no authoritative initiative entry", true)]
    [DataRow("refresh-timeout", "Timed out waiting for an authoritative initiative refresh", true)]
    [DataRow("refresh-disconnected", "Authoritative initiative refresh failed", true)]
    [DataRow("refresh-malformed", "Authoritative initiative refresh failed", true)]
    [DataRow("post-confirmation-disconnected", "Authoritative initiative refresh failed", true)]
    [DataRow("verification-disconnected", "Reconcile authoritative state before retrying", true)]
    [DataRow("snapshot-disconnected", "closed the connection after authentication", true)]
    [DataRow("handshake-disconnected", "closed the connection before authentication", false)]
    [DataRow("authentication-rejected", "Authentication failed.", false)]
    public async Task InitiativeConsoleDiagnosticsIdentifyActualFailurePhase(string scenario, string expected, bool authenticatedExpected)
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            if (scenario == "handshake-disconnected") return;
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            if (scenario == "authentication-rejected")
            {
                await frames.WriteAsync(new HandshakeMsg { HandshakeResponseCodeMsg = HandshakeResponseCodeMsg.InvalidPassword }.ToByteArray(), token);
                return;
            }
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            if (scenario == "snapshot-disconnected") return;
            var campaign = CreateCampaign();
            var zone = campaign.Zones[0];
            if (scenario == "missing-list") zone.Initiative = null;
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);
            if (scenario is "missing-map" or "missing-token" or "invalid-index" or "missing-list")
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }

            await AssertInitiativeRefreshAsync(frames, token);
            if (scenario == "refresh-timeout")
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }
            if (scenario == "refresh-disconnected") return;
            if (scenario == "refresh-malformed")
            {
                await frames.WriteAsync(new byte[] { 0xff }, token);
                await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
                return;
            }
            if (scenario == "missing-authoritative-list") zone.Initiative = null;
            if (scenario == "wrong-zone") zone.Initiative!.ZoneId = "map-b";
            if (scenario == "deleted-token") zone.Tokens.RemoveAt(1);
            if (scenario == "missing-entry") zone.Initiative!.Tokens.Clear();
            await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
            if (scenario is "post-confirmation-disconnected" or "verification-disconnected")
            {
                await AssertInitiativeRefreshAsync(frames, token);
                if (scenario == "post-confirmation-disconnected") return;
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
                await ApplyInitiativeMutationAsync(frames, zone, token);
                await AssertInitiativeRefreshAsync(frames, token);
                return;
            }
            await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
        }, async port =>
        {
            var session = new MapToolSession();
            var authenticated = false;
            session.Authenticated += () => authenticated = true;
            const string host = "127.0.0.1";
            const string user = "MCP-GM";
            var password = AuthenticationTests.Fixtures.Vectors[0].Password;
            var timeout = TimeSpan.FromMilliseconds(500);
            Task Run() => scenario switch
            {
                "missing-token" => session.AddTokenToInitiativeAsync(host, port, user, password, "map-a", "missing-token", "15",
                    (_, _) => Task.FromResult(true), verificationTimeout: timeout),
                "invalid-index" => session.SetInitiativeHoldingAsync(host, port, user, password, "map-a", 99, true,
                    (_, _) => Task.FromResult(true), verificationTimeout: timeout),
                "missing-entry" => session.SetInitiativeValueAsync(host, port, user, password, "map-a", "token-b", "15",
                    (_, _) => Task.FromResult(true), verificationTimeout: timeout),
                _ => session.AdvanceInitiativeAsync(host, port, user, password, scenario == "missing-map" ? "missing-map" : "map-a",
                    (_, _) => Task.FromResult(true), verificationTimeout: timeout)
            };
            var error = await Assert.ThrowsAsync<Exception>(Run);
            Assert.AreEqual(authenticatedExpected, authenticated);
            var diagnostic = OperationFailureDiagnostics.Describe(error, authenticated, initiativeOperation: true);
            StringAssert.Contains(diagnostic, expected);
            Assert.IsFalse(diagnostic.Contains(password, StringComparison.Ordinal));
            if (authenticated)
                Assert.IsFalse(diagnostic.Contains("Authentication failed", StringComparison.Ordinal));
            if (scenario is "missing-map" or "missing-token" or "invalid-index" or "missing-list" or
                "missing-authoritative-list" or "wrong-zone" or "deleted-token" or "missing-entry" or
                "refresh-timeout" or "refresh-disconnected" or "refresh-malformed" or "post-confirmation-disconnected")
                StringAssert.Contains(diagnostic, "No mutation was sent");
            if (scenario == "authentication-rejected")
            {
                Assert.IsInstanceOfType<MapToolAuthenticationException>(error);
                StringAssert.Contains(diagnostic, "The server rejected the password.");
            }
        });
    }

    [TestMethod]
    [DataRow("advance", "initial")]
    [DataRow("advance", "pre-send")]
    [DataRow("advance", "verification")]
    [DataRow("add", "initial")]
    [DataRow("add", "pre-send")]
    [DataRow("add", "verification")]
    [DataRow("remove", "initial")]
    [DataRow("remove", "pre-send")]
    [DataRow("remove", "verification")]
    [DataRow("value", "initial")]
    [DataRow("value", "pre-send")]
    [DataRow("value", "verification")]
    [DataRow("sort", "initial")]
    [DataRow("sort", "pre-send")]
    [DataRow("sort", "verification")]
    [DataRow("move", "initial")]
    [DataRow("move", "pre-send")]
    [DataRow("move", "verification")]
    [DataRow("holding", "initial")]
    [DataRow("holding", "pre-send")]
    [DataRow("holding", "verification")]
    public async Task InitiativeRefreshRejectsPutZoneWithoutNestedZone(string operation, string phase)
    {
        var confirmationCalled = false;
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadHandshakeAsync(frames, token);
            await SendAuthMethodAsync(frames, token);
            await ReadHandshakeAsync(frames, token);
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } }.ToByteArray(), token);
            var campaign = CreateCampaign();
            var zone = campaign.Zones[0];
            zone.Initiative.Tokens[0].State = "10";
            zone.Initiative.Tokens[1].State = "20";
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = campaign } }.ToByteArray(), token);

            await AssertInitiativeRefreshAsync(frames, token);
            if (phase != "initial")
            {
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
                await AssertInitiativeRefreshAsync(frames, token);
            }
            if (phase == "verification")
            {
                await frames.WriteAsync(new Message { PutZoneMsg = new PutZoneMsg { Zone = zone } }.ToByteArray(), token);
                await ApplyInitiativeMutationAsync(frames, zone, token);
                await AssertInitiativeRefreshAsync(frames, token);
            }

            var payload = new Message { PutZoneMsg = new PutZoneMsg() }.ToByteArray();
            var decoded = Message.Parser.ParseFrom(payload);
            Assert.AreEqual(Message.MessageTypeOneofCase.PutZoneMsg, decoded.MessageTypeCase);
            Assert.IsNull(decoded.PutZoneMsg.Zone);
            await frames.WriteAsync(payload, token);
            // No mutation or further refresh request may follow the malformed reply.
            await Assert.ThrowsAsync<EndOfStreamException>(() => CampaignSnapshotReader.ReadMessageAsync(frames, token));
        }, async port =>
        {
            var error = await Assert.ThrowsAsync<Exception>(() =>
                RunInitiativeMutationAsync(port, operation, _ =>
                {
                    confirmationCalled = true;
                    return Task.FromResult(true);
                }, TimeSpan.FromSeconds(2)));
            Assert.AreEqual(phase != "initial", confirmationCalled);
            Assert.IsInstanceOfType<InvalidDataException>(error.InnerException);
            StringAssert.Contains(error.InnerException!.Message, "without a zone");
            var diagnostic = OperationFailureDiagnostics.Describe(error, authenticated: true, initiativeOperation: true);
            if (phase == "verification")
            {
                Assert.IsInstanceOfType<MapToolSession.MapToolConnectionLostException>(error);
                StringAssert.Contains(diagnostic, OperationFailureDiagnostics.InitiativeUnverified);
                Assert.IsFalse(diagnostic.Contains("No mutation was sent"));
            }
            else
            {
                Assert.IsInstanceOfType<InitiativeRefreshException>(error);
                StringAssert.Contains(diagnostic, "Authoritative initiative refresh failed");
                StringAssert.Contains(diagnostic, "No mutation was sent");
            }
        });
    }

    private static async Task AssertInitiativeRefreshAsync(MapToolFrameStream frames, CancellationToken token)
    {
        var message = await CampaignSnapshotReader.ReadMessageAsync(frames, token);
        Assert.AreEqual(Message.MessageTypeOneofCase.GetZoneMsg, message.MessageTypeCase);
        Assert.AreEqual("map-a", message.GetZoneMsg.ZoneGuid);
    }

    private static async Task ApplyInitiativeMutationAsync(MapToolFrameStream frames, ZoneDto zone, CancellationToken token)
    {
        var message = await CampaignSnapshotReader.ReadMessageAsync(frames, token);
        if (message.MessageTypeCase == Message.MessageTypeOneofCase.UpdateInitiativeMsg)
        {
            Assert.AreEqual(zone.Id, message.UpdateInitiativeMsg.List.ZoneId);
            zone.Initiative = message.UpdateInitiativeMsg.List;
        }
        else
        {
            Assert.AreEqual(Message.MessageTypeOneofCase.UpdateTokenInitiativeMsg, message.MessageTypeCase);
            var update = message.UpdateTokenInitiativeMsg;
            Assert.AreEqual(zone.Id, update.ZoneGuid);
            var entry = zone.Initiative.Tokens[update.Index];
            Assert.AreEqual(entry.TokenId, update.TokenGuid);
            entry.Holding = update.IsHolding;
            entry.State = update.State;
        }
    }

    private static async Task<(bool Confirmed, bool CommandSent, bool ConcurrentChange, bool Cancelled)> RunInitiativeMutationAsync(
        int port, string operation, Func<CancellationToken, Task<bool>> confirm, TimeSpan timeout,
        CancellationToken cancellationToken = default, Action<string>? diagnostic = null)
    {
        var session = new MapToolSession(diagnostic);
        const string host = "127.0.0.1";
        const string username = "MCP-GM";
        var password = AuthenticationTests.Fixtures.Vectors[0].Password;
        const string map = "map-a";
        const string target = "token-b";
        switch (operation)
        {
            case "advance":
                var advance = await session.AdvanceInitiativeAsync(host, port, username, password, map,
                    (_, ct) => confirm(ct), cancellationToken, verificationTimeout: timeout);
                return (advance.Confirmed, advance.CommandSent, advance.ConcurrentChange, advance.Cancelled);
            case "add":
                var add = await session.AddTokenToInitiativeAsync(host, port, username, password, map, target, "15",
                    (_, ct) => confirm(ct), cancellationToken, verificationTimeout: timeout);
                return (add.Confirmed, add.CommandSent, add.ConcurrentChange, add.Cancelled);
            case "remove":
                var remove = await session.RemoveTokenFromInitiativeAsync(host, port, username, password, map, target,
                    (_, ct) => confirm(ct), cancellationToken, verificationTimeout: timeout);
                return (remove.Confirmed, remove.CommandSent, remove.ConcurrentChange, remove.Cancelled);
            case "value":
                var value = await session.SetInitiativeValueAsync(host, port, username, password, map, target, "15",
                    (_, ct) => confirm(ct), cancellationToken, verificationTimeout: timeout);
                return (value.Confirmed, value.CommandSent, value.ConcurrentChange, value.Cancelled);
            case "sort":
                var sort = await session.SortInitiativeAsync(host, port, username, password, map, InitiativeSortDirection.Descending,
                    (_, ct) => confirm(ct), cancellationToken, verificationTimeout: timeout);
                return (sort.Confirmed, sort.CommandSent, sort.ConcurrentChange, sort.Cancelled);
            case "move":
                var move = await session.MoveInitiativeEntryAsync(host, port, username, password, map, 0, InitiativeMoveDirection.Down,
                    (_, ct) => confirm(ct), cancellationToken, verificationTimeout: timeout);
                return (move.Confirmed, move.CommandSent, move.ConcurrentChange, move.Cancelled);
            case "holding":
                var holding = await session.SetInitiativeHoldingAsync(host, port, username, password, map, 0, true,
                    (_, ct) => confirm(ct), cancellationToken, verificationTimeout: timeout);
                return (holding.Confirmed, holding.CommandSent, holding.ConcurrentChange, holding.Cancelled);
            default:
                throw new ArgumentOutOfRangeException(nameof(operation));
        }
    }

    private static async Task<byte[]> FrameAsync(Message message)
    {
        using var stream = new MemoryStream();
        await new MapToolFrameStream(stream).WriteAsync(message.ToByteArray());
        return stream.ToArray();
    }

    private static async Task<HandshakeMsg> ReadHandshakeAsync(MapToolFrameStream frames, CancellationToken token)
        => HandshakeMsg.Parser.ParseFrom(await frames.ReadAsync(token));

    private static Task SendAuthMethodAsync(MapToolFrameStream frames, CancellationToken token)
        => frames.WriteAsync(new HandshakeMsg { UseAuthTypeMsg = AuthenticationTests.Fixtures.Vectors[0].Request() }.ToByteArray(), token);

    private static async Task WithServerAsync(Func<MapToolFrameStream, NetworkStream, CancellationToken, Task> server,
        Func<int, Task> client, TimeSpan? timeout = null)
    {
        using var deadline = new CancellationTokenSource(timeout ?? TimeSpan.FromSeconds(10));
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        async Task RunServer()
        {
            using var peer = await listener.AcceptTcpClientAsync(deadline.Token);
            using var stream = peer.GetStream();
            await server(new MapToolFrameStream(stream), stream, deadline.Token);
        }
        using var serverDone = new CancellationTokenSource();
        var serverTask = RunServer();
        var clientTask = client(port);
        try { await Task.WhenAll(serverTask, clientTask); }
        catch
        {
            serverDone.Cancel();
            deadline.Cancel();
            try { await serverTask; } catch { }
            throw;
        }
    }
}
