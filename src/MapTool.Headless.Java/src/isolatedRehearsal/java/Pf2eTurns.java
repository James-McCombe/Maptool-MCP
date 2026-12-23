// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.rptools.CaseInsensitiveHashMap;
import net.rptools.maptool.headless.NativeTokenDeltas.Effect;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.TextMessage;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Exact expectations for the pinned, unconditioned five-actor PF2E save. Never runs scripts. */
final class Pf2eTurns {
    private static final List<String> NAMES = List.of("Abandoned Zealot", "New Character",
            "Big Boss Goblin", "Goblin Commando", "Goblin Chef");
    private static final List<String> INITIATIVE = List.of("25.1", "22.1", "21.1", "20.1", "16.1");
    // SHA-256 of the reviewed 0.16.0 chat_display output with the saved theme and
    // each incoming actor. No script output, markup or campaign identifiers in reports.
    private static final List<String> CHAT = List.of(
            "4542174312be304d7c7ed7dd7aaeb5d7c3af67f95055d3018804a6efd4a801ca",
            "94890fb46af41a8c293b92603b8205cdd10c309561bf8bf73a932e51d4ef8a11",
            "a31dfdccb8966270cb826398eb12688870af480de81b0745b56a8e7458f18ac5",
            "f8c050de7f2187e7e86445bfc7c1ce56c95036ea1405a09f263012d0b33f2ce8",
            "f05cd5698808ad122838d468cfd0303486ec74900ec9308f8432fd9c234f8132");
    private static final List<String> STATES = List.of("ActionsLeft_1", "ActionsLeft_2", "ActionsLeft_3",
            "ActionsLeft_4", "ActionsLeft_5", "Reaction");

    private Pf2eTurns() {}

    static boolean matchesChat(int incoming, int ordinal, String sender, TextMessage message) {
        return incoming >= 0 && incoming < CHAT.size() && matchesRecipient(ordinal, sender, message)
                && message.getMessage() != null && message.getMessage().length() < 512
                && CHAT.get(incoming).equals(digest(message.getMessage()));
    }

    static boolean matchesRecipient(int ordinal, String sender, TextMessage message) {
        return (ordinal == 0 || ordinal == 1)
                && message.getChannel() == (ordinal == 0 ? TextMessage.Channel.NOTGM : TextMessage.Channel.GM)
                && sender.equals(message.getSource()) && message.getTarget() == null
                && message.getTransformHistory() == null;
    }

    static String digest(String text) {
        return NativeConnectedFixtureClient.sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    static void roster(Zone zone, int turn) {
        var list = zone.getInitiativeList();
        require(zone.getName().equals("Drann Quays") && list.getSize() == NAMES.size()
                && turn >= 0 && turn <= 10 && list.getRound() == 2 + turn / 5 && list.getCurrent() == turn % 5);
        require(zone.getAllTokens().stream().filter(t -> "PZ2E_Character".equals(t.getPropertyType())).count() == 5);
        for (int i = 0; i < NAMES.size(); i++) {
            var actor = list.getToken(i);
            require(actor != null && actor.getName().equals(NAMES.get(i)) && actor.isVisible()
                    && actor.getType() == (i == 1 ? Token.Type.PC : Token.Type.NPC)
                    && "PZ2E_Character".equals(actor.getPropertyType())
                    && "{}".equals(actor.getProperty("conditionDetails"))
                    && "{}".equals(actor.getProperty("activeEffects"))
                    && !list.getTokenInitiative(i).isHolding()
                    && INITIATIVE.get(i).equals(list.getTokenInitiative(i).getState()));
        }
    }

    static InitiativeListDto advance(InitiativeListDto before) {
        require(before.getTokensCount() == 5 && before.getCurrent() >= 0 && before.getCurrent() < 5
                && (before.getRound() == 2 || before.getRound() == 3));
        int next = (before.getCurrent() + 1) % 5;
        return before.toBuilder().setCurrent(next).setRound(before.getRound() + (next == 0 ? 1 : 0)).build();
    }

    private record Target(Zone zone, Token token) {}

    private static Target resolve(Campaign campaign, String id) {
        var guid = GUID.valueOf(id);
        var maps = campaign.getZones().stream().filter(zone -> zone.getToken(guid) != null).toList();
        require(id.equals(guid.toString()) && maps.size() == 1);
        var zone = maps.getFirst();
        var token = zone.getToken(guid);
        require(token.getType() == Token.Type.PC && "PZ2E_Character".equals(token.getPropertyType()));
        return new Target(zone, token);
    }

    // In this particular save the Drann PC's library lists a *different* PC copy.
    // Follow the reviewed myID -> pcTokens links in order. Never repair or expand them.
    private static List<Target> linked(Campaign campaign, Zone zone, Token actor) {
        var library = resolve(campaign, (String) actor.getProperty("myID"));
        var owner = library.token;
        require(library.zone != zone && owner.getName().equals("Lib:" + NAMES.get(1))
                && owner.getId().toString().equals(owner.getProperty("myID")));
        var ids = JsonParser.parseString((String) owner.getProperty("pcTokens")).getAsJsonArray();
        require(ids.size() == 1 && ids.get(0).getAsJsonPrimitive().isString());
        var copy = resolve(campaign, ids.get(0).getAsString());
        require(copy.zone != zone && copy.zone != library.zone && copy.token.getName().equals(NAMES.get(1))
                && owner.getId().toString().equals(copy.token.getProperty("myID")));
        return List.of(library, copy);
    }

    static List<Effect> effects(Campaign campaign, Zone zone, int incoming) {
        var actor = zone.getInitiativeList().getToken(incoming);
        var targets = incoming == 1 ? linked(campaign, zone, actor) : List.of(new Target(zone, actor));
        var effects = new ArrayList<Effect>();
        for (var name : STATES) {
            boolean enabled = name.equals("ActionsLeft_3") || name.equals("Reaction");
            for (var target : targets) {
                effects.add(new Effect(target.zone, target.token, Token.Update.setState,
                        name, target.token.getState(name), enabled));
            }
        }
        for (var name : List.of("actionsLeft", "reactionsLeft", "attacksThisRound")) {
            String expected = switch (name) {
                case "actionsLeft" -> "3";
                case "reactionsLeft" -> "1";
                default -> "0";
            };
            effects.add(new Effect(zone, actor, Token.Update.setProperty, name, actor.getProperty(name), expected));
        }
        return List.copyOf(effects);
    }

    static boolean matches(Effect effect, GUID map, GUID token, Token.Update update, List<TokenPropertyValueDto> values) {
        var key = TokenPropertyValueDto.newBuilder().setStringValue(effect.name()).build();
        var value = TokenPropertyValueDto.newBuilder();
        if (effect.expected() instanceof Boolean flag) value.setBoolValue(flag);
        else value.setStringValue((String) effect.expected());
        return effect.zone().getId().equals(map) && effect.token().getId().equals(token)
                && effect.update() == update && List.of(key, value.build()).equals(values);
    }

    static ZoneDto.Builder zone(CampaignDto.Builder campaign, String id) {
        for (int i = 0; i < campaign.getZonesCount(); i++) {
            if (id.equals(campaign.getZones(i).getId())) return campaign.getZonesBuilder(i);
        }
        throw new IllegalStateException("Expected fixture zone missing");
    }

    static TokenDto.Builder token(ZoneDto.Builder zone, String id) {
        for (int i = 0; i < zone.getTokensCount(); i++) {
            if (id.equals(zone.getTokens(i).getId())) return zone.getTokensBuilder(i);
        }
        throw new IllegalStateException("Expected fixture token missing");
    }

    static void project(CampaignDto.Builder campaign, Effect effect) {
        var zone = zone(campaign, effect.zone().getId().toString());
        var token = token(zone, effect.token().getId().toString());
        if (effect.update() == Token.Update.setProperty) {
            var values = new CaseInsensitiveHashMap<String>();
            token.getPropertiesMap().forEach(values::put);
            values.put(effect.name(), (String) effect.expected());
            token.clearProperties();
            values.forEach(token::putProperties);
        } else if (Boolean.TRUE.equals(effect.expected())) {
            token.putState(effect.name(), TokenDto.State.newBuilder().setBoolValue(true).build());
        } else token.removeState(effect.name());
    }

    static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Offline pursuit prerequisite failed");
    }
}
