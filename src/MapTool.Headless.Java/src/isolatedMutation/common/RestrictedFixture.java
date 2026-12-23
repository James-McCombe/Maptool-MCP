// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.server.proto.*;

/** Generated two-round callback fixture with exact independent native-command expectations. */
public final class RestrictedFixture {
    public static final String MASTER_MAP_ID = LinkedFixture.MASTER_MAP_ID;
    public static final String COPY_MAP_ID = LinkedFixture.COPY_MAP_ID;
    public static final String MASTER_ID = LinkedFixture.MASTER_ID;
    public static final String COPY_ID = LinkedFixture.COPY_ID;
    public static final String DECOY_ID = "A0000000000000000000000000000014";
    public static final String INCOMING_ID = ChaseFixture.ACTOR_IDS.get(1);
    public static final List<String> MAP_IDS = List.of(VanillaFixture.MAP_ID, MASTER_MAP_ID, COPY_MAP_ID);
    public static final int OPERATION_COUNT = 20;
    public static final int FRAME_COUNT = 148;
    public static final int DATA_COUNT = LinkedFixture.DATA_COUNT;
    public static final int STARTUP_WRITE_COUNT = DATA_COUNT;
    public static final String PROPERTY = FrameworkPursuitFixture.PROPERTY;
    public static final String VALUE = FrameworkPursuitFixture.VALUE;
    public static final String STATE = FrameworkPursuitFixture.STATE;
    public static final String SECOND_PROPERTY = "secondary";
    public static final String FUNCTION = "fixture.restricted";

    public static final String PC = INCOMING_ID;
    public static final List<String> STATES = List.of("FixtureAction1", "FixtureAction2", "FixtureAction3",
            "FixtureAction4", "FixtureAction5", "FixtureReaction");
    public static final List<String> COUNTERS = List.of("FixtureActionsLeft", "FixtureReactionsLeft", "FixtureAttacksThisRound");
    public static final List<String> COUNTER_VALUES = List.of("3", "1", "0");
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
              const actors = [%s];
              MTScript.registerMacro("%s", input => {
                const data = typeof input === "string" ? input : input[0];
                if (data === "init" && calls === -1) { calls = 0; return 42; }
                const [phase, actor, round] = data.split("|");
                const turn = Math.floor(calls / 3);
                const slot = (turn + (phase === "move" ? 0 : 1)) %% 5;
                if (calls < 0 || calls >= 30 || phase !== order[calls %% 3]
                    || actor !== actors[slot] || Number(round) !== 2 + Math.floor(turn / 5)) {
                  throw new Error("unexpected restricted callback");
                }
                if (phase === "commit") {
                  const target = MapTool.tokens.getTokenByID(actor);
                  const states = ["FixtureAction1", "FixtureAction2", "FixtureAction3", "FixtureAction4", "FixtureAction5", "FixtureReaction"];
                  const targets = slot === 1 ? [MapTool.tokens.getTokenByID("%s"), MapTool.tokens.getTokenByID("%s")] : [target];
                  states.forEach((state, i) => targets.forEach(t => t.setState(state, i === 2 || i === 5)));
                  target.setProperty("FixtureActionsLeft", "3");
                  target.setProperty("FixtureReactionsLeft", "1");
                  target.setProperty("FixtureAttacksThisRound", "0");
                }
                return (++calls) + "|" + data;
              });
            })();
            """.formatted(String.join(",", ChaseFixture.ACTOR_IDS.stream().map(id -> "\"" + id + "\"").toList()),
            FUNCTION, MASTER_ID, COPY_ID);
    private static final String INIT = "[h:assert(js." + FUNCTION + "('init') == 42,'callback order',0)]"
            + OrdinaryFixture.WRITE + "[h:setLibProperty('" + SECOND_PROPERTY + "','" + VALUE
            + "','" + DatastoreFixture.NAMESPACE + "')]";
    private static final Map<String, String> HANDLERS = Map.of(
            "onTokenMove", handler("onTokenMove", "move", CombinedFixture.CLOSED_FRAME, "currentToken()"),
            "onInitiativeChangeRequest", handler("onInitiativeChangeRequest", "request", "", "json.get(json.get(macro.args,'new'),'token')"),
            "onInitiativeChange", handler("onInitiativeChange", "commit", CombinedFixture.OLD_LIST, "json.get(incoming,'token')"));
    private static final byte[] ARCHIVE = OrdinaryFixture.createArchive(EVENTS, REGISTER, INIT, HANDLERS);
    private static final String KEY = new MD5Key(ARCHIVE).toString();

    private RestrictedFixture() {}
    public static String assetKey() { return KEY; }
    public static byte[] archive() { return ARCHIVE.clone(); }
    public static AddOnLibraryListDto advertisement() { return OrdinaryFixture.advertisement(KEY); }
    static String handler(String event) { return HANDLERS.get(event); }

    private static String handler(String event, String phase, String checks, String actor) {
        String chat = phase.equals("commit") ? RestrictedChat.chatScript(actor) : "";
        return CombinedFixture.marker(event, "entry", false) + checks
                + "[h:receipt=js." + FUNCTION + "('" + phase + "|' + " + actor + " + '|' + getInitiativeRound())]"
                + chat + CombinedFixture.marker(event, "exit", true);
    }
    public static CampaignDto initialCampaign() { return RestrictedFog.configure(LinkedFixture.initialCampaign()); }
    public static Campaign createCampaign() {
        var expected = initialCampaign();
        var campaign = Campaign.fromDto(expected);
        for (var zone : campaign.getZones()) zone.getInitiativeList().setZone(zone);
        assertCampaign(expected, campaign.toDto());
        return campaign;
    }
    public static CampaignDto baselineFor(CampaignDto observed) {
        var expected = initialCampaign().toBuilder();
        var identities = LinkedFixture.baselineFor(observed);
        for (int i = 0; i < expected.getZonesCount(); i++) {
            var zone = expected.getZonesBuilder(i);
            for (int j = 0; j < zone.getTokensCount(); j++) {
                zone.getTokensBuilder(j).setExposedAreaGuid(VanillaFixture.token(
                        LinkedFixture.zone(identities, zone.getId()), zone.getTokens(j).getId()).getExposedAreaGuid());
            }
        }
        return expected.build();
    }
    public static void assertCampaign(CampaignDto expected, CampaignDto actual) { LinkedFixture.assertCampaign(expected, actual); }
    public static void assertBaseline(CampaignDto observed) { assertCampaign(baselineFor(observed), observed); }
    public static int callbacksAfterStep(int completed) {
        require(completed >= 0 && completed <= OPERATION_COUNT);
        return 3 * (completed / 2) + completed % 2;
    }
    public static int framesAfterStep(int completed) {
        require(completed >= 0 && completed <= OPERATION_COUNT);
        int frames = 0;
        for (int step = 0; step < completed; step++) {
            int actor = step / 2 % 5;
            frames += step % 2 == 0 ? (actor == 1 ? 4 : 1) : ((actor + 1) % 5 == 1 ? 18 : 12);
        }
        return frames;
    }
    public static CampaignDto expectedCampaign(CampaignDto baseline, int frame) { return timeline(baseline).campaign(frame); }
    public static Message envelope(CampaignDto baseline, int frame) { return timeline(baseline).envelope(frame); }
    public record Timeline(List<CampaignDto> states, List<Message> frames) {
        public CampaignDto campaign(int frame) { return states.get(frame); }
        public Message envelope(int frame) { return frames.get(frame - 1); }
    }
    public static Timeline timeline(CampaignDto baseline) {
        assertBaseline(baseline);
        var states = new ArrayList<CampaignDto>();
        var frames = new ArrayList<Message>();
        var current = baseline.toBuilder();
        states.add(baseline);
        for (int turn = 0; turn < ChaseFixture.TURN_COUNT; turn++) {
            var moved = ChaseFixture.envelope(ChaseFixture.initialZone(), 2 * turn + 1).getPutTokenMsg().getToken();
            var actor = token(current, VanillaFixture.MAP_ID, moved.getId());
            actor.setX(moved.getX()).setY(moved.getY()).setLastX(moved.getLastX()).setLastY(moved.getLastY()).setLastPath(moved.getLastPath());
            var encoded = nativeMapOrder(actor.build());
            add(states, frames, current, Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder()
                    .setZoneGuid(VanillaFixture.MAP_ID).setToken(encoded)).build());
            if (PC.equals(moved.getId())) {
                for (var fog : RestrictedFog.envelopes(current.build(), moved.getId())) {
                    current = RestrictedFog.apply(current.build(), fog).toBuilder();
                    add(states, frames, current, fog);
                }
            }
            int incoming = (turn + 1) % ChaseFixture.ACTOR_IDS.size();
            String id = ChaseFixture.ACTOR_IDS.get(incoming);
            for (int i = 0; i < STATES.size(); i++) {
                boolean enabled = i == 2 || i == 5;
                if (incoming == 1) {
                    state(states, frames, current, MASTER_MAP_ID, MASTER_ID, STATES.get(i), enabled);
                    state(states, frames, current, COPY_MAP_ID, COPY_ID, STATES.get(i), enabled);
                } else state(states, frames, current, VanillaFixture.MAP_ID, id, STATES.get(i), enabled);
            }
            for (int i = 0; i < COUNTERS.size(); i++) {
                String name = COUNTERS.get(i), value = COUNTER_VALUES.get(i);
                var target = token(current, VanillaFixture.MAP_ID, id);
                var values = new net.rptools.CaseInsensitiveHashMap<String>();
                target.getPropertiesMap().forEach(values::put);
                values.put(name, value);
                target.clearProperties();
                values.forEach(target::putProperties);
                add(states, frames, current, delta(VanillaFixture.MAP_ID, id, TokenUpdateDto.setProperty, name,
                        TokenPropertyValueDto.newBuilder().setStringValue(value).build()));
            }
            for (var chat : RestrictedChat.envelopes(id)) add(states, frames, current, chat);
            var initiative = zone(current, VanillaFixture.MAP_ID).getInitiativeBuilder();
            initiative.setCurrent(incoming).setRound(2 + (turn + 1) / 5);
            add(states, frames, current, Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                    .setList(initiative)).build());
        }
        require(frames.size() == FRAME_COUNT && states.size() == FRAME_COUNT + 1);
        return new Timeline(List.copyOf(states), List.copyOf(frames));
    }
    // The pin imports state into a HashMap and properties into CaseInsensitiveHashMap.
    // Reproduce their iteration order for the wire without instantiating a Token,
    // whose constructor reads the global campaign even before a handshake imports it.
    private static TokenDto nativeMapOrder(TokenDto actor) {
        var states = new java.util.HashMap<String, TokenDto.State>();
        actor.getStateMap().forEach(states::put);
        var properties = new net.rptools.CaseInsensitiveHashMap<String>();
        actor.getPropertiesMap().forEach(properties::put);
        return actor.toBuilder().clearState().putAllState(states).clearProperties().putAllProperties(properties).build();
    }
    private static void add(List<CampaignDto> states, List<Message> frames, CampaignDto.Builder current, Message message) {
        states.add(current.build()); frames.add(message);
    }
    private static void state(List<CampaignDto> states, List<Message> frames, CampaignDto.Builder current,
                              String map, String id, String name, boolean enabled) {
        var token = token(current, map, id);
        if (enabled) token.putState(name, TokenDto.State.newBuilder().setBoolValue(true).build());
        else token.removeState(name);
        add(states, frames, current, delta(map, id, TokenUpdateDto.setState, name,
                TokenPropertyValueDto.newBuilder().setBoolValue(enabled).build()));
    }
    private static Message delta(String map, String token, TokenUpdateDto update, String field, TokenPropertyValueDto value) {
        return Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                .setZoneGuid(map).setTokenGuid(token).setProperty(update)
                .addValues(TokenPropertyValueDto.newBuilder().setStringValue(field)).addValues(value)).build();
    }
    private static ZoneDto.Builder zone(CampaignDto.Builder campaign, String id) {
        for (int i = 0; i < campaign.getZonesCount(); i++) if (id.equals(campaign.getZones(i).getId())) return campaign.getZonesBuilder(i);
        throw new IllegalStateException("Restricted fixture map missing");
    }
    private static TokenDto.Builder token(CampaignDto.Builder campaign, String map, String id) {
        var zone = zone(campaign, map);
        for (int i = 0; i < zone.getTokensCount(); i++) if (id.equals(zone.getTokens(i).getId())) return zone.getTokensBuilder(i);
        throw new IllegalStateException("Restricted fixture token missing");
    }
    public static List<Map<String, Object>> schedule(CampaignDto baseline) {
        return schedule(timeline(baseline));
    }
    public static List<Map<String, Object>> schedule(Timeline timeline) {
        var result = new ArrayList<Map<String, Object>>();
        for (int step = 0; step < OPERATION_COUNT; step++) result.add(evidence(timeline, step));
        return List.copyOf(result);
    }
    static Map<String, Object> evidence(Timeline timeline, int step) {
        var effects = new ArrayList<Map<String, Object>>();
        int fog = 0;
        for (int frame = framesAfterStep(step) + 1; frame <= framesAfterStep(step + 1); frame++) {
            var message = timeline.envelope(frame);
            if (message.hasPutTokenMsg()) {
                var put = message.getPutTokenMsg();
                effects.add(Map.of("type", "putToken", "mapId", put.getZoneGuid(), "tokenId", put.getToken().getId()));
            } else if (message.hasUpdateTokenPropertyMsg()) {
                var delta = message.getUpdateTokenPropertyMsg();
                var value = delta.getValues(1);
                effects.add(Map.of("type", delta.getProperty().name(), "mapId", delta.getZoneGuid(), "tokenId", delta.getTokenGuid(),
                        "name", delta.getValues(0).getStringValue(), "value", value.hasBoolValue() ? value.getBoolValue() : value.getStringValue()));
            } else if (message.hasUpdateInitiativeMsg()) {
                effects.add(Map.of("type", "updateInitiative", "mapId", message.getUpdateInitiativeMsg().getList().getZoneId()));
            } else if (RestrictedFog.isFog(message)) effects.add(RestrictedFog.evidence(message, fog++, PC));
            else if (RestrictedChat.isChat(message)) effects.add(RestrictedChat.evidence(message));
            else throw new IllegalStateException("Unknown restricted fixture effect");
        }
        boolean move = step % 2 == 0;
        return Map.of("phase", move ? "move" : "next", "handler", move ? "onTokenMove" : "onInitiativeChangeRequest,onInitiativeChange",
                "expectedVeto", false, "effects", List.copyOf(effects));
    }
    private static void require(boolean condition) { VanillaFixture.require(condition, "Restricted fixture mismatch"); }
}
