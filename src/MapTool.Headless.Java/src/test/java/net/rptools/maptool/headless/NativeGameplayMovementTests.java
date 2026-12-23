// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.StringValue;
import java.awt.EventQueue;
import java.io.IOException;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import net.rptools.maptool.client.functions.TokenMoveFunctions;
import net.rptools.maptool.client.walker.astar.PathPreview;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.model.Path;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.TokenInitiativeDto;
import net.rptools.maptool.server.proto.ZoneDto;
import net.rptools.maptool.util.EventMacroUtil;

import static net.rptools.maptool.headless.NativeGameplayAuthority.*;
import static net.rptools.maptool.headless.NativeSpatialTests.check;
import static net.rptools.maptool.headless.NativeSpatialTests.token;

/** Offline single-token movement proof with separately approved synthetic publications. */
final class NativeGameplayMovementTests {
    private static final List<PathPreview.Cell> ROUTE = List.of(
            cell(-2, 1), cell(-1, 1), cell(-1, 2), cell(0, 2), cell(1, 2));
    private static final List<PathPreview.Cell> PREFIX = List.of(cell(-2, 1), cell(-1, 1), cell(-1, 2));
    private static final List<PathPreview.Cell> OFF_PATH = List.of(
            cell(-2, 1), cell(-2, 0), cell(-1, 0), cell(0, 0), cell(1, 0));
    private static final String FULL_PIXELS = "[{\"x\":-93,\"y\":41},{\"x\":-43,\"y\":41},"
            + "{\"x\":-43,\"y\":91},{\"x\":7,\"y\":91},{\"x\":57,\"y\":91}]";
    private static final String PREFIX_PIXELS = "[{\"x\":-93,\"y\":41},{\"x\":-43,\"y\":41},{\"x\":-43,\"y\":91}]";
    private static final String OFF_PATH_PIXELS = "[{\"x\":-93,\"y\":41},{\"x\":-93,\"y\":-9},"
            + "{\"x\":-43,\"y\":-9},{\"x\":7,\"y\":-9},{\"x\":57,\"y\":-9}]";
    private enum Variation { NORMAL, MISMATCH, MAP_DRIFT, OWNER_DENIED }

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException ignored) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            if (args.length != 1) throw new IllegalArgumentException("Expected movement fixture scenario");
            run(args[0]);
            exit = 0;
        } catch (Throwable error) {
            error.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    static void run(String scenario) throws Exception {
        var fixture = NativeGameplayFixture.start();
        try {
            EventQueue.invokeAndWait(() -> new Session(fixture).run(scenario));
        } finally {
            fixture.close();
        }
        System.out.println("PASS offline native movement " + scenario);
    }

    private record Snapshot(ZoneDto map, ZoneDto decoy, Map<String, Object> selection) {
        Snapshot withActor(TokenDto replacement) {
            var builder = map.toBuilder();
            for (int i = 0; i < map.getTokensCount(); i++) {
                if (map.getTokens(i).getId().equals(replacement.getId()))
                    return new Snapshot(builder.setTokens(i, replacement).build(), decoy, selection);
            }
            throw new AssertionError("Expected synthetic actor missing from snapshot");
        }
    }

    private static final class Session {
        final NativeGameplayFixture fixture;
        final Zone zone;
        final Token actor;
        final Token nextActor;
        final NativeGameplayAuthority<Snapshot> authority = new NativeGameplayAuthority<>();
        final List<TokenDto> publications = new ArrayList<>();
        final List<String> chronology = new ArrayList<>();
        final TokenDto original;

        Session(NativeGameplayFixture fixture) {
            this.fixture = fixture;
            zone = fixture.zone();
            zone.getGrid().setSize(50);
            zone.getGrid().setOffset(7, -9);
            zone.setHasFog(false);
            zone.setBackgroundPaint(new DrawableColorPaint(0));
            fixture.decoy().setBackgroundPaint(new DrawableColorPaint(0));
            actor = token(zone, "Medium", -93, 41);
            actor.setName("Synthetic movement actor");
            actor.setVisible(true);
            actor.setNotes("fixture notes");
            actor.setGMNotes("fixture GM notes");
            actor.setGMName("fixture GM name");
            actor.setLastPath(path(List.of(cell(-3, 1), cell(-2, 1))));
            NativeContext.selection(zone).replaceSelection(List.of(actor.getId()));
            nextActor = token(zone, "Medium", 507, 491);
            original = actor.toDto();
            check(Token.fromDto(original).toDto().equals(original), "canonical synthetic token baseline");
        }

        void run(String scenario) {
            if (scenario.startsWith("frame-query-")) {
                frameQuery(scenario);
                return;
            }
            geometry();
            boolean pit = scenario.startsWith("pit") && !scenario.equals("pit-off-path");
            var route = scenario.equals("pit-off-path") ? OFF_PATH : ROUTE;
            var script = switch (scenario) {
                case "no-handler" -> null;
                case "allow" -> NativeGameplayFixture.Script.MOVE_ALLOW;
                case "veto" -> NativeGameplayFixture.Script.MOVE_VETO;
                case "pit", "pit-off-path", "pit-stale", "pit-map-drift", "pit-selection-drift",
                        "pit-reset-mismatch", "pit-prefix-map-drift", "pit-prefix-mismatch", "pit-prefix-denied",
                        "pit-then-next" ->
                        NativeGameplayFixture.Script.MOVE_VETO_EFFECT;
                default -> throw new IllegalArgumentException("Unknown movement fixture scenario");
            };
            if (script != null) fixture.addHandler(1, script);
            if (scenario.equals("pit-then-next")) seedEncounter();
            assertRead(-93, 41, false);
            boolean veto = pit || scenario.equals("veto");
            var moved = move(route, script != null, veto, pit, Variation.NORMAL);
            check(moved == (veto ? Outcome.VETOED : Outcome.VERIFIED), "expected native move outcome: " + moved);
            check(publications.size() == 1 && actor.toDto().getLastPath().equals(path(route).toDto()),
                    "full movement publication precedes hook and even a veto does not automatically reset");
            check(actor.getX() == 57 && actor.getY() == (route == OFF_PATH ? -9 : 91), "full intended destination observed");
            assertRead(57, route == OFF_PATH ? -9 : 91, pit);
            if (!veto) {
                check(chronology.equals(script == null ? List.of("publish") : List.of("publish", "hook")),
                        "one move publication and at most one callback");
                check(!"veto-retained".equals(actor.getProperty("FixtureEffect")), "no pit side effect");
                return;
            }

            List<PathPreview.Cell> shortenedRoute = pit
                    ? firstPitPrefix(Path.fromDto(publications.getFirst().getLastPath()), List.of(polygon(-38, 96))) : List.of();
            if (pit) check(shortenedRoute.equals(PREFIX), "first native pit crossing yields independently specified route prefix");

            // A veto is terminal for this movement proposal. A distinct approval is needed
            // for the renderer-style reset, and the next move has a fresh baseline/approval.
            requireTargetContext();
            var preReset = snapshot();
            var reset = resetDto(actor.toDto());
            var sent = new AtomicBoolean(false);
            var resetProposal = authority.prepare("reset-to-original-square", target(), preReset,
                    Completion.COMPLETED, List.of(publication(reset)), preReset.withActor(reset), execution -> {
                        restoreStart(actor);
                        publish(execution);
                        sent.set(true);
                        return Completion.COMPLETED;
                    });
            if (List.of("pit-stale", "pit-map-drift", "pit-selection-drift").contains(scenario)) {
                switch (scenario) {
                    case "pit-stale" -> actor.setNotes("synthetic concurrent edit");
                    case "pit-map-drift" -> NativeContext.switchMap(fixture.decoy());
                    case "pit-selection-drift" -> NativeContext.selection(zone).replaceSelection(List.of());
                    default -> throw new AssertionError("Unexpected drift case");
                }
                check(authority.execute(new Approval<>(resetProposal, true), this::snapshot) == Outcome.STALE,
                        "stale approval rejected before reset");
                check(!sent.get() && publications.size() == 1 && actor.getX() == 57,
                        "stale reset never publishes and no prefix is attempted");
                check("veto-retained".equals(actor.getProperty("FixtureEffect")), "stale reset preserves callback effect");
                return;
            }
            boolean resetMismatch = scenario.equals("pit-reset-mismatch");
            Supplier<Snapshot> resetObservation = () -> resetMismatch && sent.get()
                    ? snapshot().withActor(actor.toDto().toBuilder().setLastX(actor.getX() - 1).build())
                    : snapshot();
            var resetResult = authority.execute(new Approval<>(resetProposal, true), resetObservation);
            check(publications.size() == 2, "exactly one separately approved reset publication");
            if (resetMismatch) {
                check(resetResult == Outcome.UNCERTAIN && authority.frozen(), "mismatched reset freezes session");
                assertFrozen();
                check("veto-retained".equals(actor.getProperty("FixtureEffect")), "ambiguous reset preserves observed hook effect");
                return;
            }
            check(resetResult == Outcome.VERIFIED && actor.toDto().equals(reset), "reset independently verified");
            check(actor.getX() == original.getX() && actor.getY() == original.getY()
                    && actor.getLastX() == original.getX() && actor.getLastY() == original.getY()
                    && actor.getLastPath() == null, "native reset returns origin and clears obsolete movement history");
            assertRead(-93, 41, pit);
            if (!pit) {
                check(chronology.equals(List.of("publish", "hook", "publish")), "veto and approved reset order");
                return;
            }
            check("veto-retained".equals(actor.getProperty("FixtureEffect")), "actual native local hook effect survived reset");
            var variation = switch (scenario) {
                case "pit-prefix-mismatch" -> Variation.MISMATCH;
                case "pit-prefix-map-drift" -> Variation.MAP_DRIFT;
                case "pit-prefix-denied" -> Variation.OWNER_DENIED;
                default -> Variation.NORMAL;
            };
            var prefixResult = move(shortenedRoute, true, false, false, variation);
            if (variation == Variation.MAP_DRIFT || variation == Variation.OWNER_DENIED) {
                check(prefixResult == (variation == Variation.MAP_DRIFT ? Outcome.STALE : Outcome.OWNER_DENIED)
                        && publications.size() == 2 && actor.getLastPath() == null
                        && "veto-retained".equals(actor.getProperty("FixtureEffect")),
                        "shortened move refused before publication; verified reset and callback effect retained");
                return;
            }
            check(publications.size() == 3, "exactly one fresh shortened movement publication");
            if (scenario.equals("pit-prefix-mismatch")) {
                check(prefixResult == Outcome.UNCERTAIN && authority.frozen(), "mismatched prefix freezes session");
                assertFrozen();
                return;
            }
            check(prefixResult == Outcome.VERIFIED, "fresh shortened move independently verified");
            var history = actor.toDto().getLastPath();
            check(history.getCellsList().equals(publications.getFirst().getLastPath().getCellsList().subList(0, 3))
                    && history.equals(path(PREFIX).toDto()), "final history is exactly original ordered route prefix");
            check(actor.getX() == -43 && actor.getY() == 91 && actor.getLastX() == original.getX()
                    && actor.getLastY() == original.getY(), "first pit square and preceding origin retained");
            assertRead(-43, 91, true);
            check("veto-retained".equals(actor.getProperty("FixtureEffect"))
                    && chronology.equals(List.of("publish", "effect", "hook", "publish", "publish", "hook")),
                    "single pit hook effect persists through distinct reset and prefix callbacks");
            if (scenario.equals("pit-then-next")) advanceAfterPit();
        }

        private void frameQuery(String scenario) {
            var namespace = "fixture-frame-query";
            var frameName = "Synthetic dormant panel";
            var event = TokenMoveFunctions.ON_TOKEN_MOVE_COMPLETE_CALLBACK;
            var library = new Token();
            library.setName("Lib:" + namespace);
            library.setOwnedByAll(false);
            library.addOwner(NativeGameplayFixture.PLAYER);
            fixture.decoy().putToken(library);
            var button = new MacroButtonProperties(1);
            button.setLabel(event);
            String query = switch (scenario) {
                case "frame-query-closed" -> "[h:assert(isFrameVisible('" + frameName + "') == 0,'closed frame',0)]"
                        + "[h:assert(ISFRAMEVISIBLE('Another dormant panel') == 0,'another closed frame',0)]";
                case "frame-query-rejected" -> "[h:probe=isDialogVisible('" + frameName + "')]";
                case "frame-query-arity" -> "[h:probe=isFrameVisible('" + frameName + "','extra')]";
                case "frame-query-reserved" -> "[h:probe=isFrameVisible('MapTool-Internal:fixture')]";
                default -> throw new AssertionError("Unknown frame query scenario");
            };
            button.setCommand(query + "[h:tokens.denyMove=1]");
            button.setAllowPlayerEdits(false);
            button.setTokenId(library);
            library.saveMacro(button);
            LibraryManager.reconcilePassiveTokens();

            requireTargetContext();
            var targets = new LibraryManager().getLegacyEventTargets(event).join();
            check(targets.size() == 1 && targets.getFirst().getNamespace().join().equals(namespace),
                    "exact synthetic movement handler discovered");
            var before = snapshot();
            var observations = new ArrayList<NativePresentation.Observation>();
            boolean veto;
            // No command capture is armed: the fixture rejects every command attempt,
            // and its close() checks the rejection ledger even on a swallowed exception.
            try (var scope = new NativePresentation.Scope(null, observations, "synthetic movement frame query")) {
                veto = EventMacroUtil.pollEventHandlerForVeto(event, namespace, pathPixels(zone, path(ROUTE)), actor,
                        TokenMoveFunctions.ON_TOKEN_MOVE_DENY_VARIABLE,
                        Map.of(TokenMoveFunctions.ON_TOKEN_MOVE_COUNT_VARIABLE, 1));
            }
            if (scenario.equals("frame-query-closed")) {
                check(veto && observations.isEmpty(), "closed native frame queries complete before the explicit veto");
            } else {
                // Native veto polling treats parser failures as no veto. Its return alone
                // would therefore incorrectly classify this incomplete callback as success.
                check(!veto, "native polling did not reach the synthetic post-query veto assignment");
                boolean unsupportedQuery = scenario.equals("frame-query-rejected");
                check(observations.size() == (unsupportedQuery ? 2 : 1), "native query rejection evidence");
                if (unsupportedQuery) {
                    var unsupported = observations.getFirst();
                    check(unsupported.kind().equals("unsupported") && unsupported.blocksReadiness()
                            && "isDialogVisible".equalsIgnoreCase(unsupported.details().get("operation").toString())
                            && List.of(frameName).equals(unsupported.details().get("arguments")),
                            "other frame query remains unsupported headlessly");
                }
                var error = observations.getLast();
                check(error.kind().equals("chat") && !error.details().get("message").toString().isBlank(),
                        "native local parser error retained");
                if (unsupportedQuery) check(error.details().get("message").toString()
                        .contains("Unsupported headless interaction: isDialogVisible"), "exact unsupported query error");
            }
            check(snapshot().equals(before) && publications.isEmpty() && chronology.isEmpty(),
                    "rejected movement callback changes neither map, selection nor publication state");
        }

        private void seedEncounter() {
            nextActor.setName("Synthetic next actor");
            var baseline = InitiativeListDto.newBuilder().setZoneId(zone.getId().toString())
                    .setRound(2).setCurrent(0).setHideNpc(true)
                    .addTokens(TokenInitiativeDto.newBuilder().setTokenId(actor.getId().toString())
                            .setState(StringValue.of("13.11")).setHolding(true))
                    .addTokens(TokenInitiativeDto.newBuilder().setTokenId(nextActor.getId().toString())
                            .setState(StringValue.of("7 + Dex"))).build();
            var list = InitiativeList.fromDto(baseline);
            list.setZone(zone);
            zone.setInitiativeList(list);
            fixture.addHandler(1, NativeGameplayFixture.Script.REQUEST_ALLOW);
            fixture.addHandler(1, NativeGameplayFixture.Script.COMMIT);
            NativeGameplayInitiativeTests.verifyEncounter(fixture, zone, baseline);
        }

        private void advanceAfterPit() {
            requireTargetContext();
            var baseline = snapshot();
            var before = baseline.map().getInitiative();
            check(before.getCurrent() == 0 && before.getRound() == 2 && before.getTokensCount() == 2
                    && before.getTokens(0).getTokenId().equals(actor.getId().toString())
                    && before.getTokens(1).getTokenId().equals(nextActor.getId().toString()),
                    "verified pit sequence preserved active actor and next occurrence");
            var projectionBefore = NativeGameplayInitiativeTests.verifyEncounter(fixture, zone, before);
            var expected = before.toBuilder().setCurrent(1).build();
            var expectedState = new Snapshot(baseline.map().toBuilder().setInitiative(expected).build(),
                    baseline.decoy(), baseline.selection());
            var retainedActor = actor.toDto();
            var retainedPublications = List.copyOf(publications);
            var retainedChronology = List.copyOf(chronology);
            var capture = NativeGameplayInitiativeTests.executeApproved(fixture, "authority-allow", before, expected,
                    List.of("1|REQUEST_ALLOW"), List.of("1|COMMIT"), 1, before.getRound(),
                    authority, this::snapshot, baseline, expectedState);
            check(capture.commands().size() == 5 && capture.presentations().size() == 4
                    && capture.commands().getLast().kind().equals("updateInitiative"), "exact native Next observations");
            var projectionAfter = NativeGameplayInitiativeTests.verifyEncounter(fixture, zone, expected);
            check(projectionBefore.get("campaignId").equals(projectionAfter.get("campaignId")), "same campaign observer before and after Next");
            assertRead(-43, 91, true);
            check(snapshot().equals(expectedState) && actor.toDto().equals(retainedActor)
                    && actor.toDto().getLastPath().equals(path(PREFIX).toDto())
                    && publications.equals(retainedPublications) && chronology.equals(retainedChronology),
                    "Next preserves complete pit effect, shortened history, selection and movement publications");
        }

        private Outcome move(List<PathPreview.Cell> route, boolean handler, boolean veto, boolean effect, Variation variation) {
            requireTargetContext();
            var before = snapshot();
            var movement = NativeMoveToken.moved(actor.toDto(), zone.getGrid(), route);
            var expectedActor = Token.fromDto(movement);
            if (effect) expectedActor.setProperty("FixtureEffect", "veto-retained");
            var expected = before.withActor(expectedActor.toDto());
            var effects = new ArrayList<Effect>();
            effects.add(publication(movement));
            if (effect) effects.add(new Effect("updateTokenProperty", target(), "FixtureEffect=veto-retained"));
            var arguments = pathPixels(zone, path(route));
            String expectedPixels = route.equals(ROUTE) ? FULL_PIXELS : route.equals(PREFIX) ? PREFIX_PIXELS : OFF_PATH_PIXELS;
            check(JsonParser.parseString(arguments).equals(JsonParser.parseString(expectedPixels)),
                    "ordered native grid conversion of path arguments");
            if (handler) effects.add(new Effect("hook", target(), arguments));
            var sent = new AtomicBoolean(false);
            var proposal = authority.prepare("move:" + arguments, target(), before,
                    veto ? Completion.VETOED : Completion.COMPLETED, effects, expected, execution -> {
                        commitModel(route);
                        check(actor.toDto().equals(movement), "native anchor movement equals 2F movement DTO");
                        publish(execution);
                        sent.set(true);
                        return callback(handler, effect, arguments, execution);
                    });
            Supplier<Snapshot> observation = () -> variation == Variation.MISMATCH && sent.get()
                    ? snapshot().withActor(actor.toDto().toBuilder().clearLastPath().build()) : snapshot();
            if (variation == Variation.MAP_DRIFT) NativeContext.switchMap(fixture.decoy());
            return authority.execute(new Approval<>(proposal, variation != Variation.OWNER_DENIED), observation);
        }

        private Completion callback(boolean handler, boolean effect, String arguments, Execution execution) {
            var denied = new AtomicBoolean(false);
            var capture = fixture.capture(effect ? actor : null, command -> {
                switch (command.kind()) {
                    case "updateTokenProperty" -> {
                        check(effect && command.target().equals(actor.getId().toString())
                                && command.detail().equals("FixtureEffect=veto-retained")
                                && "veto-retained".equals(actor.getProperty("FixtureEffect")), "approved native local effect observed");
                        chronology.add("effect");
                        execution.observe(new Effect("updateTokenProperty", target(), command.detail()));
                    }
                    case "message" -> {
                        String prefix = "fixture-hook|move|" + actor.getId() + "|" + zone.getName() + "|1|";
                        check(handler && command.detail().startsWith(prefix)
                                && JsonParser.parseString(command.detail().substring(prefix.length())).equals(JsonParser.parseString(arguments)),
                                "native callback completed with token, current map, count and ordered pixel arguments: " + command.detail());
                        chronology.add("hook");
                        execution.observe(new Effect("hook", target(), arguments));
                    }
                    default -> throw new AssertionError("Unexpected native command: " + command.kind());
                }
            }, () -> {
                check(actor.toDto().equals(publications.getLast()), "hook begins after exact full-token publication");
                var libraries = new LibraryManager().getLegacyEventTargets(TokenMoveFunctions.ON_TOKEN_MOVE_COMPLETE_CALLBACK).join();
                check(libraries.size() == (handler ? 1 : 0), "expected native legacy movement handler discovery");
                if (libraries.isEmpty()) {
                    // This native path has no renderer access until a handler is found.
                    denied.set(!TokenMoveFunctions.callForIndividualTokenMoveVetoes(actor.getLastPath(), List.of(actor)).isEmpty());
                } else {
                    // TokenMoveFunctions needs a desktop renderer even to encode the path.
                    // Adapt that boundary with the explicit synthetic zone's native grid
                    // conversion. The native library lookup and veto interpreter are unchanged.
                    denied.set(EventMacroUtil.pollEventHandlerForVeto(TokenMoveFunctions.ON_TOKEN_MOVE_COMPLETE_CALLBACK,
                            libraries.getFirst().getNamespace().join(), arguments, actor,
                            TokenMoveFunctions.ON_TOKEN_MOVE_DENY_VARIABLE,
                            Map.of(TokenMoveFunctions.ON_TOKEN_MOVE_COUNT_VARIABLE, 1)));
                }
            });
            var commands = capture.commands();
            check(commands.size() == (handler ? effect ? 2 : 1 : 0),
                    "exact hook command and completion marker count: " + commands + "; presentation=" + capture.presentations());
            if (handler) {
                check(capture.presentations().size() == 1 && !capture.presentations().getFirst().blocksReadiness()
                        && capture.presentations().getFirst().kind().equals("chat")
                        && capture.presentations().getFirst().details().get("message").equals(commands.getLast().detail()),
                        "only expected movement marker presented: " + capture.presentations());
            } else check(capture.presentations().isEmpty(), "no movement callback presentation");
            return denied.get() ? Completion.VETOED : Completion.COMPLETED;
        }

        private void commitModel(List<PathPreview.Cell> route) {
            var path = path(route).derive(zone.getGrid(), actor, actor);
            actor.setLastPath(path);
            var destination = zone.getGrid().convert((CellPoint) path.getWayPointList().getLast());
            var center = zone.getGrid().getCenterOffset();
            destination.x += (int) center.x;
            destination.y += (int) center.y;
            actor.moveDragAnchorTo(zone, destination);
        }

        private TokenDto resetDto(TokenDto moved) {
            return moved.toBuilder().setX(original.getX()).setY(original.getY())
                    .setLastX(original.getX()).setLastY(original.getY()).clearLastPath().build();
        }

        private void restoreStart(Token token) {
            var start = zone.getGrid().convert((CellPoint) token.getLastPath().getCellPath().getFirst());
            token.setX(start.x);
            token.setY(start.y);
            token.setX(start.x);
            token.setY(start.y);
            token.setLastPath(null);
        }

        private void publish(Execution execution) {
            zone.putToken(actor);
            // Detached 2F native envelope; only test-local model state and immutable message evidence.
            var message = NativeMoveToken.envelope(zone.getId().toString(), actor.toDto()).getPutTokenMsg();
            check(message.getZoneGuid().equals(zone.getId().toString()), "exact synthetic publication target");
            var published = message.getToken();
            publications.add(published);
            chronology.add("publish");
            execution.observe(publication(published));
        }

        private Snapshot snapshot() {
            return new Snapshot(zone.toDto(), fixture.decoy().toDto(), NativeAdapter.selection.state());
        }

        private void assertRead(int x, int y, boolean retained) {
            var query = new JsonObject();
            query.addProperty("mapId", zone.getId().toString());
            query.addProperty("tokenId", actor.getId().toString());
            var requested = new JsonArray();
            requested.add("FixtureEffect");
            query.add("properties", requested);
            var details = fixture.read("get_token_details", query);
            check(details.get("mapId").getAsString().equals(zone.getId().toString())
                    && details.get("tokenId").getAsString().equals(actor.getId().toString())
                    && details.get("x").getAsInt() == x && details.get("y").getAsInt() == y,
                    "focused native adapter read reports exact synthetic target and position");
            var properties = details.getAsJsonObject("properties");
            var missing = details.getAsJsonArray("missingProperties");
            if (retained) check(properties.size() == 1 && properties.get("FixtureEffect").getAsString().equals("veto-retained")
                    && missing.isEmpty(), "focused native adapter read exposes retained hook effect");
            else check(properties.isEmpty() && missing.equals(requested), "focused native adapter read reports missing hook effect");
        }

        private void requireTargetContext() {
            check(NativeContext.currentZone() == zone && NativeContext.selection(zone).getSelectedTokenIds().equals(java.util.Set.of(actor.getId())),
                    "movement proposal uses the selected synthetic map and actor");
        }
        private String target() { return zone.getId() + "/" + actor.getId(); }

        private void assertFrozen() {
            var state = snapshot();
            int sent = publications.size();
            try {
                authority.prepare("forbidden-retry", target(), state, Completion.COMPLETED, List.of(), state,
                        execution -> { throw new AssertionError("Unexpected retry"); });
                throw new AssertionError("Frozen session accepted a new proposal");
            } catch (IllegalStateException expected) {
                check(publications.size() == sent, "no additional reset, prefix or retry publication");
            }
        }

        private Effect publication(TokenDto dto) {
            return new Effect("putToken", target(), tokenDigest(dto));
        }

        private void geometry() {
            var path = path(ROUTE);
            String pixelPath = pathPixels(zone, path);
            var pit = polygon(-38, 96);
            var offPath = polygon(-88, 146);
            var pitHits = crossed(zone, actor, pit, pixelPath);
            check(pitHits.equals(List.of(Map.of("x", -43, "y", 91))),
                    "native moved-over-points identifies intermediate pit square only");
            var firstPit = zone.getGrid().convert((CellPoint) path(PREFIX).getCellPath().getLast());
            check(pitHits.getFirst().equals(Map.of("x", firstPit.x, "y", firstPit.y)),
                    "shortened route ends at first native pit intersection");
            var secondPit = polygon(12, 96);
            check(crossed(zone, actor, secondPit, pixelPath).equals(List.of(Map.of("x", 7, "y", 91))),
                    "second synthetic pit crosses a later anchor");
            check(firstPitPrefix(path, List.of(secondPit, pit)).equals(PREFIX)
                    && firstPitPrefix(path, List.of(pit, secondPit)).equals(PREFIX),
                    "first native hit wins in recorded path order regardless of pit configuration order");
            check(crossed(zone, actor, pit, pathPixels(zone, path(OFF_PATH))).isEmpty(),
                    "same-length detour has no native pit crossing");
            check(crossed(zone, actor, offPath, pixelPath).isEmpty(), "native off-path pit control");
            // Large footprint intersects an adjacent square absent from the anchor route.
            var large = Token.fromDto(actor.toDto());
            large.setFootprint(zone.getGrid(), zone.getGrid().getFootprints().stream()
                    .filter(footprint -> footprint.getName().equals("Large")).findFirst().orElseThrow());
            var besidePath = polygon(12, 146);
            check(crossed(zone, actor, besidePath, pixelPath).isEmpty(), "medium footprint misses adjacent pit");
            check(crossed(zone, large, besidePath, pixelPath).equals(List.of(Map.of("x", -43, "y", 91), Map.of("x", 7, "y", 91))),
                    "native large footprint crosses adjacent square at two intermediate anchors");
            check(crossed(zone, large, offPath, pixelPath).isEmpty(), "large footprint off-path control");
        }

        private List<PathPreview.Cell> firstPitPrefix(Path<?> recordedPath, List<String> pits) {
            var pixels = pathPixels(zone, recordedPath);
            var hits = pits.stream().map(pit -> crossed(zone, actor, pit, pixels)).toList();
            var prefix = new ArrayList<PathPreview.Cell>();
            for (var point : recordedPath.getCellPath()) {
                var cell = (CellPoint) point;
                prefix.add(NativeGameplayMovementTests.cell(cell.x, cell.y));
                var anchor = zone.getGrid().convert(cell);
                if (hits.stream().anyMatch(result -> result.contains(Map.of("x", anchor.x, "y", anchor.y))))
                    return List.copyOf(prefix);
            }
            throw new AssertionError("Expected a native intersection within the synthetic recorded path");
        }
    }

    private static List<?> crossed(Zone zone, Token token, String polygon, String path) {
        try {
            // The public macro evaluator requires a renderer even with explicit path input.
            // Call its pinned private geometry method with the native model and path only.
            Method method = TokenMoveFunctions.class.getDeclaredMethod("crossedPoints", Zone.class,
                    Token.class, String.class, String.class);
            method.setAccessible(true);
            return (List<?>) method.invoke(TokenMoveFunctions.getInstance(), zone, token, polygon, path);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Pinned native crossedPoints method unavailable", error);
        }
    }

    private static String polygon(int x, int y) {
        // Strictly interior square, avoiding boundary contact ambiguity.
        var corners = new JsonArray();
        corners.add(point(x, y));
        corners.add(point(x + 40, y));
        corners.add(point(x + 40, y + 40));
        corners.add(point(x, y + 40));
        return corners.toString();
    }

    private static JsonObject point(int x, int y) {
        var point = new JsonObject();
        point.addProperty("x", x);
        point.addProperty("y", y);
        return point;
    }

    private static String pathPixels(Zone zone, Path<?> path) {
        var result = new JsonArray();
        for (var cell : path.getCellPath()) {
            var nativePoint = zone.getGrid().convert((CellPoint) cell);
            result.add(point(nativePoint.x, nativePoint.y));
        }
        return result.toString();
    }

    private static Path<CellPoint> path(List<PathPreview.Cell> cells) {
        var result = new Path<CellPoint>();
        var points = cells.stream().map(cell -> new CellPoint(cell.x(), cell.y())).toList();
        result.appendWaypoint(points.getFirst());
        result.appendPartialPath(points.subList(1, points.size()));
        return result;
    }

    private static PathPreview.Cell cell(int x, int y) { return new PathPreview.Cell(x, y); }

    private static String tokenDigest(TokenDto token) {
        try {
            var bytes = new byte[token.getSerializedSize()];
            var output = CodedOutputStream.newInstance(bytes);
            output.useDeterministicSerialization();
            token.writeTo(output);
            output.checkNoSpaceLeft();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (IOException | NoSuchAlgorithmException error) {
            throw new AssertionError("Cannot digest complete synthetic token publication", error);
        }
    }
}
