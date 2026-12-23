// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.List;
import java.util.Objects;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ServerCommandClientImpl;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.proto.TokenPropertyValueDto;

/** Default-deny boundary for the JS token setters in the headless adapter. */
public final class NativeTokenDeltas {
    private static volatile Scope active;

    private NativeTokenDeltas() {}

    // Implemented only by the isolated synthetic rehearsal clients.
    interface Fixture {}

    // The isolated synthetic rehearsals grant a scope covering one exact call
    // on the EDT. There is no production execution entry point.
    static void run(MapToolClient client, Zone zone, Token token, Token.Update update,
                    String name, Object expected, Runnable callback) {
        var existing = active;
        if (existing != null) {
            existing.failed = true;
            throw new IllegalStateException("Nested token delta scope");
        }
        if (!NativeContext.headless() || !EventQueue.isDispatchThread())
            throw new IllegalStateException("Token delta scope requires the headless model thread");
        var scope = new Scope(client, zone, token, update, name, expected);
        scope.requireCurrent();
        active = scope;
        try {
            callback.run();
            requireCompleted();
        } finally {
            active = null;
        }
    }

    // Dependent fixture commands must check this before their own native send,
    // even if the setter's exception was caught inside the callback.
    static void requireCompleted() {
        var scope = active;
        if (scope == null) throw new IllegalStateException("Token delta scope is not active");
        try {
            scope.requireCurrent();
            if (!scope.completed || scope.failed || !scope.appliedValueMatches())
                throw new IllegalStateException("Token delta scope did not complete one approved effect");
        } catch (RuntimeException | Error failure) {
            scope.failed = true;
            throw failure;
        }
    }

    /** Called only after native JS trust/ownership checks, before any local mutation. */
    public static void apply(Token token, Token.Update update, String name, Object value) {
        var scope = active;
        if (scope == null) throw new IllegalStateException("Token delta is not authorized");
        try {
            scope.requireCurrent();
            if (scope.started || scope.failed || scope.token != token || scope.update != update
                    || !scope.name.equals(name) || !scope.expected.equals(value)
                    || !Objects.equals(scope.prior, scope.readValue()))
                throw new IllegalStateException("Token delta does not match its approved effect");

            // Burn the authorization before the model event or sender can reenter.
            scope.started = true;
            var nameDto = TokenPropertyValueDto.newBuilder().setStringValue(name).build();
            var valueDto = TokenPropertyValueDto.newBuilder();
            if (update == Token.Update.setProperty) valueDto.setStringValue((String) value);
            else valueDto.setBoolValue((Boolean) value);
            var values = List.of(nameDto, valueDto.build());

            // Use the native local update (including its single model event), then
            // encode one explicitly addressed delta, avoiding renderer lookup.
            token.updateProperty(scope.zone, update, values);
            scope.requireCurrent();
            if (scope.failed || !scope.appliedValueMatches())
                throw new IllegalStateException("Token delta local effect did not complete");
            scope.sender.updateTokenProperty(scope.mapId, scope.tokenId, update, values);
            scope.requireCurrent();
            if (scope.failed || !scope.appliedValueMatches())
                throw new IllegalStateException("Token delta completion is uncertain");
            scope.completed = true;
        } catch (RuntimeException | Error failure) {
            // Even if the callback catches the exception, its scope cannot succeed
            // or retry. A local change or transport attempt may already have occurred.
            scope.failed = true;
            throw failure;
        }
    }

    private static final class Scope {
        final MapToolClient client;
        final ServerCommandClientImpl sender;
        final String mode;
        final long generation;
        final Campaign campaign;
        final Zone zone;
        final GUID mapId;
        final Token token;
        final GUID tokenId;
        final Token.Update update;
        final String name;
        final Object expected;
        final Object prior;
        boolean started;
        boolean completed;
        volatile boolean failed;

        Scope(MapToolClient client, Zone zone, Token token, Token.Update update, String name, Object expected) {
            if (!(client instanceof Fixture) || zone == null || token == null || name == null || name.isBlank()
                    || !(update == Token.Update.setProperty && expected instanceof String
                    || update == Token.Update.setState && expected instanceof Boolean)
                    || !(client.getServerCommand() instanceof ServerCommandClientImpl sender))
                throw new IllegalArgumentException("Invalid exact token delta scope");
            this.client = client;
            this.sender = sender;
            this.mode = System.getProperty("isolated.mode", "");
            this.generation = StageOne.campaignGeneration();
            this.campaign = client.getCampaign();
            this.zone = zone;
            this.mapId = zone.getId();
            this.token = token;
            this.tokenId = token.getId();
            this.update = update;
            this.name = name;
            this.expected = expected;
            this.prior = readValue();
        }

        void requireCurrent() {
            if (!EventQueue.isDispatchThread() || !NativeContext.headless() || MapTool.getClient() != client
                    || !StageOne.passiveRuntimeReady() || StageOne.failure.get() != null
                    || StageOne.stopping.getCount() == 0 || NativeEvents.synchronizing()
                    || !mode.equals(System.getProperty("isolated.mode", ""))
                    || !(mode.equals("offline") && !client.getConnection().isAlive()
                    || mode.equals("client") && client.getConnection().isAlive())
                    || generation <= 0 || StageOne.campaignGeneration() != generation
                    || campaign == null || MapTool.getCampaign() != campaign || client.getCampaign() != campaign
                    || MapTool.serverCommand() != sender || client.getState() != MapToolClient.State.Connected
                    || mapId == null || tokenId == null || !mapId.equals(zone.getId()) || !tokenId.equals(token.getId())
                    || campaign.getZone(mapId) != zone || zone.getToken(tokenId) != token
                    || campaign.getZones().stream().anyMatch(other -> other != zone && other.getToken(tokenId) != null))
                throw new IllegalStateException("Token delta target or client is stale, detached or ambiguous");
        }

        Object readValue() {
            return update == Token.Update.setProperty ? token.getProperty(name) : token.getState(name);
        }

        boolean appliedValueMatches() {
            // Native Boolean false removes the state, rather than storing false.
            Object applied = update == Token.Update.setState && Boolean.FALSE.equals(expected) ? null : expected;
            return Objects.equals(applied, readValue());
        }
    }
}
