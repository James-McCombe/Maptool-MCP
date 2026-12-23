// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using System.Text.Json.Nodes;
using MapTool.IsolatedEncounter;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class RestrictedEvidenceTests
{
    private static readonly string[] Fog = [new('a', 64), new('b', 64), new('c', 64)];
    private const string Exposure = "A0000000000000000000000000000031";
    private const string OtherExposure = "A0000000000000000000000000000032";

    private static JsonElement Plan(int operation) => RestrictedEvidence.Expected(operation, operation is 3 or 13 ? Fog : null,
        operation is 3 or 13 ? Exposure : null);

    private static JsonElement Schedule() => JsonSerializer.SerializeToElement(
        Enumerable.Range(1, RestrictedEvidence.Operations).Select(Plan));

    [TestMethod]
    public void TwoRoundsIncludeEverySameValueWriteAndOrderedNonMapEffects()
    {
        var all = Enumerable.Range(1, RestrictedEvidence.Operations).SelectMany(operation =>
            Plan(operation).GetProperty("effects").EnumerateArray()).ToArray();
        var counts = all.GroupBy(effect => effect.GetProperty("type").GetString()!).ToDictionary(group => group.Key, group => group.Count());
        Assert.AreEqual(148, all.Length);
        Assert.AreEqual(10, counts["putToken"]);
        Assert.AreEqual(72, counts["setState"]);
        Assert.AreEqual(30, counts["setProperty"]);
        Assert.AreEqual(2, counts["exposeLastPath"]);
        Assert.AreEqual(2, counts["replaceExposureMetadata"]);
        Assert.AreEqual(2, counts["exposeFinal"]);
        Assert.AreEqual(20, counts["chat"]);
        Assert.AreEqual(10, counts["updateInitiative"]);

        var pcTurn = Plan(2).GetProperty("effects").EnumerateArray().ToArray();
        Assert.AreEqual(18, pcTurn.Length);
        Assert.AreEqual(RestrictedEvidence.MasterMapId, pcTurn[0].GetProperty("mapId").GetString());
        Assert.AreEqual(RestrictedEvidence.CopyMapId, pcTurn[1].GetProperty("mapId").GetString());
        Assert.AreEqual(JsonValueKind.False, pcTurn[0].GetProperty("value").ValueKind);
        Assert.AreEqual(JsonValueKind.True, pcTurn[4].GetProperty("value").ValueKind);
        Assert.AreEqual("3", pcTurn[12].GetProperty("value").GetString());
        Assert.AreEqual("NOTGM", pcTurn[^3].GetProperty("audience").GetString());
        Assert.AreEqual("GM", pcTurn[^2].GetProperty("audience").GetString());
        Assert.AreEqual(pcTurn[^3].GetProperty("messageSha256").GetString(), pcTurn[^2].GetProperty("messageSha256").GetString());
        Assert.IsTrue(RestrictedEvidence.Matches(Plan(2), Plan(12)));
    }

    [TestMethod]
    public void StartupIsGrantedAndConfirmedSeparatelyBeforeGameplayAndCannotBeReused()
    {
        var evidence = new RestrictedEvidence();
        Assert.IsFalse(evidence.Authorizes(Plan(1), 1));
        Assert.ThrowsExactly<InvalidOperationException>(evidence.GrantInitialization);
        evidence.BindSchedule(Schedule());
        Assert.ThrowsExactly<InvalidOperationException>(() => evidence.BindSchedule(Schedule()));
        Assert.ThrowsExactly<InvalidOperationException>(evidence.ConfirmInitialization);
        evidence.GrantInitialization();
        Assert.ThrowsExactly<InvalidOperationException>(evidence.GrantInitialization);
        Assert.IsFalse(evidence.Authorizes(Plan(1), 1));
        evidence.ConfirmInitialization();
        Assert.IsTrue(evidence.Confirmation.IsCompletedSuccessfully);
        Assert.ThrowsExactly<InvalidOperationException>(evidence.ConfirmInitialization);
        Assert.IsTrue(evidence.Authorizes(Plan(1), 1));
        Assert.IsFalse(evidence.Authorizes(Plan(2), 1));
        evidence.Retire();
        Assert.IsFalse(evidence.Authorizes(Plan(1), 1));
        Assert.ThrowsExactly<InvalidOperationException>(evidence.GrantInitialization);
    }

    [TestMethod]
    public void FailedStartupCannotBecomeGameplayAuthority()
    {
        var evidence = new RestrictedEvidence();
        evidence.BindSchedule(Schedule());
        evidence.GrantInitialization();
        evidence.Retire();
        Assert.IsTrue(evidence.Confirmation.IsCanceled);
        Assert.ThrowsExactly<InvalidOperationException>(evidence.ConfirmInitialization);
        Assert.IsFalse(evidence.Authorizes(Plan(1), 1));
    }

    [TestMethod]
    public void HostReceiptsRequireExactStartupValuesAndEveryCompletedEffect()
    {
        static JsonElement Receipt(int data, int move = 0, int next = 0, int delta = 0, int fog = 0, int chat = 0) =>
            JsonSerializer.SerializeToElement(new
            {
                dataSha256 = RestrictedEvidence.StartupDigest(data), dataChanged = data > 0, dataWrites = data, importedWrites = data,
                wireWrites = data + move + next + delta + fog + chat,
                desktopWrites = data + move + next + delta + fog + chat,
                verifiedWrites = data + move + next + delta + fog + chat,
                moveCount = move, nextCount = next, deltaCount = delta, fogCount = fog, chatCount = chat, gmChatCount = next
            });
        var evidence = new RestrictedEvidence();
        evidence.BindSchedule(Schedule());
        Assert.IsTrue(evidence.MatchesHostReceipt(Receipt(0), 0, 0));
        Assert.IsTrue(evidence.MatchesHostReceipt(Receipt(2), 2, 0));
        Assert.IsFalse(evidence.MatchesHostReceipt(Receipt(1), 2, 0));
        Assert.AreNotEqual(RestrictedEvidence.StartupDigest(0), RestrictedEvidence.StartupDigest(1));
        Assert.AreNotEqual(RestrictedEvidence.StartupDigest(1), RestrictedEvidence.StartupDigest(2));
        var partial = JsonNode.Parse(Receipt(2).GetRawText())!.AsObject();
        partial["importedWrites"] = 1;
        Assert.IsFalse(evidence.MatchesHostReceipt(JsonSerializer.SerializeToElement(partial), 2, 0));
        partial = JsonNode.Parse(Receipt(2).GetRawText())!.AsObject();
        partial["dataSha256"] = RestrictedEvidence.StartupDigest(1);
        Assert.IsFalse(evidence.MatchesHostReceipt(JsonSerializer.SerializeToElement(partial), 2, 0));
        Assert.IsTrue(evidence.MatchesHostReceipt(Receipt(2, move: 1, next: 1, delta: 15, chat: 2), 2, 2));
        Assert.IsFalse(evidence.MatchesHostReceipt(Receipt(2, move: 1, next: 1, delta: 15, chat: 1), 2, 2));
        Assert.IsTrue(evidence.MatchesHostReceipt(Receipt(2, move: 10, next: 10, delta: 102, fog: 6, chat: 20), 2, 20));
    }

    [TestMethod]
    [DataRow("map")]
    [DataRow("token")]
    [DataRow("type")]
    [DataRow("name")]
    [DataRow("value")]
    [DataRow("wrongValueType")]
    [DataRow("audience")]
    [DataRow("message")]
    [DataRow("order")]
    [DataRow("missing")]
    [DataRow("extra")]
    [DataRow("callback")]
    [DataRow("veto")]
    public void RejectsAlteredIndependentScheduleAndChildManifest(string change)
    {
        var altered = JsonNode.Parse(Plan(2).GetRawText())!.AsObject();
        var effects = altered["effects"]!.AsArray();
        switch (change)
        {
            case "map": effects[0]!["mapId"] = RestrictedEvidence.CopyMapId; break;
            case "token": effects[0]!["tokenId"] = RestrictedEvidence.CopyId; break;
            case "type": effects[0]!["type"] = "setProperty"; break;
            case "name": effects[0]!["name"] = "Unexpected"; break;
            case "value": effects[0]!["value"] = true; break;
            case "wrongValueType": effects[0]!["value"] = "false"; break;
            case "audience": effects[^3]!["audience"] = "GM"; break;
            case "message": effects[^2]!["messageSha256"] = Fog[0]; break;
            case "order":
                var first = effects[0]!.DeepClone();
                effects[0] = effects[1]!.DeepClone();
                effects[1] = first;
                break;
            case "missing": effects.RemoveAt(0); break;
            case "extra": effects.Insert(0, effects[0]!.DeepClone()); break;
            case "callback": altered["handler"] = "onInitiativeChange"; break;
            case "veto": altered["expectedVeto"] = true; break;
            default: Assert.Fail("Unknown fault"); break;
        }
        var bad = JsonSerializer.SerializeToElement(altered);
        var host = JsonNode.Parse(Schedule().GetRawText())!.AsArray();
        host[1] = altered.DeepClone();
        var evidence = new RestrictedEvidence();
        Assert.ThrowsExactly<InvalidOperationException>(() => evidence.BindSchedule(JsonSerializer.SerializeToElement(host)));
        Assert.ThrowsExactly<InvalidOperationException>(evidence.GrantInitialization);
        evidence.BindSchedule(Schedule());
        evidence.GrantInitialization();
        evidence.ConfirmInitialization();
        Assert.IsFalse(evidence.Authorizes(bad, 2));
        Assert.IsTrue(evidence.Authorizes(Plan(2), 2));
        // The second round repeats the same values, but dropping even a repeated write is a mismatch.
        Assert.IsFalse(evidence.Authorizes(bad, 12));
    }

    [TestMethod]
    public void FogReceiptsAreRequiredAndBoundToTheIndependentHostSchedule()
    {
        Assert.ThrowsExactly<InvalidOperationException>(() => RestrictedEvidence.Expected(3));
        Assert.ThrowsExactly<InvalidOperationException>(() => RestrictedEvidence.Expected(3, Fog));
        Assert.ThrowsExactly<InvalidOperationException>(() => RestrictedEvidence.Expected(3, Fog, Exposure.ToLowerInvariant()));
        Assert.ThrowsExactly<InvalidOperationException>(() => RestrictedEvidence.Expected(1, Fog));
        var evidence = new RestrictedEvidence();
        evidence.BindSchedule(Schedule());
        evidence.GrantInitialization();
        evidence.ConfirmInitialization();
        Assert.IsTrue(evidence.Authorizes(Plan(3), 3));
        Assert.IsFalse(evidence.Authorizes(RestrictedEvidence.Expected(3, [Fog[1], Fog[0], Fog[2]], Exposure), 3));
        Assert.IsFalse(evidence.Authorizes(RestrictedEvidence.Expected(3, [new('d', 64), Fog[1], Fog[2]], Exposure), 3));
        Assert.IsFalse(evidence.Authorizes(RestrictedEvidence.Expected(3, Fog, OtherExposure), 3));
        Assert.IsTrue(evidence.MatchesExposure(3, Exposure, Exposure));
        Assert.IsTrue(evidence.MatchesExposure(13, Exposure, Exposure));
        Assert.IsFalse(evidence.MatchesExposure(3, OtherExposure, OtherExposure));
        Assert.IsFalse(evidence.MatchesExposure(3, Exposure, OtherExposure));
        var wrongHostIdentity = JsonNode.Parse(Schedule().GetRawText())!.AsArray();
        wrongHostIdentity[12]!["effects"]![2]!["exposureId"] = OtherExposure;
        Assert.ThrowsExactly<InvalidOperationException>(() => new RestrictedEvidence().BindSchedule(JsonSerializer.SerializeToElement(wrongHostIdentity)));
        var duplicate = Plan(1).GetRawText().Replace("\"expectedVeto\":false", "\"expectedVeto\":false,\"expectedVeto\":false", StringComparison.Ordinal);
        using var malformed = JsonDocument.Parse(duplicate);
        Assert.IsFalse(evidence.Authorizes(malformed.RootElement, 1));
    }
}
