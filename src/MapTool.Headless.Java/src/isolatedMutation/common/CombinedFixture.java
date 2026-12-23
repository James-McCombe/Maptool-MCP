// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.Map;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;

/** One invented add-on. The onInit callable owns the sequence for all subsequent gameplay events. */
public final class CombinedFixture {
    public static final String NAMESPACE = DatastoreFixture.NAMESPACE;
    public static final String VERSION = OrdinaryFixture.VERSION;
    public static final String FUNCTION = "fixture.pursuit";
    private static final String EVENTS = """
            {"events":[{"name":"onInit","js":"public/init.js","mts":"init"}],
             "legacyEvents":[{"name":"onTokenMove","mts":"onTokenMove"},
                             {"name":"onInitiativeChangeRequest","mts":"onInitiativeChangeRequest"},
                             {"name":"onInitiativeChange","mts":"onInitiativeChange"}]}
            """;

    // The argument is data only. Return the actual input and the closure's counter
    // for independent checks in the writer. A new registration loses this sequence.
    private static final String REGISTER = """
            (() => {
              let calls = -1;
              const order = ["move", "request", "commit"];
              MTScript.registerMacro("%s", input => {
                const data = typeof input === "string" ? input : input[0];
                if (data === "init" && calls === -1) {
                  calls = 0;
                  return 42;
                }
                const [phase, actor, round] = data.split("|");
                if (calls < 0 || calls >= 30 || phase !== order[calls %% 3]
                    || Number(round) !== (calls < 15 ? 2 : 3)) {
                  throw new Error("unexpected pursuit callback");
                }
                if (phase === "commit") {
                  const token = MapTool.tokens.getTokenByID(actor);
                  if (round === "2") token.setProperty("FixtureCounter", "ready");
                  else token.setState("FixtureAlert", true);
                }
                return (++calls) + "|" + data;
              });
            })();
            """.formatted(FUNCTION);

    private static final String INIT = "[h:assert(js." + FUNCTION + "('init') == 42,'callback order',0)]"
            + OrdinaryFixture.WRITE;
    static final String CLOSED_FRAME =
            "[h:assert(isFrameVisible('SyntheticPursuit') == 0,'unexpected open frame',0)]";
    static final String OLD_LIST =
            "[h:prior=json.get(macro.args,'old')][h:incoming=json.get(macro.args,'new')]"
            + "[h:assert(getInitiativeToken() == json.get(prior,'token'),'old token',0)]"
            + "[h:assert(getInitiativeRound() == json.get(prior,'round'),'old round',0)]"
            + "[h:assert(getInitiative(getInitiativeToken()) == json.get(prior,'initiative'),'old initiative',0)]";

    private static final Map<String, String> HANDLERS = Map.of(
            "onTokenMove", handler("onTokenMove", "move", CLOSED_FRAME, "currentToken()"),
            "onInitiativeChangeRequest", handler("onInitiativeChangeRequest", "request", "",
                    "json.get(json.get(macro.args,'new'),'token')"),
            "onInitiativeChange", handler("onInitiativeChange", "commit", OLD_LIST, "json.get(incoming,'token')"));
    private static final byte[] ARCHIVE = OrdinaryFixture.createArchive(EVENTS, REGISTER, INIT, HANDLERS);
    private static final String KEY = new MD5Key(ARCHIVE).toString();

    private CombinedFixture() {}

    public static String assetKey() { return KEY; }
    public static byte[] archive() { return ARCHIVE.clone(); }
    public static AddOnLibraryListDto advertisement() { return OrdinaryFixture.advertisement(KEY); }
    static String handler(String event) { return HANDLERS.get(event); }

    private static String handler(String event, String phase, String checks, String actor) {
        return marker(event, "entry", false) + checks
                + "[h:receipt=js." + FUNCTION + "('" + phase + "|' + " + actor + " + '|' + getInitiativeRound())]"
                + marker(event, "exit", true);
    }

    static String marker(String event, String stage, boolean receipt) {
        String vote = event.equals("onTokenMove") ? " + tokens.moveCount + '|' + tokens.denyMove + '|'"
                : event.equals("onInitiativeChangeRequest") ? " + init.denyChange + '|'" : "";
        return "[h:broadcast('" + event + "|" + stage + "|' + getCurrentMapName() + '|' + currentToken() + '|'"
                + vote + " + macro.args" + (receipt ? " + '|' + receipt" : "") + ")]";
    }
}
