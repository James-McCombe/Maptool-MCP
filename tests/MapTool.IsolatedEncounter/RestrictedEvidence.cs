// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using Google.Protobuf;
using Maptool;

namespace MapTool.IsolatedEncounter;

/// <summary>Independent expectations for the generated restricted fixture's ordered effects.</summary>
internal sealed class RestrictedEvidence
{
    internal const string MapId = "A0000000000000000000000000000002";
    internal const string MasterMapId = "A0000000000000000000000000000010";
    internal const string CopyMapId = "A0000000000000000000000000000011";
    internal const string MasterId = "A0000000000000000000000000000012";
    internal const string CopyId = "A0000000000000000000000000000013";
    internal const int Operations = 20;
    internal static readonly string[] Actors = ["A0000000000000000000000000000003", "A0000000000000000000000000000004",
        "A0000000000000000000000000000007", "A0000000000000000000000000000008", "A0000000000000000000000000000009"];
    internal static readonly string[] Counters = ["FixtureActionsLeft", "FixtureReactionsLeft", "FixtureAttacksThisRound"];
    internal static readonly string[] CounterValues = ["3", "1", "0"];
    internal static readonly string[] States = ["FixtureAction1", "FixtureAction2", "FixtureAction3", "FixtureAction4", "FixtureAction5", "FixtureReaction"];

    private enum Startup { New, Granted, Confirmed, Failed }
    private volatile Startup startup;
    private JsonElement[]? schedule;
    private readonly TaskCompletionSource confirmed = new(TaskCreationOptions.RunContinuationsAsynchronously);

    internal bool Ready => startup == Startup.Confirmed;
    internal Task Confirmation => confirmed.Task;

    internal void BindSchedule(JsonElement hostSchedule)
    {
        if (startup != Startup.New || schedule is not null || hostSchedule.ValueKind != JsonValueKind.Array ||
            hostSchedule.GetArrayLength() != Operations)
            throw new InvalidOperationException("Unexpected independent host schedule.");
        var verified = new JsonElement[Operations];
        string? exposureId = null;
        for (int index = 0; index < verified.Length; index++)
        {
            var manifest = hostSchedule[index];
            var effects = manifest.GetProperty("effects");
            var fog = effects.EnumerateArray().Where(effect => effect.TryGetProperty("geometrySha256", out _))
                .Select(effect => effect.GetProperty("geometrySha256").GetString()!).ToArray();
            string? currentExposureId = index is 2 or 12 ? effects[2].GetProperty("exposureId").GetString() : null;
            if (currentExposureId is not null)
            {
                if (!IsNativeId(currentExposureId) || exposureId is not null && currentExposureId != exposureId)
                    throw new InvalidOperationException("Unexpected exposure identity.");
                exposureId = currentExposureId;
            }
            var expected = Expected(index + 1, fog, currentExposureId);
            if (!Matches(manifest, expected)) throw new InvalidOperationException("Unexpected host effect manifest.");
            verified[index] = expected;
        }
        schedule = verified;
    }

    // Both calls are made only from the trusted driver after independent host checks.
    // A startup grant is consumed even if initialization or confirmation later fails.
    internal void GrantInitialization()
    {
        if (startup != Startup.New || schedule is null) throw new InvalidOperationException("Startup authority unavailable.");
        startup = Startup.Granted;
    }

    internal void ConfirmInitialization()
    {
        if (startup != Startup.Granted) throw new InvalidOperationException("Startup was not granted.");
        startup = Startup.Confirmed;
        confirmed.TrySetResult();
    }

    internal void Retire()
    {
        startup = Startup.Failed;
        confirmed.TrySetCanceled();
    }

    private sealed record Effect(string Type, string? MapId = null, string? TokenId = null,
        string? Name = null, object? Value = null, string? Audience = null, string? MessageSha256 = null,
        string? GeometrySha256 = null, string? ExposureId = null);

    private static readonly JsonSerializerOptions Serialization = new()
    {
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase
    };

    internal static bool IsSha256(string? value) => value is { Length: 64 } &&
        value.All(c => c is >= '0' and <= '9' or >= 'a' and <= 'f');

    private static bool IsNativeId(string? value) => value is { Length: 32 } &&
        value.All(c => c is >= '0' and <= '9' or >= 'A' and <= 'F');

    internal static bool IsStateEnabled(string state) => state is "FixtureAction3" or "FixtureReaction";

    internal static string MessageDigest(string incoming) => Convert.ToHexStringLower(
        SHA256.HashData(Encoding.UTF8.GetBytes("fixture-turn:" + incoming)));

    // Independently reconstruct the fixed, typed linked fixture's baseline and settled
    // datastore. The host also verifies each distinct native frame and desktop import.
    internal static string StartupDigest(int writes)
    {
        if (writes is < 0 or > 2) throw new ArgumentOutOfRangeException(nameof(writes));
        var data = new GameDataDto { Type = "addon:", Namespace = "fixture.datastore" };
        data.Values.Add(new GameDataValueDto { Name = "internal:needsInit", BooleanValue = false });
        data.Values.Add(new GameDataValueDto { Name = "preserve", StringValue = "unchanged" });
        data.Values.Add(new GameDataValueDto { Name = "secondary", StringValue = writes == 2 ? "ready" : "prior" });
        data.Values.Add(new GameDataValueDto { Name = "value", JsonValue = writes > 0 ? "{\"alpha\":3,\"beta\":2}" : "{\"alpha\":1,\"beta\":2}" });
        var store = new DataStoreDto { DataStoreType = "default" };
        store.Data.Add(data);
        return Convert.ToHexStringLower(SHA256.HashData(store.ToByteArray()));
    }

    internal static JsonElement Expected(int operation, IReadOnlyList<string>? fogDigests = null, string? exposureId = null)
    {
        if (operation is < 1 or > Operations) throw new ArgumentOutOfRangeException(nameof(operation));
        int turn = (operation - 1) / 2;
        bool move = operation % 2 == 1;
        string actor = Actors[move ? turn % Actors.Length : (turn + 1) % Actors.Length];
        var effects = new List<Effect>();
        if (move)
        {
            effects.Add(new("putToken", MapId, actor));
            if (actor == Actors[1])
            {
                if (fogDigests is not { Count: 3 } || !fogDigests.All(IsSha256) || !IsNativeId(exposureId))
                    throw new InvalidOperationException("Independent fog frame receipts are required.");
                string[] types = ["exposeLastPath", "replaceExposureMetadata", "exposeFinal"];
                for (int index = 0; index < types.Length; index++)
                    effects.Add(new(types[index], MapId, actor, GeometrySha256: fogDigests[index], ExposureId: index == 1 ? exposureId : null));
            }
            else if (fogDigests is { Count: > 0 } || exposureId is not null)
                throw new InvalidOperationException("Unexpected fog receipts.");
        }
        else
        {
            if (fogDigests is { Count: > 0 } || exposureId is not null) throw new InvalidOperationException("Unexpected fog receipts.");
            foreach (string state in States)
            {
                if (actor == Actors[1])
                {
                    effects.Add(new("setState", MasterMapId, MasterId, state, IsStateEnabled(state)));
                    effects.Add(new("setState", CopyMapId, CopyId, state, IsStateEnabled(state)));
                }
                else effects.Add(new("setState", MapId, actor, state, IsStateEnabled(state)));
            }
            for (int index = 0; index < Counters.Length; index++)
                effects.Add(new("setProperty", MapId, actor, Counters[index], CounterValues[index]));
            string digest = MessageDigest(actor);
            effects.Add(new("chat", Audience: "NOTGM", MessageSha256: digest));
            effects.Add(new("chat", Audience: "GM", MessageSha256: digest));
            effects.Add(new("updateInitiative", MapId));
        }

        return JsonSerializer.SerializeToElement(new
        {
            phase = move ? "move" : "next",
            handler = move ? "onTokenMove" : "onInitiativeChangeRequest,onInitiativeChange",
            effects,
            expectedVeto = false
        }, Serialization);
    }

    internal static bool Matches(JsonElement proposed, JsonElement expected) =>
        HasUniqueKeys(proposed) && HasUniqueKeys(expected) && JsonElement.DeepEquals(proposed, expected);

    // A duplicate key is malformed evidence even when its repeated values agree.
    private static bool HasUniqueKeys(JsonElement value) => value.ValueKind switch
    {
        JsonValueKind.Object => value.EnumerateObject().Select(property => property.Name).Distinct(StringComparer.Ordinal).Count() ==
            value.EnumerateObject().Count() && value.EnumerateObject().All(property => HasUniqueKeys(property.Value)),
        JsonValueKind.Array => value.EnumerateArray().All(HasUniqueKeys),
        _ => true
    };

    internal JsonElement ExpectedFor(int operation) => operation is >= 1 and <= Operations && schedule is not null
        ? schedule[operation - 1] : throw new InvalidOperationException("Independent operation manifest unavailable.");

    internal bool Authorizes(JsonElement proposal, int operation) => Ready && Matches(proposal, ExpectedFor(operation));

    internal bool MatchesExposure(int operation, string beforeId, string afterId)
    {
        if (operation is not (3 or 13)) return false;
        var expectedId = ExpectedFor(operation).GetProperty("effects")[2].GetProperty("exposureId").GetString();
        return IsNativeId(beforeId) && beforeId == expectedId && afterId == expectedId;
    }

    internal bool MatchesHostReceipt(JsonElement receipt, int dataWrites, int completedOperations)
    {
        if (!HasUniqueKeys(receipt) || schedule is null || dataWrites is not (0 or 2) ||
            completedOperations is < 0 or > Operations || dataWrites == 0 && completedOperations != 0) return false;
        var effects = schedule.Take(completedOperations).SelectMany(plan => plan.GetProperty("effects").EnumerateArray())
            .Select(effect => effect.GetProperty("type").GetString()).ToArray();
        int next = effects.Count(type => type == "updateInitiative");
        int wires = dataWrites + effects.Length;
        bool Count(string name, int count) => receipt.GetProperty(name).GetInt32() == count;
        return receipt.GetProperty("dataSha256").GetString() == StartupDigest(dataWrites) &&
            receipt.GetProperty("dataChanged").GetBoolean() == (dataWrites > 0) &&
            Count("dataWrites", dataWrites) && Count("importedWrites", dataWrites) &&
            Count("wireWrites", wires) && Count("desktopWrites", wires) && Count("verifiedWrites", wires) &&
            Count("moveCount", effects.Count(type => type == "putToken")) && Count("nextCount", next) &&
            Count("deltaCount", effects.Count(type => type is "setState" or "setProperty")) &&
            Count("fogCount", effects.Count(type => type is "exposeLastPath" or "replaceExposureMetadata" or "exposeFinal")) &&
            Count("chatCount", 2 * next) && Count("gmChatCount", next);
    }
}
