// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net;
using System.Net.Sockets;
using Google.Protobuf;
using Maptool;
using MapTool.Protocol.Authentication;
using MapTool.Protocol.Transport;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class HandshakeTests
{
    // These are synthetic loopback peers on ephemeral ports, never the owner's server.
    [TestMethod]
    public async Task GmAuthenticationSucceedsLogsOnlyStagesAndDisconnects()
    {
        var logs = new List<string>();
        await WithServerAsync(async (frames, stream, token) =>
        {
            var init = await ReadAsync(frames, token);
            Assert.AreEqual("1.18.9", init.ClientInitMsg.Version);
            Assert.AreEqual("MCP-GM", init.ClientInitMsg.PlayerName);
            Assert.IsTrue(System.Text.RegularExpressions.Regex.IsMatch(init.ClientInitMsg.PublicKeyMd5, "^[0-9a-f]{32}$"));
            await SendChallengeAsync(frames, token);
            var response = await ReadAsync(frames, token);
            Assert.AreEqual(HandshakeMsg.MessageTypeOneofCase.ClientAuthMessage, response.MessageTypeCase);
            Assert.AreEqual(16, response.ClientAuthMessage.Iv.Length);
            await frames.WriteAsync(new HandshakeMsg
            {
                ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm }
            }.ToByteArray(), token);
            await frames.WriteAsync(new Message { HeartbeatMsg = new HeartbeatMsg { Data = "heartbeat" } }.ToByteArray(), token);
            await frames.WriteAsync(new Message { PlayerConnectedMsg = new PlayerConnectedMsg { Player = new PlayerDto { Name = "another-gm" } } }.ToByteArray(), token);
            var snapshot = new CampaignDto { Id = "campaign-id", Name = "Fixture Campaign" };
            snapshot.Zones.Add(new ZoneDto { Id = "map-id", Name = "Fixture Map" });
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg { Campaign = snapshot } }.ToByteArray(), token);
            var buffer = new byte[1];
            Assert.AreEqual(0, await stream.ReadAsync(buffer, token), "Client must close after GM confirmation.");
        }, async (port, token) =>
        {
            var campaign = await new MapToolSession(logs.Add).AuthenticateGmAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, token);
            Assert.AreEqual("campaign-id", campaign!.Id);
        });
        Assert.AreEqual("TCP connection closed.", logs[^1]);
        Assert.IsTrue(logs.Contains("Server confirmed authentication and assigned the GM role."));
        Assert.IsFalse(string.Join('\n', logs).Contains(AuthenticationTests.Fixtures.Vectors[0].Password));
        Assert.IsFalse(string.Join('\n', logs).Contains(AuthenticationTests.Fixtures.Vectors[0].GmChallengeHex));
    }

    [TestMethod]
    public async Task LargeGameDataAuthenticationResponseSucceedsWithDefaultLimits()
    {
        var authenticated = false;
        var gameData = new GameDataDto { Type = "synthetic", Namespace = "fixture" };
        gameData.Values.Add(new GameDataValueDto { Name = "large", StringValue = new string('x', 17 * 1024 * 1024) });
        var store = new DataStoreDto();
        store.Data.Add(gameData);
        var response = new HandshakeMsg
        {
            ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm, GameDataDto = store }
        };
        Assert.IsTrue(response.CalculateSize() > 16 * 1024 * 1024);
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadAsync(frames, token);
            await SendChallengeAsync(frames, token);
            await ReadAsync(frames, token);
            await frames.WriteAsync(response.ToByteArray(), token);
            await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg
            {
                Campaign = new CampaignDto { Id = "synthetic-campaign" }
            }}.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async (port, token) =>
        {
            var session = new MapToolSession();
            session.Authenticated += () => authenticated = true;
            var campaign = await session.AuthenticateGmAsync("127.0.0.1", port, "MCP-GM",
                AuthenticationTests.Fixtures.Vectors[0].Password, token);
            Assert.AreEqual("synthetic-campaign", campaign!.Id);
        });
        Assert.IsTrue(authenticated);
    }

    [TestMethod]
    [DataRow(false)]
    [DataRow(true)]
    public async Task ConfiguredLimitAppliesDuringAuthenticationAndSnapshot(bool snapshot)
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadAsync(frames, token);
            await SendChallengeAsync(frames, token);
            await ReadAsync(frames, token);
            var success = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm };
            if (!snapshot) success.GameDataDto = new DataStoreDto { DataStoreType = new string('x', 4096) };
            await frames.WriteAsync(new HandshakeMsg { ConnectionSuccessfulMsg = success }.ToByteArray(), token);
            if (snapshot)
                await frames.WriteAsync(new Message { SetCampaignMsg = new SetCampaignMsg
                {
                    Campaign = new CampaignDto { Name = new string('x', 4096) }
                }}.ToByteArray(), token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async (port, token) =>
        {
            var authenticated = false;
            var session = new MapToolSession(null, new MapToolMessageLimits(1024, 2048));
            session.Authenticated += () => authenticated = true;
            var error = await Assert.ThrowsAsync<MessageSizeLimitException>(() => session.AuthenticateGmAsync(
                "127.0.0.1", port, "MCP-GM", AuthenticationTests.Fixtures.Vectors[0].Password, token));
            Assert.AreEqual(2048, error.LimitBytes);
            Assert.AreEqual(snapshot, authenticated);
        });
    }

    [TestMethod]
    public async Task PlayerRoleIsNotReportedAsGmSuccess()
    {
        await AssertPostChallengeFailureAsync(new HandshakeMsg
        {
            ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Player }
        }, "without the GM role");
    }

    [TestMethod]
    public async Task ServerErrorsAtEitherStageAreReported()
    {
        foreach (var code in new[]
        {
            HandshakeResponseCodeMsg.InvalidPassword, HandshakeResponseCodeMsg.WrongVersion,
            HandshakeResponseCodeMsg.PlayerAlreadyConnected, HandshakeResponseCodeMsg.InvalidPublicKey,
            HandshakeResponseCodeMsg.ServerDenied, HandshakeResponseCodeMsg.InvalidHandshake
        })
        {
            var error = new HandshakeMsg { HandshakeResponseCodeMsg = code };
            await AssertInitialFailureAsync(error);
            await AssertPostChallengeFailureAsync(error, null);
        }
    }

    [TestMethod]
    public async Task UnexpectedMessagesAndEnrollmentAreRejected()
    {
        foreach (var message in new[]
        {
            new HandshakeMsg(),
            new HandshakeMsg { ConnectionSuccessfulMsg = new ConnectionSuccessfulMsg { RoleDto = RoleDto.Gm } },
            new HandshakeMsg { RequestPublicKeyMsg = new RequestPublicKeyMsg { Pin = "unlogged-pin" } },
            new HandshakeMsg { PlayerBlockedMsg = new PlayerBlockedMsg { Reason = "untrusted-server-text" } },
            new HandshakeMsg { UseAuthTypeMsg = new UseAuthTypeMsg { AuthType = AuthTypeEnum.AsymmetricKey } }
        })
            await AssertInitialFailureAsync(message);
        await AssertPostChallengeFailureAsync(new HandshakeMsg { UseAuthTypeMsg = new UseAuthTypeMsg() }, "invalid at this stage");
    }

    [TestMethod]
    public async Task MalformedProtobufIsRejected()
    {
        await WithServerAsync(async (frames, _, token) =>
        {
            await ReadAsync(frames, token);
            await frames.WriteAsync(new byte[] { 0x0a, 0xff }, token);
        }, async (port, token) =>
        {
            await Assert.ThrowsAsync<MapToolAuthenticationException>(() =>
                new MapToolSession().AuthenticateGmAsync("127.0.0.1", port, "MCP-GM", "unused", token));
        });
    }

    [TestMethod]
    public async Task WrongPasswordDoesNotSendAnAuthenticationResponse()
    {
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadAsync(frames, token);
            await SendChallengeAsync(frames, token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async (port, token) =>
        {
            await Assert.ThrowsAsync<MapToolAuthenticationException>(() =>
                new MapToolSession().AuthenticateGmAsync("127.0.0.1", port, "MCP-GM", "incorrect-secret", token));
        });
    }

    [TestMethod]
    public async Task ServerDisconnectAndStalledHandshakeAreHandled()
    {
        await WithServerAsync(async (frames, _, token) => { await ReadAsync(frames, token); },
            async (port, token) =>
            {
                await Assert.ThrowsAsync<EndOfStreamException>(() =>
                    new MapToolSession().AuthenticateGmAsync("127.0.0.1", port, "MCP-GM", "unused", token));
            });
        await WithServerAsync(async (frames, stream, token) =>
        {
            await ReadAsync(frames, token);
            Assert.AreEqual(0, await stream.ReadAsync(new byte[1], token));
        }, async (port, token) =>
        {
            using var cancelled = CancellationTokenSource.CreateLinkedTokenSource(token);
            cancelled.CancelAfter(TimeSpan.FromMilliseconds(500));
            await Assert.ThrowsAsync<OperationCanceledException>(() =>
                new MapToolSession().AuthenticateGmAsync("127.0.0.1", port, "MCP-GM", "unused", cancelled.Token));
        });
    }

    private static Task SendChallengeAsync(MapToolFrameStream frames, CancellationToken token)
        => frames.WriteAsync(new HandshakeMsg { UseAuthTypeMsg = AuthenticationTests.Fixtures.Vectors[0].Request() }.ToByteArray(), token);

    private static async Task<HandshakeMsg> ReadAsync(MapToolFrameStream frames, CancellationToken token)
        => HandshakeMsg.Parser.ParseFrom(await frames.ReadAsync(token));

    private static Task AssertInitialFailureAsync(HandshakeMsg message)
        => WithServerAsync(async (frames, _, token) =>
        {
            await ReadAsync(frames, token);
            await frames.WriteAsync(message.ToByteArray(), token);
        }, async (port, token) =>
        {
            var error = await Assert.ThrowsAsync<MapToolAuthenticationException>(() =>
                new MapToolSession().AuthenticateGmAsync("127.0.0.1", port, "MCP-GM", "unused", token));
            Assert.IsFalse(error.Message.Contains("untrusted-server-text"));
            Assert.IsFalse(error.Message.Contains("unlogged-pin"));
        });

    private static Task AssertPostChallengeFailureAsync(HandshakeMsg message, string? expectedText)
        => WithServerAsync(async (frames, _, token) =>
        {
            await ReadAsync(frames, token);
            await SendChallengeAsync(frames, token);
            await ReadAsync(frames, token);
            await frames.WriteAsync(message.ToByteArray(), token);
        }, async (port, token) =>
        {
            var error = await Assert.ThrowsAsync<MapToolAuthenticationException>(() =>
                new MapToolSession().AuthenticateGmAsync("127.0.0.1", port, "MCP-GM",
                    AuthenticationTests.Fixtures.Vectors[0].Password, token));
            if (expectedText is not null) StringAssert.Contains(error.Message, expectedText);
        });

    private static async Task WithServerAsync(
        Func<MapToolFrameStream, NetworkStream, CancellationToken, Task> server,
        Func<int, CancellationToken, Task> client)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        async Task RunServerAsync()
        {
            using var peer = await listener.AcceptTcpClientAsync(deadline.Token);
            using var stream = peer.GetStream();
            await server(new MapToolFrameStream(stream), stream, deadline.Token);
        }
        await Task.WhenAll(RunServerAsync(), client(port, deadline.Token));
    }
}
