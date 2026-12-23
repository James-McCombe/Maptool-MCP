// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.server.proto.*;

/** A fixed one-turn extension of the ordinary-registration fixture, with two startup writes
 * and four ordered token effects distributed across three synthetic maps. */
public final class LinkedFixture {
    public static final String MASTER_MAP_ID = "A0000000000000000000000000000010";
    public static final String COPY_MAP_ID = "A0000000000000000000000000000011";
    public static final String MASTER_ID = "A0000000000000000000000000000012";
    public static final String COPY_ID = "A0000000000000000000000000000013";
    public static final String DECOY_ID = "A0000000000000000000000000000014";
    public static final String INCOMING_ID = ChaseFixture.ACTOR_IDS.get(1);
    public static final List<String> MAP_IDS = List.of(VanillaFixture.MAP_ID, MASTER_MAP_ID, COPY_MAP_ID);
    public static final int OPERATION_COUNT = 2;
    public static final int FRAME_COUNT = 6;
    public static final int DATA_COUNT = 2;
    public static final int STARTUP_WRITE_COUNT = DATA_COUNT;
    public static final String PROPERTY = FrameworkPursuitFixture.PROPERTY;
    public static final String VALUE = FrameworkPursuitFixture.VALUE;
    public static final String STATE = FrameworkPursuitFixture.STATE;
    public static final String SECOND_PROPERTY = "secondary";
    public static final String FUNCTION = "fixture.linked";
    private static final String EVENTS = """
            {"events":[{"name":"onInit","js":"public/init.js","mts":"init"}],
             "legacyEvents":[{"name":"onTokenMove","mts":"onTokenMove"},
                             {"name":"onInitiativeChangeRequest","mts":"onInitiativeChangeRequest"},
                             {"name":"onInitiativeChange","mts":"onInitiativeChange"}]}
            """;
    private static final String REGISTER = """
            (() => {
              let calls = -1;
              const order = ["move", "request", "commit"];
              const actors = ["%s", "%s", "%s"];
              MTScript.registerMacro("%s", input => {
                const data = typeof input === "string" ? input : input[0];
                if (data === "init" && calls === -1) {
                  calls = 0;
                  return 42;
                }
                const [phase, actor, round] = data.split("|");
                if (calls < 0 || calls >= 3 || phase !== order[calls]
                    || actor !== actors[calls] || round !== "2") {
                  throw new Error("unexpected linked callback");
                }
                if (phase === "commit") {
                  const token = MapTool.tokens.getTokenByID(actor);
                  token.setProperty("%s", "%s");
                  token.setState("%s", true);
                  MapTool.tokens.getTokenByID("%s").setProperty("%s", "%s");
                  MapTool.tokens.getTokenByID("%s").setState("%s", false);
                }
                return (++calls) + "|" + data;
              });
            })();
            """.formatted(ChaseFixture.ACTOR_IDS.getFirst(), INCOMING_ID, INCOMING_ID, FUNCTION,
            PROPERTY, VALUE, STATE, MASTER_ID, PROPERTY, VALUE, COPY_ID, STATE);
    private static final String INIT = "[h:assert(js." + FUNCTION + "('init') == 42,'callback order',0)]"
            + OrdinaryFixture.WRITE + "[h:setLibProperty('" + SECOND_PROPERTY + "','" + VALUE
            + "','" + DatastoreFixture.NAMESPACE + "')]";
    private static final Map<String, String> HANDLERS = Map.of(
            "onTokenMove", handler("onTokenMove", "move", CombinedFixture.CLOSED_FRAME, "currentToken()"),
            "onInitiativeChangeRequest", handler("onInitiativeChangeRequest", "request", "",
                    "json.get(json.get(macro.args,'new'),'token')"),
            "onInitiativeChange", handler("onInitiativeChange", "commit", CombinedFixture.OLD_LIST, "json.get(incoming,'token')"));
    private static final byte[] ARCHIVE = OrdinaryFixture.createArchive(EVENTS, REGISTER, INIT, HANDLERS);
    private static final String KEY = new MD5Key(ARCHIVE).toString();

    private LinkedFixture() {}

    public static String assetKey() { return KEY; }
    public static byte[] archive() { return ARCHIVE.clone(); }
    public static AddOnLibraryListDto advertisement() { return OrdinaryFixture.advertisement(KEY); }
    static String handler(String event) { return HANDLERS.get(event); }

    private static String handler(String event, String phase, String checks, String actor) {
        return CombinedFixture.marker(event, "entry", false) + checks
                + "[h:receipt=js." + FUNCTION + "('" + phase + "|' + " + actor + " + '|' + getInitiativeRound())]"
                + CombinedFixture.marker(event, "exit", true);
    }

    public static CampaignDto initialCampaign() {
        var encounter = withIncomingType(ChaseFixture.initialZone(), "PC");
        var master = VanillaFixture.actor(MASTER_ID, "A0000000000000000000000000000015",
                "Synthetic master", 50, 50, 1).toBuilder().putProperties(PROPERTY, "prior");
        var copy = VanillaFixture.actor(COPY_ID, "A0000000000000000000000000000016",
                "Synthetic copy", 100, 50, 1).toBuilder().putState(STATE, alert());
        // This decoy begins with both relevant fields and is never named by the callback.
        var decoy = VanillaFixture.actor(DECOY_ID, "A0000000000000000000000000000017",
                "Synthetic decoy", 200, 50, 2).toBuilder().putProperties(PROPERTY, "decoy").putState(STATE, alert());
        var masterMap = additionalMap(MASTER_MAP_ID, "Synthetic master map").addTokens(master);
        var copyMap = additionalMap(COPY_MAP_ID, "Synthetic copy map").addTokens(copy).addTokens(decoy);
        return ChaseFixture.initialCampaign().toBuilder().clearZones()
                .addZones(encounter).addZones(masterMap).addZones(copyMap).build();
    }

    private static ZoneDto.Builder additionalMap(String id, String name) {
        return VanillaFixture.initialZone().toBuilder().clearTokens().setId(id).setName(name)
                .setInitiative(InitiativeListDto.newBuilder().setZoneId(id).setCurrent(-1).setRound(1));
    }

    public static Campaign createCampaign() {
        var expected = initialCampaign();
        var campaign = Campaign.fromDto(expected);
        for (var zone : campaign.getZones()) zone.getInitiativeList().setZone(zone);
        assertCampaign(expected, campaign.toDto());
        return campaign;
    }

    public static ZoneDto zone(CampaignDto campaign, String id) {
        var matches = campaign.getZonesList().stream().filter(z -> z.getId().equals(id)).toList();
        require(matches.size() == 1, "Expected one map with the fixture identity");
        return matches.getFirst();
    }

    /** Map and token order are irrelevant, while all map and campaign fields are checked. */
    public static void assertCampaign(CampaignDto expected, CampaignDto actual) {
        require(expected.getZonesCount() == MAP_IDS.size() && actual.getZonesCount() == MAP_IDS.size(),
                "Unexpected linked map count");
        require(expected.toBuilder().clearZones().build().equals(actual.toBuilder().clearZones().build()),
                "Unexpected linked campaign fields");
        for (String id : MAP_IDS) VanillaFixture.assertZone(zone(expected, id), zone(actual, id));
    }

    /** Adopt native exposure identities from hosted or fresh-import copies, and no other fields. */
    public static CampaignDto baselineFor(CampaignDto observed) {
        var expected = initialCampaign().toBuilder();
        require(observed.getZonesCount() == MAP_IDS.size(), "Unexpected linked map count");
        var exposures = new HashSet<String>();
        for (int i = 0; i < expected.getZonesCount(); i++) {
            var map = expected.getZones(i).toBuilder();
            var actual = zone(observed, map.getId());
            require(map.getTokensCount() == actual.getTokensCount(), "Unexpected linked map roster");
            for (int j = 0; j < map.getTokensCount(); j++) {
                String exposure = VanillaFixture.token(actual, map.getTokens(j).getId()).getExposedAreaGuid();
                require(VanillaFixture.canonicalGuid(exposure) && exposures.add(exposure),
                        "Expected distinct linked exposure GUIDs");
                map.setTokens(j, map.getTokens(j).toBuilder().setExposedAreaGuid(exposure));
            }
            expected.setZones(i, map);
        }
        return expected.build();
    }

    public static void assertBaseline(CampaignDto observed) { assertCampaign(baselineFor(observed), observed); }

    public static int framesAfterStep(int completed) {
        require(completed >= 0 && completed <= OPERATION_COUNT, "Linked operation out of range");
        return completed < 2 ? completed : FRAME_COUNT;
    }

    public static CampaignDto expectedCampaign(CampaignDto baseline, int frame) {
        require(frame >= 0 && frame <= FRAME_COUNT, "Linked frame out of range");
        assertBaseline(baseline);
        var canonical = baselineFor(baseline);
        int chaseSteps = frame == 0 ? 0 : frame == FRAME_COUNT ? 2 : 1;
        // The existing Chase oracle supplies the native path and initiative transition.
        // It uses NPC-only actors; restore the Linked profile's PC type before comparison.
        var chase = ChaseFixture.expectedZone(withIncomingType(canonical.getZones(0), "NPC"), chaseSteps);
        var encounter = withIncomingType(chase, "PC").toBuilder();
        var master = canonical.getZones(1).toBuilder();
        var copy = canonical.getZones(2).toBuilder();
        if (frame >= 2) encounter.setTokens(1, encounter.getTokens(1).toBuilder().putProperties(PROPERTY, VALUE));
        if (frame >= 3) encounter.setTokens(1, encounter.getTokens(1).toBuilder().putState(STATE, alert()));
        if (frame >= 4) master.setTokens(0, master.getTokens(0).toBuilder().putProperties(PROPERTY, VALUE));
        // Native setState(false) removes the entry in the model, while the wire value is false.
        if (frame >= 5) copy.setTokens(0, copy.getTokens(0).toBuilder().removeState(STATE));
        return canonical.toBuilder().setZones(0, encounter).setZones(1, master).setZones(2, copy).build();
    }

    private static ZoneDto withIncomingType(ZoneDto map, String type) {
        var incoming = VanillaFixture.token(map, INCOMING_ID);
        return map.toBuilder().setTokens(map.getTokensList().indexOf(incoming),
                incoming.toBuilder().setTokenType(type)).build();
    }

    private static TokenDto.State alert() { return TokenDto.State.newBuilder().setBoolValue(true).build(); }

    public static Message envelope(CampaignDto baseline, int frame) {
        require(frame >= 1 && frame <= FRAME_COUNT, "Linked frame out of range");
        var after = expectedCampaign(baseline, frame);
        var encounter = zone(after, VanillaFixture.MAP_ID);
        return switch (frame) {
            case 1 -> Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid(encounter.getId())
                    .setToken(VanillaFixture.token(encounter, ChaseFixture.ACTOR_IDS.getFirst()))).build();
            case 2 -> propertyDelta(encounter.getId(), INCOMING_ID);
            case 3 -> stateDelta(encounter.getId(), INCOMING_ID, true);
            case 4 -> propertyDelta(MASTER_MAP_ID, MASTER_ID);
            case 5 -> stateDelta(COPY_MAP_ID, COPY_ID, false);
            case 6 -> Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                    .setList(encounter.getInitiative())).build();
            default -> throw new IllegalStateException("Linked frame out of range");
        };
    }

    private static Message propertyDelta(String map, String token) {
        return delta(map, token, TokenUpdateDto.setProperty, PROPERTY,
                TokenPropertyValueDto.newBuilder().setStringValue(VALUE).build());
    }

    private static Message stateDelta(String map, String token, boolean value) {
        return delta(map, token, TokenUpdateDto.setState, STATE,
                TokenPropertyValueDto.newBuilder().setBoolValue(value).build());
    }

    private static Message delta(String map, String token, TokenUpdateDto update, String field,
                                 TokenPropertyValueDto value) {
        return Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                .setZoneGuid(map).setTokenGuid(token).setProperty(update)
                .addValues(TokenPropertyValueDto.newBuilder().setStringValue(field)).addValues(value)).build();
    }

    // Startup writes have different property identities and different native value types.
    public static DataStoreDto data(int writes) {
        require(writes >= 0 && writes <= DATA_COUNT, "Linked datastore count out of range");
        var store = DatastoreFixture.data(writes >= 1).toBuilder();
        return store.setData(0, store.getData(0).toBuilder().addValues(secondValue(writes == DATA_COUNT))).build();
    }

    private static GameDataValueDto secondValue(boolean changed) {
        return GameDataValueDto.newBuilder().setName(SECOND_PROPERTY).setStringValue(changed ? VALUE : "prior").build();
    }

    public static Message update(int write) {
        require(write >= 1 && write <= DATA_COUNT, "Linked datastore write out of range");
        return write == 1 ? DatastoreFixture.update() : DatastoreFixture.update(secondValue(true));
    }

    public static void assertUpdate(byte[] frame, int write) {
        require(Arrays.equals(frame, update(write).toByteArray()), "Unexpected exact linked datastore frame");
    }

    public static void assertData(DataStoreDto actual, int writes) {
        require(canonicalData(actual).equals(canonicalData(data(writes))), "Unexpected linked datastore state");
    }

    private static DataStoreDto canonicalData(DataStoreDto actual) {
        require(actual.getDataCount() == 1, "Unexpected linked datastore namespace count");
        var namespace = actual.getData(0);
        return actual.toBuilder().setData(0, namespace.toBuilder().clearValues().addAllValues(
                namespace.getValuesList().stream().sorted(Comparator.comparing(GameDataValueDto::getName)).toList())).build();
    }

    public static String digest(int writes) { return digest(data(writes)); }

    public static String digest(DataStoreDto actual) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonicalData(actual).toByteArray()));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Linked fixture digest unavailable", impossible);
        }
    }

    private static void require(boolean condition, String reason) { VanillaFixture.require(condition, reason); }
}
