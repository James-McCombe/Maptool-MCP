// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.common.eventbus.Subscribe;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.simple.DisconnectHandler;
import net.rptools.clientserver.simple.MessageHandler;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ServerCommandClientImpl;
import net.rptools.maptool.client.script.javascript.api.JSAPIToken;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.zones.TokensChanged;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;
import net.rptools.maptool.server.proto.TokenUpdateDto;
import net.rptools.maptool.server.proto.UpdateTokenPropertyMsg;

/** Socket-free native setter, model event and encoder evidence on invented objects. */
public final class SyntheticTokenDeltaTests {
    private static final String PLAYER = "synthetic-delta-owner";
    private static final String PROPERTY = "synthetic-counter";
    private static final String STATE = "synthetic-marker";

    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException stopped) { return; }
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            check(args.length == 0 && IsolatedPreferencesFactory.isActive()
                    && Boolean.getBoolean("maptool.stageOne") && GraphicsEnvironment.isHeadless(),
                    "Fixed isolated headless scenario required");
            run();
            System.out.println("PASS synthetic token setter boundaries");
            exit = 0;
        } catch (Throwable failure) {
            failure.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void run() throws Exception {
        var activeSink = new CaptureConnection();
        var encoderSink = new CaptureConnection();
        var active = new DisposableClient(PLAYER, activeSink, false);
        var encoder = new DisposableClient("synthetic-delta-encoder", encoderSink, true);
        try {
            MapTool.initializeStageOne(active);
            EventQueue.invokeAndWait(() -> {
                check(active.getState() == MapToolClient.State.New && encoder.getState() == MapToolClient.State.New,
                        "Both clients remain unstarted");
                check(MapTool.getServer() == null && MapTool.getFrame() == null && Window.getWindows().length == 0,
                        "No host or desktop renderer");
                var campaign = active.getCampaign();
                var campaignBefore = campaign.toDto();
                var token = token("Synthetic detached token");
                check(token.isOwner(PLAYER) && !token.isOwner("synthetic-other"), "Native explicit token ownership");
                check(NativeContext.zones().stream().noneMatch(zone -> zone.getToken(token.getId()) != null),
                        "Token is detached from the active campaign");
                var api = new JSAPIToken(token);
                var before = token.toDto();
                denied(() -> api.setProperty(PROPERTY, "next"));
                denied(() -> api.setState(STATE, true));
                check(token.toDto().equals(before) && activeSink.attempts == 0,
                        "Default-deny adapted setters preserve the detached token");

                // Historical desktop ordering: manual local setter followed by the
                // untouched renderer-dependent native overload. The headless JS
                // overlay must now reject before reaching either of these steps.
                var propertyExpected = before.toBuilder().putProperties(PROPERTY, "next").build();
                token.setProperty(PROPERTY, "next");
                rendererFailure(() -> MapTool.serverCommand().updateTokenProperty(token,
                        Token.Update.setProperty, PROPERTY, "next"));
                check(token.toDto().equals(propertyExpected) && activeSink.attempts == 0,
                        "Property changes locally before renderer failure without transmission");
                var stateExpected = propertyExpected.toBuilder().putState(STATE,
                        TokenDto.State.newBuilder().setBoolValue(true).build()).build();
                token.setState(STATE, true);
                rendererFailure(() -> MapTool.serverCommand().updateTokenProperty(token,
                        Token.Update.setState, STATE, true));
                check(token.toDto().equals(stateExpected) && activeSink.attempts == 0,
                        "Boolean state changes locally before renderer failure without transmission");

                // The explicit-map sender is an encoder only. A synthetic ID is sufficient,
                // and this separate client has no campaign target, receiver or live transport.
                var mapId = new GUID();
                var encoderId = new GUID();
                send(encoder, encoderSink, mapId, encoderId, Token.Update.setProperty,
                        List.of(string(PROPERTY), string("next")));
                send(encoder, encoderSink, mapId, encoderId, Token.Update.setState,
                        List.of(string(STATE), TokenPropertyValueDto.newBuilder().setBoolValue(true).build()));
                check(token.toDto().equals(stateExpected) && encoderSink.attempts == 2 && activeSink.attempts == 0,
                        "Two exact native delta frames without further model changes");
                check(MapTool.getCampaign() == campaign && campaign.toDto().equals(campaignBefore),
                        "Active campaign preserved");

                guardedDeltas(active, encoder, activeSink, token);
                orderedDeltas(active, encoder, activeSink);
                check(active.getState() == MapToolClient.State.New && encoder.getState() == MapToolClient.State.New
                        && !active.getConnection().isAlive() && !encoder.getConnection().isAlive()
                        && MapTool.getServer() == null && MapTool.getFrame() == null && Window.getWindows().length == 0,
                        "No connection, desktop or host was opened");
            });
        } finally {
            encoder.close();
            active.close();
        }
    }

    private static Token token(String name) {
        var token = new Token();
        token.setName(name);
        token.setOwnedByAll(false);
        token.addOwner(PLAYER);
        token.setProperty(PROPERTY, "prior");
        token.setProperty("unchanged", "retained");
        token.setState("unchanged", true);
        return token;
    }

    private static Zone zone(String name) {
        var zone = new Zone();
        zone.setName(name);
        zone.setGrid(new SquareGrid());
        zone.setHasFog(false);
        zone.setBackgroundPaint(new DrawableColorPaint(0));
        return zone;
    }

    private static void guardedDeltas(DisposableClient active, DisposableClient encoder,
                                      CaptureConnection sink, Token detached) {
        var campaign = new Campaign();
        var current = zone("Synthetic current map");
        var target = zone("Synthetic target map");
        var token = token("Synthetic attached token");
        var other = token("Synthetic other token");
        campaign.putZone(current);
        campaign.putZone(target);
        current.putToken(other);
        target.putToken(token);
        active.setCampaign(campaign);
        StageOne.campaignReceived();
        NativeAdapter.selection.reconcile(active);
        NativeContext.switchMap(current);
        var api = new JSAPIToken(token);
        var before = token.toDto();
        var otherBefore = other.toDto();
        var detachedBefore = detached.toDto();

        denied(() -> api.setProperty(PROPERTY, "next"));
        denied(() -> api.setState(STATE, true));
        denied(NativeTokenDeltas::requireCompleted);
        check(token.toDto().equals(before) && sink.attempts == 0, "No scope means no attached mutation");

        var changes = new ChangeCapture(target, token);
        var bus = new MapToolEventBus().getMainEventBus();
        bus.register(changes);
        active.captureConnected = true; // no connection opens; only the encoder's state gate is simulated
        try {
            for (Runnable invalid : List.<Runnable>of(
                    () -> scope(encoder, target, token, "next", () -> api.setProperty(PROPERTY, "next")),
                    () -> scope(active, current, token, "next", () -> api.setProperty(PROPERTY, "next")),
                    () -> scope(active, target, detached, "next", () -> new JSAPIToken(detached).setProperty(PROPERTY, "next")),
                    () -> scope(active, target, token, "next", () -> new JSAPIToken(other).setProperty(PROPERTY, "next")),
                    () -> scope(active, target, token, "next", () -> new JSAPIToken(Token.fromDto(before)).setProperty(PROPERTY, "next")),
                    () -> scope(active, target, token, "next", () -> api.setProperty("wrong", "next")),
                    () -> scope(active, target, token, "next", () -> api.setProperty(PROPERTY, "wrong")),
                    () -> scope(active, target, token, "next", () -> api.setState(STATE, true)),
                    () -> scope(active, target, token, "next", () -> NativeTokenDeltas.apply(token, Token.Update.setProperty, PROPERTY, true)),
                    () -> NativeTokenDeltas.run(active, target, token, Token.Update.setState, STATE, true,
                            () -> NativeTokenDeltas.apply(token, Token.Update.setState, STATE, "true")),
                    () -> scope(active, target, token, "next", () -> {}),
                    () -> scope(active, target, token, "next", () -> {
                        denied(NativeTokenDeltas::requireCompleted);
                        denied(() -> api.setProperty(PROPERTY, "next"));
                    }),
                    () -> scope(active, target, token, "next", () -> {
                        denied(() -> api.setProperty(PROPERTY, "wrong"));
                        denied(() -> api.setProperty(PROPERTY, "next"));
                    }),
                    () -> scope(active, target, token, "next", () -> {
                        denied(() -> scope(active, target, token, "next", () -> api.setProperty(PROPERTY, "next")));
                        denied(() -> api.setProperty(PROPERTY, "next"));
                    }),
                    () -> scope(active, target, token, "next", () -> offThread(() -> api.setProperty(PROPERTY, "next"))))) {
                denied(invalid);
                check(token.toDto().equals(before) && other.toDto().equals(otherBefore)
                                && detached.toDto().equals(detachedBefore) && sink.attempts == 0 && changes.count == 0,
                        "Rejected scope preserves all tokens and emits no delta or model event");
            }

            var duplicate = Token.fromDto(before);
            current.putToken(duplicate);
            denied(() -> scope(active, target, token, "next", () -> api.setProperty(PROPERTY, "next")));
            current.removeToken(duplicate.getId());

            token.removeOwner(PLAYER);
            check(!token.isOwner(PLAYER), "Native setter ownership denied");
            denied(() -> scope(active, target, token, "next", () -> api.setProperty(PROPERTY, "next")));
            token.addOwner(PLAYER);

            denied(() -> scope(active, target, token, "next", () -> {
                token.setProperty(PROPERTY, "intervening local value");
                api.setProperty(PROPERTY, "next");
            }));
            check(token.getProperty(PROPERTY).equals("intervening local value"), "Stale prior value preserved");
            token.setProperty(PROPERTY, "prior");

            denied(() -> scope(active, target, token, "next", () -> {
                StageOne.campaignReceived();
                api.setProperty(PROPERTY, "next");
            }));
            denied(() -> scope(active, target, token, "next", () -> {
                target.removeToken(token.getId());
                api.setProperty(PROPERTY, "next");
            }));
            target.putToken(token);
            denied(() -> scope(active, target, token, "next", () -> {
                active.setCampaign(new Campaign());
                api.setProperty(PROPERTY, "next");
            }));
            active.setCampaign(campaign);
            check(token.toDto().equals(before) && sink.attempts == 0 && changes.count == 0,
                    "Ambiguous, replaced and detached targets emit no approved-effect event or frame");

            var propertyExpected = before.toBuilder().putProperties(PROPERTY, "next").build();
            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("next"), false,
                    () -> scope(active, target, token, "next", () -> {
                        api.setProperty(PROPERTY, "next");
                        NativeTokenDeltas.requireCompleted();
                    }),
                    () -> check(token.toDto().equals(propertyExpected) && changes.count == 1,
                            "One exact local property event occurs before explicit-map encoding"));
            check(token.toDto().equals(propertyExpected) && changes.count == 1,
                    "Exact property effect and unrelated state preservation");

            var stateExpected = propertyExpected.toBuilder().putState(STATE,
                    TokenDto.State.newBuilder().setBoolValue(true).build()).build();
            capture(sink, target, token, Token.Update.setState, STATE, bool(true), false,
                    () -> NativeTokenDeltas.run(active, target, token, Token.Update.setState, STATE, true,
                            () -> api.setState(STATE, true)),
                    () -> check(token.toDto().equals(stateExpected) && changes.count == 2,
                            "One exact local state event before explicit-map encoding"));
            capture(sink, target, token, Token.Update.setState, STATE, bool(false), false,
                    () -> NativeTokenDeltas.run(active, target, token, Token.Update.setState, STATE, false,
                            () -> api.setState(STATE, false)),
                    () -> check(token.toDto().equals(propertyExpected) && changes.count == 3,
                            "Native false removes the marker before explicit-map encoding"));

            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("once"), false,
                    () -> denied(() -> scope(active, target, token, "once", () -> {
                        api.setProperty(PROPERTY, "once");
                        NativeTokenDeltas.requireCompleted();
                        denied(() -> api.setProperty(PROPERTY, "once"));
                        denied(NativeTokenDeltas::requireCompleted);
                    })), () -> check(changes.count == 4, "First approved change only"));
            check(token.getProperty(PROPERTY).equals("once") && changes.count == 4,
                    "Duplicate effect cannot succeed or emit a second change");

            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("reentrant"), false,
                    () -> denied(() -> scope(active, target, token, "reentrant", () -> api.setProperty(PROPERTY, "reentrant"))),
                    () -> denied(() -> api.setProperty(PROPERTY, "reentrant")));
            check(token.getProperty(PROPERTY).equals("reentrant") && changes.count == 5,
                    "Reentrant effect cannot succeed or emit a second change");

            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("partial"), true,
                    () -> denied(() -> scope(active, target, token, "partial", () -> {
                        denied(() -> api.setProperty(PROPERTY, "partial"));
                        denied(() -> api.setProperty(PROPERTY, "partial"));
                    })), () -> check(changes.count == 6, "One change precedes failed transport"));
            check(token.getProperty(PROPERTY).equals("partial") && changes.count == 6 && sink.attempts == 6,
                    "Failure after capture entry leaves an uncertain local effect with no retry");
            changes.onChange = () -> denied(() -> api.setProperty(PROPERTY, "listener"));
            try {
                denied(() -> scope(active, target, token, "listener", () -> api.setProperty(PROPERTY, "listener")));
            } finally {
                changes.onChange = null;
            }
            check(token.getProperty(PROPERTY).equals("listener") && changes.count == 7 && sink.attempts == 6,
                    "Reentrant model listener poisons scope before send, preserving the single local effect");
            capture(sink, target, token, Token.Update.setProperty, PROPERTY, string("wrong thread"), false,
                    () -> denied(() -> scope(active, target, token, "wrong thread", () -> {
                        api.setProperty(PROPERTY, "wrong thread");
                        offThread(NativeTokenDeltas::requireCompleted);
                        denied(NativeTokenDeltas::requireCompleted);
                    })), () -> check(changes.count == 8, "One approved change before off-thread completion check"));
            denied(() -> api.setProperty(PROPERTY, "after failed scope"));
            check(other.toDto().equals(otherBefore) && detached.toDto().equals(detachedBefore)
                            && NativeContext.currentZone() == current,
                    "Explicit noncurrent map updates preserve other map, detached token and selection");
        } finally {
            active.captureConnected = false;
            bus.unregister(changes);
        }
    }

    private static void scope(MapToolClient client, Zone zone, Token token, String value, Runnable callback) {
        NativeTokenDeltas.run(client, zone, token, Token.Update.setProperty, PROPERTY, value, callback);
    }

    private static void orderedDeltas(DisposableClient active, DisposableClient encoder, CaptureConnection sink) {
        var campaign = new Campaign();
        var current = zone("Synthetic encounter");
        var otherMap = zone("Synthetic master map");
        var thirdMap = zone("Synthetic copy map");
        var actor = token("Synthetic actor");
        var master = token("Synthetic master");
        var copy = token("Synthetic copy");
        var decoy = token("Synthetic unaffected actor");
        actor.setProperty(PROPERTY, "0");
        copy.setState(STATE, true);
        current.putToken(actor);
        otherMap.putToken(master);
        thirdMap.putToken(copy);
        thirdMap.putToken(decoy);
        campaign.putZone(current);
        campaign.putZone(otherMap);
        campaign.putZone(thirdMap);
        active.setCampaign(campaign);
        StageOne.campaignReceived();
        NativeAdapter.selection.reconcile(active);
        NativeContext.switchMap(current);
        var actorChanges = new ChangeCapture(current, actor);
        var masterChanges = new ChangeCapture(otherMap, master);
        var copyChanges = new ChangeCapture(thirdMap, copy);
        var decoyChanges = new ChangeCapture(thirdMap, decoy);
        var bus = new MapToolEventBus().getMainEventBus();
        bus.register(actorChanges);
        bus.register(masterChanges);
        bus.register(copyChanges);
        bus.register(decoyChanges);
        active.captureConnected = true;
        try {
            var api = new JSAPIToken(actor);
            var masterApi = new JSAPIToken(master);
            var copyApi = new JSAPIToken(copy);
            var before = List.of(current.toDto(), otherMap.toDto(), thirdMap.toDto());
            var actorBefore = actor.toDto();
            var masterBefore = master.toDto();
            var copyBefore = copy.toDto();
            var decoyBefore = decoy.toDto();
            var steps = List.of(
                    effect(current, actor, Token.Update.setProperty, PROPERTY, "3"),
                    effect(current, actor, Token.Update.setState, STATE, true),
                    effect(otherMap, master, Token.Update.setProperty, PROPERTY, "3"),
                    effect(thirdMap, copy, Token.Update.setState, STATE, false));
            int previous = sink.attempts;

            // Reject a bad future target/value before the first effect, even if the
            // first effect itself was valid. Property aliases are native duplicates.
            denied(() -> NativeTokenDeltas.run(active, List.of(steps.getFirst(),
                    new NativeTokenDeltas.Effect(otherMap, master, Token.Update.setProperty, PROPERTY,
                            "stale", "3")), () -> api.setProperty(PROPERTY, "3")));
            denied(() -> NativeTokenDeltas.run(active, List.of(steps.getFirst(),
                    effect(thirdMap, Token.fromDto(copyBefore), Token.Update.setState, STATE, false)),
                    () -> api.setProperty(PROPERTY, "3")));
            denied(() -> NativeTokenDeltas.run(active, List.of(steps.getFirst(), steps.getFirst()),
                    () -> api.setProperty(PROPERTY, "3")));
            denied(() -> NativeTokenDeltas.run(active, List.of(steps.getFirst(),
                    effect(current, actor, Token.Update.setProperty, PROPERTY.toUpperCase(Locale.ROOT), "3")),
                    () -> api.setProperty(PROPERTY, "3")));
            denied(() -> NativeTokenDeltas.run(encoder, steps, () -> api.setProperty(PROPERTY, "3")));
            denied(() -> NativeTokenDeltas.run(active, steps, () -> {
                denied(() -> masterApi.setProperty(PROPERTY, "3"));
                denied(() -> api.setProperty(PROPERTY, "3"));
            }));
            denied(() -> NativeTokenDeltas.run(active, steps, () -> {
                denied(() -> api.setProperty(PROPERTY, "unexpected"));
                denied(() -> api.setProperty(PROPERTY, "3"));
            }));
            denied(() -> NativeTokenDeltas.run(active, steps, () -> {}));
            var cancelled = new NativeTokenDeltas.Evidence();
            cancelled.cancel();
            denied(() -> NativeTokenDeltas.run(active, steps, cancelled, () -> api.setProperty(PROPERTY, "3")));
            check(cancelled.progress().equals(new NativeTokenDeltas.Progress(4, 0, 0, 0, 0, 0, true, true)),
                    "Pre-dispatch cancellation captured");
            check(sink.attempts == previous && before.equals(List.of(current.toDto(), otherMap.toDto(), thirdMap.toDto())),
                    "Invalid ordered approvals preserve complete map DTOs");
            check(actorChanges.count == 0 && masterChanges.count == 0
                            && copyChanges.count == 0 && decoyChanges.count == 0,
                    "No native model effect when an ordered approval is rejected before dispatch");

            // One bounded series spans two fields on one token and two other maps.
            // Capture and compare all exact native frames in order.
            var evidence = new NativeTokenDeltas.Evidence();
            NativeTokenDeltas.run(active, steps, evidence, () -> {
                captureStep(sink, steps.get(0), false, () -> api.setProperty(PROPERTY, 3),
                        () -> check(evidence.progress().equals(new NativeTokenDeltas.Progress(4, 1, 1, 1, 0, 0, false, false)),
                                "Local typed effect verified before transport returns"));
                captureStep(sink, steps.get(1), false, () -> api.setState(STATE, true), null);
                captureStep(sink, steps.get(2), false, () -> masterApi.setProperty(PROPERTY, "3"), null);
                captureStep(sink, steps.get(3), false, () -> copyApi.setState(STATE, false), null);
                NativeTokenDeltas.requireCompleted();
            });
            check(evidence.progress().equals(new NativeTokenDeltas.Progress(4, 4, 4, 4, 4, 4, false, false))
                            && sink.attempts == previous + 4
                            && actorChanges.count == 2 && masterChanges.count == 1
                            && copyChanges.count == 1 && decoyChanges.count == 0,
                    "All exact deltas completed locally in order");
            denied(() -> NativeTokenDeltas.run(active, steps, evidence, () -> {}));
            check(actor.toDto().equals(actorBefore.toBuilder().putProperties(PROPERTY, "3")
                            .putState(STATE, TokenDto.State.newBuilder().setBoolValue(true).build()).build())
                            && master.toDto().equals(masterBefore.toBuilder().putProperties(PROPERTY, "3").build())
                            && copy.toDto().equals(copyBefore.toBuilder().removeState(STATE).build())
                            && decoy.toDto().equals(decoyBefore) && NativeContext.currentZone() == current,
                    "Native typed effects preserve unrelated fields, decoy and selection");

            // A changed spelling of an existing property retains native
            // case-insensitive lookup and follows native map serialization.
            var upper = PROPERTY.toUpperCase(Locale.ROOT);
            var alias = effect(otherMap, master, Token.Update.setProperty, upper, "alias");
            NativeTokenDeltas.run(active, List.of(alias),
                    () -> captureStep(sink, alias, false, () -> masterApi.setProperty(upper, "alias"), null));
            check("alias".equals(master.getProperty(PROPERTY)), "Native property alias applied");

            // A caught failure after the second send's entry retires the entire
            // series. The first local completion and second attempted send are
            // distinguishable. The third write can never be retried in this scope.
            var partial = List.of(
                    effect(current, actor, Token.Update.setProperty, PROPERTY, "4"),
                    effect(otherMap, master, Token.Update.setProperty, PROPERTY, "4"),
                    effect(thirdMap, copy, Token.Update.setState, STATE, true));
            var partialEvidence = new NativeTokenDeltas.Evidence();
            previous = sink.attempts;
            denied(() -> NativeTokenDeltas.run(active, partial, partialEvidence, () -> {
                captureStep(sink, partial.get(0), false, () -> api.setProperty(PROPERTY, "4"), null);
                captureStep(sink, partial.get(1), true, () -> denied(() -> masterApi.setProperty(PROPERTY, "4")), null);
                denied(() -> masterApi.setProperty(PROPERTY, "4"));
                denied(() -> copyApi.setState(STATE, true));
                denied(NativeTokenDeltas::requireCompleted);
            }));
            check(partialEvidence.progress().equals(new NativeTokenDeltas.Progress(3, 2, 2, 2, 1, 1, true, false))
                            && sink.attempts == previous + 2
                            && "4".equals(actor.getProperty(PROPERTY)) && "4".equals(master.getProperty(PROPERTY))
                            && copy.getState(STATE) == null,
                    "Partial send preserves first and uncertain local effects without sending any later effect");

            // Cancellation before completion does not imply the attempted send was
            // reversed. The remaining scope cannot run when cancellation is caught.
            var cancelSteps = List.of(
                    effect(current, actor, Token.Update.setProperty, PROPERTY, "5"),
                    effect(thirdMap, copy, Token.Update.setState, STATE, true));
            var cancelDuringSend = new NativeTokenDeltas.Evidence();
            previous = sink.attempts;
            denied(() -> NativeTokenDeltas.run(active, cancelSteps, cancelDuringSend, () -> {
                captureStep(sink, cancelSteps.getFirst(), false, () -> denied(() -> api.setProperty(PROPERTY, "5")),
                        cancelDuringSend::cancel);
                denied(() -> copyApi.setState(STATE, true));
            }));
            check(cancelDuringSend.progress().equals(new NativeTokenDeltas.Progress(2, 1, 1, 1, 1, 0, true, true))
                            && sink.attempts == previous + 1
                            && "5".equals(actor.getProperty(PROPERTY)) && copy.getState(STATE) == null,
                    "Cancellation after send entry leaves its outcome uncertain and blocks later targets");

            // Check a future target's complete state after the first local send.
            // An unrelated change on that target must stop the series, even though
            // neither of its planned fields changed.
            var changedSteps = List.of(
                    effect(current, actor, Token.Update.setProperty, PROPERTY, "6"),
                    effect(otherMap, master, Token.Update.setProperty, PROPERTY, "6"));
            var changedEvidence = new NativeTokenDeltas.Evidence();
            previous = sink.attempts;
            denied(() -> NativeTokenDeltas.run(active, changedSteps, changedEvidence, () -> {
                captureStep(sink, changedSteps.getFirst(), false, () -> denied(() -> api.setProperty(PROPERTY, "6")),
                        () -> master.setProperty("unchanged", "concurrent"));
                denied(() -> masterApi.setProperty(PROPERTY, "6"));
            }));
            check(changedEvidence.progress().equals(new NativeTokenDeltas.Progress(2, 1, 1, 1, 1, 0, true, false))
                            && sink.attempts == previous + 1
                            && "concurrent".equals(master.getProperty("unchanged"))
                            && "4".equals(master.getProperty(PROPERTY)) && decoy.toDto().equals(decoyBefore),
                    "Changed future-target DTO prevents continuation and preserves observed state");

            var missingSteps = List.of(
                    effect(current, actor, Token.Update.setProperty, PROPERTY, "7"),
                    effect(thirdMap, copy, Token.Update.setState, STATE, true));
            var missing = new NativeTokenDeltas.Evidence();
            previous = sink.attempts;
            denied(() -> NativeTokenDeltas.run(active, missingSteps, missing,
                    () -> captureStep(sink, missingSteps.getFirst(), false, () -> api.setProperty(PROPERTY, "7"), null)));
            check(missing.progress().equals(new NativeTokenDeltas.Progress(2, 1, 1, 1, 1, 1, true, false))
                            && sink.attempts == previous + 1 && copy.getState(STATE) == null,
                    "Normal callback return with missing suffix cannot complete its approval");

            // The future token's original object attachment is required, even if
            // a replacement has the same GUID and planned state value.
            var replacedSteps = List.of(
                    effect(current, actor, Token.Update.setProperty, PROPERTY, "8"),
                    effect(thirdMap, copy, Token.Update.setState, STATE, true));
            var replacedEvidence = new NativeTokenDeltas.Evidence();
            var replacement = Token.fromDto(copy.toDto());
            check(replacement.getId().equals(copy.getId()) && replacement.getState(STATE) == null,
                    "Replacement has the approved target's GUID and prior state");
            previous = sink.attempts;
            denied(() -> NativeTokenDeltas.run(active, replacedSteps, replacedEvidence, () -> {
                captureStep(sink, replacedSteps.getFirst(), false, () -> denied(() -> api.setProperty(PROPERTY, "8")),
                        () -> {
                            thirdMap.removeToken(copy.getId());
                            thirdMap.putToken(replacement);
                        });
                denied(() -> new JSAPIToken(replacement).setState(STATE, true));
            }));
            check(replacedEvidence.progress().equals(new NativeTokenDeltas.Progress(2, 1, 1, 1, 1, 0, true, false))
                            && sink.attempts == previous + 1 && replacement.getState(STATE) == null,
                    "Stale future object attachment prevents continuation after partial delivery");
        } finally {
            active.captureConnected = false;
            bus.unregister(actorChanges);
            bus.unregister(masterChanges);
            bus.unregister(copyChanges);
            bus.unregister(decoyChanges);
        }
    }

    private static NativeTokenDeltas.Effect effect(Zone zone, Token token, Token.Update update,
                                                   String name, Object expected) {
        Object prior = update == Token.Update.setProperty ? token.getProperty(name) : token.getState(name);
        return new NativeTokenDeltas.Effect(zone, token, update, name, prior, expected);
    }

    private static void captureStep(CaptureConnection sink, NativeTokenDeltas.Effect effect, boolean fail,
                                    Runnable operation, Runnable onSend) {
        var value = effect.expected() instanceof String text ? string(text) : bool((Boolean) effect.expected());
        capture(sink, effect.zone(), effect.token(), effect.update(), effect.name(), value, fail, operation, onSend);
    }

    private static void offThread(Runnable operation) {
        var failure = new AtomicReference<Throwable>();
        var thread = Thread.ofVirtual().start(() -> {
            try { operation.run(); } catch (Throwable denied) { failure.set(denied); }
        });
        try { thread.join(2000); } catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        check(!thread.isAlive() && failure.get() instanceof IllegalStateException, "Off-EDT attempt denied");
    }

    private static void denied(Runnable operation) {
        try { operation.run(); } catch (IllegalStateException expected) { return; }
        throw new AssertionError("Expected token delta denial");
    }

    private static final class ChangeCapture {
        final Zone zone;
        final Token token;
        int count;
        Runnable onChange;

        ChangeCapture(Zone zone, Token token) {
            this.zone = zone;
            this.token = token;
        }

        @Subscribe public void tokenChanged(TokensChanged event) {
            if (event.zone() == zone && event.tokens().size() == 1 && event.tokens().getFirst() == token) {
                count++;
                if (onChange != null) onChange.run();
            }
        }
    }

    private static void rendererFailure(Runnable operation) {
        try {
            operation.run();
        } catch (NullPointerException expected) {
            var frames = Arrays.asList(expected.getStackTrace());
            check(frames.stream().anyMatch(frame -> frame.getClassName().equals(Token.class.getName())
                            && frame.getMethodName().equals("getZoneRenderer"))
                    && frames.stream().anyMatch(frame -> frame.getClassName().equals(ServerCommandClientImpl.class.getName())
                            && frame.getMethodName().equals("updateTokenProperty")),
                    "Native renderer-dependent sender caused failure");
            return;
        }
        throw new AssertionError("Expected renderer-dependent setter failure");
    }

    private static TokenPropertyValueDto string(String text) {
        return TokenPropertyValueDto.newBuilder().setStringValue(text).build();
    }

    private static TokenPropertyValueDto bool(boolean value) {
        return TokenPropertyValueDto.newBuilder().setBoolValue(value).build();
    }

    private static void capture(CaptureConnection sink, Zone zone, Token token, Token.Update update,
                                String name, TokenPropertyValueDto value, boolean fail, Runnable operation, Runnable onSend) {
        var frame = Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                .setZoneGuid(zone.getId().toString()).setTokenGuid(token.getId().toString())
                .setProperty(TokenUpdateDto.valueOf(update.name())).addValues(string(name)).addValues(value)).build();
        check(sink.expected == null, "No pending guarded frame");
        int previous = sink.attempts;
        sink.expected = frame.toByteArray();
        sink.failAfterEntry = fail;
        sink.onSend = onSend;
        try {
            operation.run();
            check(sink.expected == null && sink.attempts == previous + 1, "Exactly one matching guarded native frame");
        } finally {
            sink.expected = null;
            sink.failAfterEntry = false;
            sink.onSend = null;
        }
    }

    private static void send(DisposableClient encoder, CaptureConnection sink, GUID mapId, GUID tokenId,
                             Token.Update update, List<TokenPropertyValueDto> values) {
        var expected = Message.newBuilder().setUpdateTokenPropertyMsg(UpdateTokenPropertyMsg.newBuilder()
                .setZoneGuid(mapId.toString()).setTokenGuid(tokenId.toString())
                .setProperty(TokenUpdateDto.valueOf(update.name())).addAllValues(values)).build();
        check(sink.expected == null, "No pending native frame");
        int previous = sink.attempts;
        sink.expected = expected.toByteArray();
        try {
            // This unstarted encoder alone reports Connected while one exact capture is armed.
            ((ServerCommandClientImpl) encoder.getServerCommand()).updateTokenProperty(mapId, tokenId, update, values);
            check(sink.expected == null && sink.attempts == previous + 1, "Exactly one matching typed native frame");
        } finally {
            sink.expected = null;
        }
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    private static final class DisposableClient extends MapToolClient implements NativeTokenDeltas.Fixture {
        private final CaptureConnection sink;
        private final boolean encoder;
        private boolean captureConnected;

        DisposableClient(String name, CaptureConnection sink, boolean encoder) throws java.security.GeneralSecurityException {
            super(new LocalPlayer(name, "fixture"), sink);
            this.sink = sink;
            this.encoder = encoder;
        }

        @Override public State getState() {
            return captureConnected || encoder && sink.expected != null ? State.Connected : super.getState();
        }

        @Override public void start() { throw new AssertionError("The disposable client cannot start"); }
    }

    private static final class CaptureConnection implements Connection {
        private byte[] expected;
        private int attempts;
        private boolean failAfterEntry;
        private Runnable onSend;

        @Override public void sendMessage(Object channel, byte[] bytes) {
            attempts++;
            check(EventQueue.isDispatchThread() && expected != null && channel == null
                    && Arrays.equals(expected, bytes), "Unexpected or mismatched native frame");
            expected = null;
            if (onSend != null) onSend.run();
            if (failAfterEntry) throw new IllegalStateException("Synthetic transport rejected after entry");
        }

        @Override public void open() { throw new AssertionError("Capture connection cannot open"); }
        @Override public void close() {}
        @Override public boolean isAlive() { return false; }
        @Override public String getId() { return "synthetic-token-delta-sink"; }
        @Override public String getError() { return null; }
        @Override public void addMessageHandler(MessageHandler handler) {}
        @Override public void removeMessageHandler(MessageHandler handler) {}
        @Override public void addDisconnectHandler(DisconnectHandler handler) {}
        @Override public void removeDisconnectHandler(DisconnectHandler handler) {}
        @Override public void addActivityListener(ActivityListener listener) {}
        @Override public void removeActivityListener(ActivityListener listener) {}
    }
}
