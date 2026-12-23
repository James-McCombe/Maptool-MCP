// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.rptools.CaseInsensitiveHashMap;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ServerCommandClientImpl;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;

/** Default-deny boundary for the JS token setters in the headless adapter. */
public final class NativeTokenDeltas {
    private static final int MAX_EFFECTS = 128;
    private static volatile Scope active;

    private NativeTokenDeltas() {}

    // Implemented only by isolated synthetic clients and the socket-free pursuit fixture.
    interface Fixture {}

    // The isolated rehearsals grant a scope covering an exact, bounded series
    // of calls on the EDT. There is no production execution entry point.
    record Effect(Zone zone, Token token, Token.Update update, String name, Object prior, Object expected) {
        Effect {
            if (zone == null || token == null || name == null || name.isBlank()
                    || !(update == Token.Update.setProperty && expected instanceof String
                    || update == Token.Update.setState && expected instanceof Boolean))
                throw new IllegalArgumentException("Invalid exact token delta effect");
        }

        Object readValue() {
            return update == Token.Update.setProperty ? token.getProperty(name) : token.getState(name);
        }

        Object appliedValue() {
            // Native Boolean false removes the state, rather than storing false.
            return update == Token.Update.setState && Boolean.FALSE.equals(expected) ? null : expected;
        }
    }

    // These bounded counters describe progress in this scope, never server acknowledgement.
    record Progress(int expected, int started, int localApplied, int sendAttempted,
                    int sendReturned, int completed, boolean failed, boolean cancelled) {}

    static final class Evidence {
        private boolean used;
        private boolean retired;
        private volatile int expected;
        private volatile int started;
        private volatile int localApplied;
        private volatile int sendAttempted;
        private volatile int sendReturned;
        private volatile int completed;
        private volatile boolean failed;
        private volatile boolean cancelled;

        Progress progress() {
            return new Progress(expected, started, localApplied, sendAttempted,
                    sendReturned, completed, failed, cancelled);
        }

        synchronized void cancel() {
            if (!retired) cancelled = true;
        }

        private synchronized void begin(int count) {
            if (used) throw new IllegalStateException("Token delta evidence has already been used");
            used = true;
            expected = count;
        }

        private synchronized void finish() {
            if (failed || cancelled) throw new IllegalStateException("Token delta scope failed or was cancelled");
            retired = true;
        }

        private synchronized void retire() {
            retired = true;
        }
    }

    static void run(MapToolClient client, Zone zone, Token token, Token.Update update,
                    String name, Object expected, Runnable callback) {
        rejectNestedScope();
        requireModelThread();
        if (token == null || name == null || name.isBlank())
            throw new IllegalArgumentException("Invalid exact token delta effect");
        var prior = update == Token.Update.setProperty ? token.getProperty(name) : token.getState(name);
        run(client, List.of(new Effect(zone, token, update, name, prior, expected)), callback);
    }

    static void run(MapToolClient client, List<Effect> effects, Runnable callback) {
        run(client, effects, new Evidence(), callback);
    }

    static void run(MapToolClient client, List<Effect> effects, Evidence evidence, Runnable callback) {
        rejectNestedScope();
        requireModelThread();
        if (effects == null || evidence == null || callback == null)
            throw new IllegalArgumentException("Invalid exact token delta series");
        var approved = List.copyOf(effects);
        if (approved.isEmpty() || approved.size() > MAX_EFFECTS)
            throw new IllegalArgumentException("Invalid exact token delta series");
        evidence.begin(approved.size());
        try {
            var scope = new Scope(client, approved, evidence);
            scope.requireCurrent();
            scope.requireModel(0);
            active = scope;
            callback.run();
            requireCompleted();
            evidence.finish();
        } catch (RuntimeException | Error failure) {
            evidence.failed = true;
            throw failure;
        } finally {
            active = null;
            evidence.retire();
        }
    }

    private static void rejectNestedScope() {
        var existing = active;
        if (existing != null) {
            existing.evidence.failed = true;
            throw new IllegalStateException("Nested token delta scope");
        }
    }

    private static void requireModelThread() {
        if (!NativeContext.headless() || !EventQueue.isDispatchThread())
            throw new IllegalStateException("Token delta scope requires the headless model thread");
    }

    // Dependent fixture commands must check this before their own native send,
    // even if the setter's exception was caught inside the callback.
    static void requireCompleted() {
        var scope = active;
        if (scope == null) throw new IllegalStateException("Token delta scope is not active");
        try {
            scope.requireCurrent();
            if (scope.evidence.completed != scope.effects.size() || scope.inProgress)
                throw new IllegalStateException("Token delta scope did not complete all approved effects");
            scope.requireModel(scope.evidence.completed);
            scope.requireCurrent();
        } catch (RuntimeException | Error failure) {
            scope.evidence.failed = true;
            throw failure;
        }
    }

    /** Called only after native JS trust/ownership checks, before any local mutation. */
    public static void apply(Token token, Token.Update update, String name, Object value) {
        var scope = active;
        if (scope == null) throw new IllegalStateException("Token delta is not authorized");
        try {
            scope.requireCurrent();
            var evidence = scope.evidence;
            int index = evidence.completed;
            if (scope.inProgress || index >= scope.effects.size())
                throw new IllegalStateException("No further token delta is authorized");
            var effect = scope.effects.get(index);
            if (effect.token != token || effect.update != update || !effect.name.equals(name)
                    || !effect.expected.equals(value))
                throw new IllegalStateException("Token delta does not match its next approved effect");
            scope.requireModel(index);
            var target = scope.targets.get(effect.token.getId());
            var after = target.after(effect);

            // Burn the authorization before the model event or sender can reenter.
            scope.inProgress = true;
            evidence.started++;
            var nameDto = TokenPropertyValueDto.newBuilder().setStringValue(name).build();
            var valueDto = TokenPropertyValueDto.newBuilder();
            if (update == Token.Update.setProperty) valueDto.setStringValue((String) value);
            else valueDto.setBoolValue((Boolean) value);
            var values = List.of(nameDto, valueDto.build());

            // Use the native local update (including its single model event), then
            // encode one explicitly addressed delta, avoiding renderer lookup.
            scope.requireCurrent();
            token.updateProperty(target.zone, update, values);
            target.expected = after;
            scope.requireCurrent();
            scope.requireModel(index + 1);
            evidence.localApplied++;
            scope.requireCurrent();
            evidence.sendAttempted++;
            scope.sender.updateTokenProperty(target.mapId, target.tokenId, update, values);
            evidence.sendReturned++;
            scope.requireCurrent();
            scope.requireModel(index + 1);
            scope.requireCurrent();
            evidence.completed++;
            scope.inProgress = false;
        } catch (RuntimeException | Error failure) {
            // Even if the callback catches the exception, its scope cannot succeed
            // or retry. A local change or transport attempt may already have occurred.
            scope.evidence.failed = true;
            throw failure;
        }
    }

    private static final class Scope {
        final MapToolClient client;
        final ServerCommand commands;
        final ServerCommandClientImpl sender;
        final String mode;
        final long generation;
        final Campaign campaign;
        final List<Effect> effects;
        final Evidence evidence;
        final Map<GUID, Target> targets = new LinkedHashMap<>();
        boolean inProgress;

        Scope(MapToolClient client, List<Effect> effects, Evidence evidence) {
            if (!(client instanceof Fixture))
                throw new IllegalArgumentException("Invalid exact token delta scope");
            this.client = client;
            this.mode = System.getProperty("isolated.mode", "");
            this.commands = client.getServerCommand();
            if (client instanceof NativeFixtureClient.Pursuit pursuit) {
                if (!validPursuitState(pursuit))
                    throw new IllegalStateException("Offline pursuit token delta sender is not authorized");
                this.sender = pursuit.deltaSender();
            } else if (commands instanceof ServerCommandClientImpl typed) {
                this.sender = typed;
            } else {
                throw new IllegalArgumentException("Invalid exact token delta sender");
            }
            if (commands == null || sender == null)
                throw new IllegalStateException("Token delta sender unavailable");
            this.generation = StageOne.campaignGeneration();
            this.campaign = client.getCampaign();
            this.effects = effects;
            this.evidence = evidence;
            for (var effect : effects) {
                var target = targets.computeIfAbsent(effect.token.getId(),
                        id -> new Target(effect.zone, effect.token));
                if (target.zone != effect.zone || target.token != effect.token)
                    throw new IllegalStateException("Token delta series contains ambiguous targets");
                target.add(effect);
            }
        }

        void requireCurrent() {
            if (evidence.failed || evidence.cancelled || Thread.currentThread().isInterrupted()
                    || !EventQueue.isDispatchThread() || !NativeContext.headless() || MapTool.getClient() != client
                    || !StageOne.passiveRuntimeReady() || StageOne.failure.get() != null
                    || StageOne.stopping.getCount() == 0 || NativeEvents.synchronizing()
                    || !mode.equals(System.getProperty("isolated.mode", ""))
                    || !(mode.equals("offline") && !client.getConnection().isAlive()
                    || mode.equals("client") && client.getConnection().isAlive())
                    || generation <= 0 || StageOne.campaignGeneration() != generation
                    || campaign == null || MapTool.getCampaign() != campaign || client.getCampaign() != campaign
                    || MapTool.serverCommand() != commands || client.getServerCommand() != commands
                    || !validClientState())
                throw new IllegalStateException("Token delta client or scope is stale, failed or cancelled");
            for (var target : targets.values()) target.requireAttached(campaign);
        }

        private boolean validClientState() {
            // The sealed offline pursuit client captures commands without starting
            // a connection. The other fixture clients retain their existing gate.
            if (client instanceof NativeFixtureClient.Pursuit pursuit)
                return validPursuitState(pursuit) && pursuit.deltaSender() == sender;
            return client.getState() == MapToolClient.State.Connected;
        }

        private boolean validPursuitState(NativeFixtureClient.Pursuit pursuit) {
            return mode.equals("offline") && !pursuit.getConnection().isAlive()
                    && "pf2e-pursuit".equals(System.getProperty("isolated.fixture.profile"))
                    && pursuit.getState() == MapToolClient.State.New;
        }

        void requireModel(int applied) {
            for (var target : targets.values()) {
                if (!target.expected.equals(target.token.toDto()))
                    throw new IllegalStateException("Token delta target changed outside its approved effect");
            }
            for (int i = 0; i < effects.size(); i++) {
                var effect = effects.get(i);
                var value = i < applied ? effect.appliedValue() : effect.prior;
                if (!Objects.equals(value, effect.readValue()))
                    throw new IllegalStateException("Token delta value changed outside its approved effect");
            }
        }
    }

    private static final class Target {
        final Zone zone;
        final GUID mapId;
        final Token token;
        final GUID tokenId;
        // Native token properties are case-insensitive; states are case-sensitive.
        final CaseInsensitiveHashMap<Boolean> properties = new CaseInsensitiveHashMap<>();
        final Set<String> states = new HashSet<>();
        TokenDto expected;

        Target(Zone zone, Token token) {
            this.zone = zone;
            this.mapId = zone.getId();
            this.token = token;
            this.tokenId = token.getId();
            this.expected = token.toDto();
        }

        void add(Effect effect) {
            boolean added = effect.update == Token.Update.setProperty
                    ? properties.put(effect.name, Boolean.TRUE) == null : states.add(effect.name);
            if (!added)
                throw new IllegalStateException("Duplicate token delta field in approved series");
        }

        void requireAttached(Campaign campaign) {
            if (mapId == null || tokenId == null || !mapId.equals(zone.getId()) || !tokenId.equals(token.getId())
                    || campaign.getZone(mapId) != zone || zone.getToken(tokenId) != token
                    || campaign.getZones().stream().anyMatch(other -> other != zone && other.getToken(tokenId) != null))
                throw new IllegalStateException("Token delta target or client is stale, detached or ambiguous");
        }

        TokenDto after(Effect effect) {
            var dto = expected.toBuilder();
            if (effect.update == Token.Update.setProperty) {
                // Use the native property map's key casing and replacement behavior
                // while projecting the DTO without mutating the live token.
                var values = new CaseInsensitiveHashMap<String>();
                expected.getPropertiesMap().forEach(values::put);
                values.put(effect.name, (String) effect.expected);
                dto.clearProperties();
                values.forEach(dto::putProperties);
            } else if (Boolean.TRUE.equals(effect.expected)) {
                dto.putState(effect.name, TokenDto.State.newBuilder().setBoolValue(true).build());
            } else {
                dto.removeState(effect.name);
            }
            return dto.build();
        }
    }
}
