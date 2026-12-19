// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net;
using System.Net.Sockets;
using System.Text;
using Google.Protobuf;
using Maptool;
using MapTool.Protocol.Snapshots;
using MapTool.Protocol.Transport;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class CampaignSnapshotTests
{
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
        Func<int, Task> client)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(10));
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
