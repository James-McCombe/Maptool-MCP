// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.protobuf.StringValue;
import java.awt.EventQueue;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.functions.CurrentInitiativeFunction;
import net.rptools.maptool.client.functions.InitiativeRoundFunction;
import net.rptools.maptool.client.functions.TokenInitFunction;
import net.rptools.maptool.language.I18N;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.TokenInitiativeDto;
import net.rptools.maptool.server.proto.ZoneDto;
import net.rptools.parser.ParserException;

import static net.rptools.maptool.headless.NativeGameplayFixture.require;
import static net.rptools.maptool.headless.NativeGameplayFixture.Script.*;

/** Calls native InitiativeList.nextInitiative with real fixed Lib: event handlers. */
public final class NativeGameplayInitiativeTests {
    static final Set<String> SCENARIOS = Set.of("empty", "no-handler", "allow", "veto", "multiple-allow",
            "multiple-veto", "request-error", "request-assert", "request-abort", "veto-abort", "commit-error",
            "commit-abort", "wrap-decoy", "wrap-correct", "initial", "authority-allow", "authority-deny",
            "authority-veto", "authority-failure", "authority-wrong-map", "read-next", "wrap-read", "initial-read");

    public static void main(String[] args) {
        int exit = 1;
        try {
            require(args.length == 1 && SCENARIOS.contains(args[0]), "one fixed scenario required");
            try (var fixture = NativeGameplayFixture.start()) {
                EventQueue.invokeAndWait(() -> run(fixture, args[0]));
            }
            System.out.println("PASS synthetic initiative " + args[0]);
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void run(NativeGameplayFixture fixture, String invocation) {
        boolean authorityCase = invocation.startsWith("authority-") || invocation.equals("wrap-correct");
        String scenario = switch (invocation) {
            case "authority-allow", "authority-deny", "authority-wrong-map" -> "allow";
            case "authority-veto" -> "veto";
            case "authority-failure" -> "request-error";
            default -> invocation;
        };
        var zone = fixture.zone();
        var decoy = fixture.decoy();
        var before = seed(zone, scenario);
        var decoyBefore = seed(decoy, "no-handler");
        if (scenario.equals("wrap-decoy")) NativeContext.switchMap(decoy);
        String expectedContext = scenario.equals("wrap-decoy") ? NativeGameplayFixture.DECOY : NativeGameplayFixture.MAP;

        var expectedRequests = new ArrayList<String>();
        var expectedCommits = new ArrayList<String>();
        switch (scenario) {
            case "empty", "no-handler" -> { }
            case "allow", "wrap-decoy", "wrap-correct", "initial", "read-next", "wrap-read", "initial-read" -> {
                add(fixture, expectedRequests, 1, REQUEST_ALLOW);
                add(fixture, expectedCommits, 1, COMMIT);
            }
            case "veto" -> {
                add(fixture, expectedRequests, 1, REQUEST_VETO);
                fixture.addHandler(1, COMMIT);
            }
            case "multiple-allow" -> {
                add(fixture, expectedRequests, 1, REQUEST_ALLOW);
                add(fixture, expectedRequests, 2, REQUEST_ALLOW);
                add(fixture, expectedCommits, 1, COMMIT);
                add(fixture, expectedCommits, 2, COMMIT);
            }
            case "multiple-veto" -> {
                // Two vetoes guarantee that at least one later handler entered after an
                // earlier veto. Native HashSet iteration order is deliberately unspecified.
                add(fixture, expectedRequests, 1, REQUEST_VETO);
                add(fixture, expectedRequests, 2, REQUEST_VETO);
                add(fixture, expectedRequests, 3, REQUEST_ALLOW);
                fixture.addHandler(1, COMMIT);
            }
            case "request-error", "request-assert", "request-abort", "veto-abort" -> {
                var script = switch (scenario) {
                    case "request-error" -> REQUEST_ERROR;
                    case "request-assert" -> REQUEST_ASSERT;
                    case "request-abort" -> REQUEST_ABORT;
                    default -> REQUEST_VETO_ABORT;
                };
                add(fixture, expectedRequests, 1, script);
                if (scenario.equals("veto-abort")) fixture.addHandler(1, COMMIT);
                else add(fixture, expectedCommits, 1, COMMIT);
            }
            case "commit-error", "commit-abort" -> {
                add(fixture, expectedRequests, 1, REQUEST_ALLOW);
                add(fixture, expectedCommits, 1, scenario.equals("commit-error") ? COMMIT_ERROR : COMMIT_ABORT);
            }
            default -> throw new AssertionError("Unknown scenario");
        }

        boolean reads = scenario.endsWith("-read") || scenario.equals("read-next");
        if (reads) {
            verifyNativeReads(zone, before);
            NativeContext.switchMap(decoy);
            verifyNativeReads(decoy, decoyBefore);
            NativeContext.switchMap(zone);
            var library = decoy.getAllTokens().stream()
                    .filter(token -> token.getName().equals("Lib:" + NativeGameplayFixture.namespace(1)))
                    .findFirst().orElseThrow();
            if (scenario.equals("read-next")) verifyReadContext(zone, decoy, before, library);
            // The real native request and commit handlers must observe the old list,
            // including an explicitly referenced token on the decoy map.
            for (String event : List.of("onInitiativeChangeRequest", "onInitiativeChange")) {
                var button = library.getMacro(event, false);
                String first = before.getTokens(0).getTokenId();
                String other = decoyBefore.getTokens(1).getTokenId();
                String current = before.getCurrent() < 0 ? "" : before.getTokens(before.getCurrent()).getTokenId();
                String assertions = "[h:assert(getCurrentInitiative() == " + before.getCurrent() + ",'old index',0)]"
                        + "[h:assert(getInitiativeRound() == " + before.getRound() + ",'old round',0)]"
                        + "[h:assert(getInitiativeToken() == '" + current + "','old token',0)]"
                        + "[h:assert(getInitiative('" + first + "') == '13.11, null','duplicate initiatives',0)]"
                        + "[h:assert(getInitiative('" + other + "','" + decoy.getName()
                        + "') == '7 + Dex','other map initiative',0)]";
                button.setCommand(assertions + button.getCommand());
                library.saveMacro(button);
            }
            verifyReadOnlyInitiative(zone, before);
        }

        try {
            var discoveredRequests = new LibraryManager().getLegacyEventTargets("onInitiativeChangeRequest").get();
            var discoveredCommits = new LibraryManager().getLegacyEventTargets("onInitiativeChange").get();
            require(discoveredRequests.size() == expectedRequests.size(), "native request discovery count");
            int expectedDiscoveredCommits = expectedCommits.size() + (scenario.equals("veto")
                    || scenario.equals("multiple-veto") || scenario.equals("veto-abort") ? 1 : 0);
            require(discoveredCommits.size() == expectedDiscoveredCommits, "native commit discovery count");
        } catch (Exception failure) {
            throw new AssertionError("Native event discovery failed", failure);
        }

        boolean empty = scenario.equals("empty");
        boolean vetoed = Set.of("veto", "multiple-veto", "veto-abort").contains(scenario);
        int nextIndex = before.getCurrent() < 0 || before.getCurrent() + 1 >= before.getTokensCount()
                ? 0 : before.getCurrent() + 1;
        int nextRound = before.getRound() < 0 ? 1 : before.getCurrent() + 1 >= before.getTokensCount()
                ? before.getRound() + 1 : before.getRound();
        var expected = empty || vetoed ? before : before.toBuilder().setCurrent(nextIndex).setRound(nextRound).build();
        var projectionBefore = verifyEncounter(fixture, zone, before);
        var decoyProjectionBefore = verifyEncounter(fixture, decoy, decoyBefore);
        var result = authorityCase
                ? executeApproved(fixture, invocation, before, expected, expectedRequests, expectedCommits, nextIndex, nextRound)
                : fixture.capture(zone.getInitiativeList()::nextInitiative);
        var projectionAfter = verifyEncounter(fixture, zone, result == null ? before : expected);
        var decoyProjectionAfter = verifyEncounter(fixture, decoy, decoyBefore);
        require(projectionBefore.get("campaignId").equals(projectionAfter.get("campaignId"))
                && decoyProjectionBefore.get("campaignId").equals(decoyProjectionAfter.get("campaignId"))
                && projectionAfter.get("campaignId").equals(decoyProjectionAfter.get("campaignId")),
                "native observer campaign identity preserved");
        if (result == null) return; // Explicit owner denial or stale map: independent assertions inside executeApproved.
        require(zone.getInitiativeList().toDto().equals(expected), "native final initiative list and preserved fields");
        require(decoy.getInitiativeList().toDto().equals(decoyBefore), "decoy list untouched");
        require(NativeContext.currentZone().getName().equals(expectedContext), "native current map preserved");
        if (reads) verifyNativeReads(zone, expected);

        if (empty) {
            require(result.commands().isEmpty() && result.presentations().isEmpty(), "empty native operation has no effects");
            return;
        }

        var requests = new ArrayList<String>();
        var commits = new ArrayList<String>();
        var incomplete = new ArrayList<String>();
        String open = null;
        boolean commitStarted = false;
        var commands = result.commands();
        require(!commands.isEmpty(), "native full-list update attempt recorded");
        for (int i = 0; i < commands.size() - 1; i++) {
            var command = commands.get(i);
            require(command.kind().equals("message") && command.state().equals(before),
                    "event executes before native index/round mutation");
            String[] marker = command.detail().split("\\|", 8);
            require(marker.length == 8 && marker[0].equals("fixture-hook"), "fixed marker syntax");
            String identity = marker[1] + "|" + marker[2];
            require(marker[4].equals(expectedContext) && marker[5].isEmpty(),
                    "native handler uses selected client map and empty resolver token");
            boolean request = marker[2].startsWith("REQUEST_");
            String expectedVote = "";
            if (request) expectedVote = marker[3].equals("exit") && marker[2].equals("REQUEST_VETO") ? "1" : "0";
            require(marker[6].equals(expectedVote), "native initialized/returned initiative denial value");
            var eventArgs = JsonParser.parseString(marker[7]).getAsJsonObject();
            verifyArguments(eventArgs, before, nextIndex, nextRound);
            if (marker[3].equals("entry")) {
                if (open != null) incomplete.add(open);
                open = identity;
                if (marker[2].startsWith("REQUEST_")) {
                    require(!commitStarted, "all request hooks precede commit hooks");
                    requests.add(identity);
                } else {
                    commitStarted = true;
                    commits.add(identity);
                }
            } else {
                require(marker[3].equals("exit") && identity.equals(open), "matching handler completion marker");
                open = null;
            }
        }
        if (open != null) incomplete.add(open);
        require(requests.size() == expectedRequests.size() && requests.containsAll(expectedRequests), "all expected request handlers run once");
        require(commits.size() == expectedCommits.size() && commits.containsAll(expectedCommits), "expected commit handlers run once");

        var update = commands.getLast();
        require(update.kind().equals("updateInitiative") && update.target().equals(zone.getId().toString())
                && update.state().equals(expected), "native final full-list update even after veto");
        var expectedIncomplete = switch (scenario) {
            case "request-error" -> List.of("1|REQUEST_ERROR");
            case "request-assert" -> List.of("1|REQUEST_ASSERT");
            case "request-abort" -> List.of("1|REQUEST_ABORT");
            case "veto-abort" -> List.of("1|REQUEST_VETO_ABORT");
            case "commit-error" -> List.of("1|COMMIT_ERROR");
            case "commit-abort" -> List.of("1|COMMIT_ABORT");
            default -> List.<String>of();
        };
        require(incomplete.equals(expectedIncomplete), "native handler completion or interruption evidence: " + incomplete);

        // Native abort is silent. Parser and assertion errors are preserved as native local chat.
        // A matching final initiative list is insufficient to claim the hook completed.
        var messages = result.presentations().stream()
                .map(p -> p.details().get("message").toString()).toList();
        var errors = messages.stream().filter(message -> !message.startsWith("fixture-hook|")).toList();
        require(messages.size() == commands.size() - 1 + errors.size(), "native chat recorded every marker");
        int errorCount = scenario.endsWith("-error") || scenario.equals("request-assert") ? 1 : 0;
        require(errors.size() == errorCount, "native local error count: " + errors);
        if (scenario.endsWith("-error")) require(errors.getFirst().contains("fixtureUnknownFunction"), "native parser error retained");
        if (scenario.equals("request-assert")) require(errors.getFirst().contains("fixture expected assertion failure"), "native assertion error retained");
    }

    private static void add(NativeGameplayFixture fixture, List<String> expected, int library,
                            NativeGameplayFixture.Script script) {
        fixture.addHandler(library, script);
        expected.add(library + "|" + script.name());
    }

    private record AuthoritySnapshot(String mapId, ZoneDto zone, ZoneDto decoy, List<String> selection) {}

    private static AuthoritySnapshot snapshot(NativeGameplayFixture fixture) {
        return new AuthoritySnapshot(NativeContext.currentZone().getId().toString(), fixture.zone().toDto(),
                fixture.decoy().toDto(), NativeContext.selected(NativeContext.currentZone()).stream()
                        .map(token -> token.getId().toString()).sorted().toList());
    }

    private static NativeGameplayFixture.Capture executeApproved(NativeGameplayFixture fixture, String invocation,
            InitiativeListDto before, InitiativeListDto expected, List<String> requests, List<String> commits,
            int nextIndex, int nextRound) {
        var authority = new NativeGameplayAuthority<AuthoritySnapshot>();
        var baseline = snapshot(fixture);
        require(baseline.mapId().equals(fixture.zone().getId().toString()), "prepare requires exact current map");
        var expectedState = new AuthoritySnapshot(baseline.mapId(), baseline.zone().toBuilder().setInitiative(expected).build(),
                baseline.decoy(), baseline.selection());
        return executeApproved(fixture, invocation, before, expected, requests, commits, nextIndex, nextRound,
                authority, () -> snapshot(fixture), baseline, expectedState);
    }

    static <S> NativeGameplayFixture.Capture executeApproved(NativeGameplayFixture fixture, String invocation,
            InitiativeListDto before, InitiativeListDto expected, List<String> requests, List<String> commits,
            int nextIndex, int nextRound, NativeGameplayAuthority<S> authority, Supplier<S> readSnapshot,
            S baseline, S expectedState) {
        require(NativeContext.currentZone() == fixture.zone(), "prepare requires exact current map");
        var decoyBefore = fixture.decoy().toDto();
        boolean failureCase = invocation.equals("authority-failure");
        boolean vetoCase = invocation.equals("authority-veto");
        var predicted = vetoCase ? NativeGameplayAuthority.Completion.VETOED : NativeGameplayAuthority.Completion.COMPLETED;
        var args = new JsonObject();
        args.add("old", expectedSlot(before, before.getCurrent(), before.getRound()));
        args.add("new", expectedSlot(before, nextIndex, nextRound));
        args.addProperty("direction", "NEXT");
        var effects = new ArrayList<NativeGameplayAuthority.Effect>();
        for (String identity : requests) {
            effects.add(markerEffect(identity, "entry", args, before));
            if (!failureCase) effects.add(markerEffect(identity, "exit", args, before));
        }
        for (String identity : commits) {
            effects.add(markerEffect(identity, "entry", args, before));
            effects.add(markerEffect(identity, "exit", args, before));
        }
        effects.add(effect(new NativeGameplayFixture.Command("updateInitiative", before.getZoneId(), "full list", expected)));
        var captured = new AtomicReference<NativeGameplayFixture.Capture>();
        var proposal = authority.prepare("initiative-next", before.getZoneId(), baseline, predicted, effects,
                expectedState, execution -> {
                    var result = fixture.capture(null, command -> execution.observe(effect(command)),
                            fixture.zone().getInitiativeList()::nextInitiative);
                    captured.set(result);
                    // The native call may have returned normally after a parser/abort failure.
                    // Require independent terminal callback markers for successful completion.
                    var messages = result.presentations().stream().map(p -> p.details().get("message").toString()).toList();
                    long exits = result.commands().stream().filter(command -> command.kind().equals("message")
                            && command.detail().contains("|exit|")).count();
                    if (messages.stream().anyMatch(message -> !message.startsWith("fixture-hook|"))
                            || exits != requests.size() + commits.size()) return NativeGameplayAuthority.Completion.FAILED;
                    boolean nativeVeto = result.commands().stream().filter(command -> command.kind().equals("message"))
                            .map(command -> command.detail().split("\\|", 8))
                            .anyMatch(fields -> fields.length == 8 && fields[2].startsWith("REQUEST_")
                                    && fields[3].equals("exit") && fields[6].equals("1"));
                    return nativeVeto
                            ? NativeGameplayAuthority.Completion.VETOED : NativeGameplayAuthority.Completion.COMPLETED;
                });
        if (invocation.equals("authority-wrong-map")) NativeContext.switchMap(fixture.decoy());
        boolean approved = !invocation.equals("authority-deny");
        var outcome = authority.execute(new NativeGameplayAuthority.Approval<>(proposal, approved), readSnapshot);
        var expectedOutcome = switch (invocation) {
            case "authority-deny" -> NativeGameplayAuthority.Outcome.OWNER_DENIED;
            case "authority-wrong-map" -> NativeGameplayAuthority.Outcome.STALE;
            case "authority-veto" -> NativeGameplayAuthority.Outcome.VETOED;
            case "authority-failure" -> NativeGameplayAuthority.Outcome.UNCERTAIN;
            default -> NativeGameplayAuthority.Outcome.VERIFIED;
        };
        require(outcome == expectedOutcome && authority.frozen() == failureCase, "authority outcome: " + outcome);
        if (!approved || invocation.equals("authority-wrong-map")) {
            require(captured.get() == null && fixture.zone().getInitiativeList().toDto().equals(before)
                    && fixture.decoy().toDto().equals(decoyBefore), "denied or stale context dispatches nothing");
        } else require(captured.get() != null, "approved native dispatch captured");
        return captured.get();
    }

    private static NativeGameplayAuthority.Effect markerEffect(String identity, String stage, JsonObject args,
                                                                InitiativeListDto before) {
        String vote = "";
        if (identity.contains("|REQUEST_")) vote = stage.equals("exit") && identity.endsWith("|REQUEST_VETO") ? "1" : "0";
        String message = "fixture-hook|" + identity + "|" + stage + "|" + NativeGameplayFixture.MAP + "||" + vote + "|" + args;
        return effect(new NativeGameplayFixture.Command("message", NativeGameplayFixture.PLAYER, message, before));
    }

    static JsonObject verifyEncounter(NativeGameplayFixture fixture, Zone zone, InitiativeListDto expected) {
        var params = new JsonObject();
        params.addProperty("mapId", zone.getId().toString());
        var response = fixture.read("get_encounter", params);
        require(response.get("mapId").getAsString().equals(expected.getZoneId())
                && response.get("mapName").getAsString().equals(zone.getName())
                && response.get("round").getAsInt() == expected.getRound()
                && response.get("current").getAsInt() == expected.getCurrent(), "native observer encounter context and turn");
        var entries = response.getAsJsonArray("entries");
        require(entries.size() == expected.getTokensCount(), "native observer preserves entry count");
        for (int index = 0; index < entries.size(); index++) {
            var entry = entries.get(index).getAsJsonObject();
            var nativeEntry = expected.getTokens(index);
            var token = zone.getToken(net.rptools.maptool.model.GUID.valueOf(nativeEntry.getTokenId()));
            require(entry.get("index").getAsInt() == index && entry.get("tokenId").getAsString().equals(nativeEntry.getTokenId())
                    && entry.get("name").getAsString().equals(token.getName())
                    && entry.get("holding").getAsBoolean() == nativeEntry.getHolding()
                    && entry.get("state").getAsString().equals(nativeEntry.hasState() ? nativeEntry.getState().getValue() : ""),
                    "native observer preserves occurrence, ID, name, holding and state");
        }
        return response;
    }

    private static NativeGameplayAuthority.Effect effect(NativeGameplayFixture.Command command) {
        return new NativeGameplayAuthority.Effect(command.kind(), command.target(), command.detail() + "\n" + command.state());
    }

    private static JsonObject expectedSlot(InitiativeListDto before, int offset, int round) {
        var entry = offset < 0 ? null : before.getTokens(offset);
        var slot = new JsonObject();
        slot.addProperty("round", round);
        slot.addProperty("offset", offset);
        slot.addProperty("initiative", entry == null || !entry.hasState() ? "" : entry.getState().getValue());
        slot.addProperty("holding", entry != null && entry.getHolding() ? 1 : 0);
        slot.addProperty("token", entry == null ? "" : entry.getTokenId());
        return slot;
    }

    private static InitiativeListDto seed(Zone zone, String scenario) {
        var first = new Token();
        first.setName("Synthetic first");
        var second = new Token();
        second.setName("Synthetic second");
        zone.putToken(first);
        zone.putToken(second);
        var builder = InitiativeListDto.newBuilder().setZoneId(zone.getId().toString()).setHideNpc(true)
                .setCurrent(scenario.startsWith("initial") || scenario.equals("empty") ? -1 : scenario.startsWith("wrap-") ? 2 : 0)
                .setRound(scenario.startsWith("initial") || scenario.equals("empty") ? -1 : 4);
        if (!scenario.equals("empty")) builder
                .addTokens(TokenInitiativeDto.newBuilder().setTokenId(first.getId().toString())
                        .setState(StringValue.of("13.11")).setHolding(true))
                .addTokens(TokenInitiativeDto.newBuilder().setTokenId(second.getId().toString())
                        .setState(StringValue.of("7 + Dex")))
                .addTokens(TokenInitiativeDto.newBuilder().setTokenId(first.getId().toString()).setHolding(true));
        var state = builder.build();
        var list = InitiativeList.fromDto(state);
        list.setZone(zone);
        zone.setInitiativeList(list);
        require(list.toDto().equals(state), "native list seeded exactly");
        return state;
    }

    private static void verifyNativeReads(Zone zone, InitiativeListDto state) {
        require(NativeContext.currentZone() == zone, "initiative read uses selected map");
        require(CurrentInitiativeFunction.getCurrentInitiative().equals(BigDecimal.valueOf(state.getCurrent())),
                "native initiative index read");
        require(InitiativeRoundFunction.getInitiativeRound().equals(BigDecimal.valueOf(state.getRound())),
                "native initiative round read");
        String current = state.getCurrent() < 0 ? "" : state.getTokens(state.getCurrent()).getTokenId();
        require(CurrentInitiativeFunction.getInitiativeToken().equals(current), "native initiative current token read");
        var first = zone.getToken(new GUID(state.getTokens(0).getTokenId()));
        var second = zone.getToken(new GUID(state.getTokens(1).getTokenId()));
        require(TokenInitFunction.getInitiative(first).equals("13.11, null"), "all native duplicate initiative values");
        require(TokenInitFunction.getInitiative(second).equals("7 + Dex"), "native initiative expression preserved");
        try {
            TokenInitFunction.getInitiative(new Token());
            throw new AssertionError("detached initiative token read was allowed");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().contains("no campaign map"), "detached initiative read rejected");
        }
        require(zone.getInitiativeList().toDto().equals(state), "initiative reads preserve native list exactly");
    }

    private static void verifyReadOnlyInitiative(Zone zone, InitiativeListDto before) {
        var observations = new ArrayList<NativePresentation.Observation>();
        try (var scope = new NativePresentation.Scope(null, observations, "synthetic initiative read-only functions")) {
            rejectInitiativeMutation("setCurrentInitiative", () -> CurrentInitiativeFunction.getInstance()
                    .childEvaluate(null, null, "setCurrentInitiative", List.of(BigDecimal.ONE)));
            rejectInitiativeMutation("setInitiativeRound", () -> InitiativeRoundFunction.getInstance()
                    .childEvaluate(null, null, "setInitiativeRound", List.of(BigDecimal.ONE)));
            rejectInitiativeMutation("setInitiative", () -> TokenInitFunction.getInstance()
                    .childEvaluate(null, null, "setInitiative", List.of(BigDecimal.ONE)));
            rejectInitiativeMutation("addToInitiative", () -> TokenInitFunction.getInstance()
                    .childEvaluate(null, null, "addToInitiative", List.of(BigDecimal.ONE)));
        }
        require(observations.size() == 4 && observations.stream().allMatch(p ->
                        p.kind().equals("unsupported") && p.blocksReadiness()), "initiative mutation requests stay closed");
        require(zone.getInitiativeList().toDto().equals(before), "rejected setters preserve native initiative list");
    }

    private static void verifyReadContext(Zone zone, Zone decoy, InitiativeListDto before, Token omitted) {
        var decoyBefore = decoy.toDto();
        require(TokenInitFunction.getInitiative(omitted).equals(I18N.getText("macro.function.TokenInit.notOnList")),
                "attached token absent from initiative has native no-entry result");
        var first = zone.getToken(new GUID(before.getTokens(0).getTokenId()));
        var stale = Token.fromDto(first.toDto());
        rejectInitiativeRead(() -> TokenInitFunction.getInitiative(stale), "Ambiguous or stale initiative token");
        decoy.putToken(stale);
        try {
            rejectInitiativeRead(() -> TokenInitFunction.getInitiative(first), "Ambiguous or stale initiative token");
            rejectInitiativeRead(() -> TokenInitFunction.getInitiative(stale), "Ambiguous or stale initiative token");
        } finally {
            decoy.removeToken(stale.getId());
        }

        var campaign = MapTool.getCampaign();
        campaign.removeZone(zone.getId());
        try {
            rejectInitiativeRead(CurrentInitiativeFunction::getCurrentInitiative, "No current campaign map for initiative");
            NativeAdapter.selection.reconcile(MapTool.getClient());
            require(NativeContext.currentZone() == null, "selected map removal clears explicit context");
            rejectInitiativeRead(CurrentInitiativeFunction::getInitiativeToken, "No current campaign map for initiative");
            rejectInitiativeRead(InitiativeRoundFunction::getInitiativeRound, "No current campaign map for initiative");
        } finally {
            campaign.putZone(zone);
            NativeAdapter.selection.reconcile(MapTool.getClient());
            NativeContext.switchMap(zone);
        }
        verifyNativeReads(zone, before);
        require(decoy.toDto().equals(decoyBefore), "rejected initiative lookups preserve decoy state");
    }

    private static void rejectInitiativeRead(Runnable read, String message) {
        try {
            read.run();
            throw new AssertionError("invalid initiative context accepted");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().contains(message), "exact invalid initiative context rejection");
        }
    }

    @FunctionalInterface
    private interface InitiativeMutation {
        void invoke() throws ParserException;
    }

    private static void rejectInitiativeMutation(String name, InitiativeMutation mutation) {
        try {
            mutation.invoke();
            throw new AssertionError("initiative mutation accepted: " + name);
        } catch (ParserException expected) {
            require(expected.getMessage().contains("Unsupported headless interaction: " + name), "exact rejected mutation");
        }
    }

    private static void verifyArguments(JsonObject args, InitiativeListDto before, int nextIndex, int nextRound) {
        require(args.size() == 3 && args.get("direction").getAsString().equals("NEXT"), "native argument direction");
        verifySlot(args.getAsJsonObject("old"), before, before.getCurrent(), before.getRound());
        verifySlot(args.getAsJsonObject("new"), before, nextIndex, nextRound);
    }

    private static void verifySlot(JsonObject slot, InitiativeListDto before, int offset, int round) {
        var entry = offset < 0 ? null : before.getTokens(offset);
        require(slot.size() == 5 && slot.get("offset").getAsInt() == offset && slot.get("round").getAsInt() == round,
                "native event offset and round");
        require(slot.get("token").getAsString().equals(entry == null ? "" : entry.getTokenId()), "native event token identity");
        require(slot.get("initiative").getAsString().equals(entry == null || !entry.hasState() ? "" : entry.getState().getValue()),
                "native event initiative state");
        require(slot.get("holding").getAsInt() == (entry != null && entry.getHolding() ? 1 : 0), "native event holding status");
    }
}
