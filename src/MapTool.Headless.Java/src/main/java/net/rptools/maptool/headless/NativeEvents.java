// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.functions.ExecFunction;
import net.rptools.maptool.model.*;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.model.drawing.Drawable;
import net.rptools.maptool.model.drawing.DrawnElement;
import net.rptools.maptool.model.drawing.Pen;
import net.rptools.maptool.model.topology.Wall;
import net.rptools.maptool.model.topology.WallTopology;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.ServerPolicy;
import net.rptools.maptool.server.proto.*;
import static net.rptools.maptool.server.proto.TokenPropertyValueDto.ValueTypeCase.*;

/** Native model operations from ClientMessageHandler, without renderer and frame effects. */
public final class NativeEvents {
    private NativeEvents() {}

    // GetZone has no request ID: at most one refresh may be outstanding.
    private static GUID refreshingMap;
    private static javax.swing.Timer refreshTimer;
    private static final AtomicLong receivedSequence = new AtomicLong();
    // Only the receive-side candidate stamp is touched outside the EDT.
    private static volatile NativeMutationRefresh.Pending mutationRefresh;
    private static long mutationPolicyEpoch;
    private static boolean mutationPolicyPresent;
    private static boolean mutationPropertiesPresent;

    static void recordMutationHandshakePolicy(boolean present) {
        if (!EventQueue.isDispatchThread()) throw new IllegalStateException("Native model thread required");
        mutationPolicyEpoch++;
        mutationPolicyPresent = present;
        mutationPropertiesPresent = false;
    }

    static long mutationPolicyEpoch() { return mutationPolicyEpoch; }

    static boolean mutationPolicyAvailable() { return mutationPolicyPresent && mutationPropertiesPresent; }

    private static void observeMutationPolicy(Message message) {
        switch (message.getMessageTypeCase()) {
            case SET_CAMPAIGN_MSG -> {
                mutationPolicyEpoch++;
                mutationPropertiesPresent = message.getSetCampaignMsg().getCampaign().hasProperties();
            }
            case SET_SERVER_POLICY_MSG -> {
                mutationPolicyEpoch++;
                mutationPolicyPresent = message.getSetServerPolicyMsg().hasPolicy();
            }
            case UPDATE_CAMPAIGN_MSG -> {
                mutationPolicyEpoch++;
                mutationPropertiesPresent = message.getUpdateCampaignMsg().hasProperties();
            }
            case PLAYER_CONNECTED_MSG, PLAYER_DISCONNECTED_MSG -> mutationPolicyEpoch++;
            case UPDATE_INITIATIVE_MSG -> {
                if (message.getUpdateInitiativeMsg().hasOwnerPermission()) mutationPolicyEpoch++;
            }
            default -> {}
        }
    }

    static boolean synchronizing() {
        return refreshingMap != null;
    }

    private static void reconcile(MapToolClient client, Zone zone) {
        if (refreshingMap != null) {
            if (!refreshingMap.equals(zone.getId()))
                throw new IllegalStateException("Concurrent map reconciliation required");
            if (mutationRefresh != null)
                mutationRefresh.invalidate("Passive reconciliation became necessary during mutation refresh");
            return;
        }
        NativePathPreview.movementInputsChanged();
        refreshingMap = zone.getId();
        refreshTimer = new javax.swing.Timer(15_000, event -> {
            if (event.getSource() == refreshTimer) StageOne.fail("Map reconciliation timed out");
        });
        refreshTimer.setRepeats(false);
        refreshTimer.start();
        client.getServerCommand().getZone(refreshingMap);
        mapEvent("map_sync_pending", zone);
    }

    static void startMutationRefresh(NativeMutationRefresh.Pending pending) {
        if (!EventQueue.isDispatchThread() || refreshingMap != null)
            throw new IllegalStateException("Map reconciliation pending");
        NativePathPreview.movementInputsChanged();
        refreshingMap = pending.mapId;
        mutationRefresh = pending;
        refreshTimer = new javax.swing.Timer(25, ignored -> {
            if (mutationRefresh == pending && pending.poll()) {
                StageOne.fail("Native map refresh did not drain");
                failMutationRefresh("Native map refresh did not drain");
            }
        });
        refreshTimer.start();
        // Exclude already-received frames awaiting EDT processing, even if they happen to
        // contain the requested map. There is still no identifier distinguishing a concurrent
        // same-map replacement received after this point from the actual response.
        pending.sentAfter = receivedSequence.get();
        try {
            pending.client.getServerCommand().getZone(refreshingMap);
            mapEvent("map_sync_pending", pending.originalZone);
        } catch (RuntimeException | LinkageError error) {
            pending.invalidate("Native map refresh transmission failed");
            pending.publishFailure();
            // The send may have started. Keep the slot reserved until a response drains it.
        }
    }

    static void cancelMutationRefresh(CompletableFuture<NativeMutationRefresh.Snapshot> request) {
        if (mutationRefresh != null && mutationRefresh.result == request) request.cancel(false);
    }

    static boolean mutationRefreshResetCursor(CompletableFuture<NativeMutationRefresh.Snapshot> request) {
        return mutationRefresh != null && mutationRefresh.result == request && mutationRefresh.activityCursorReset;
    }

    private static void clearRefresh() {
        refreshingMap = null;
        mutationRefresh = null;
        refreshTimer.stop();
        refreshTimer = null;
    }

    private static void failMutationRefresh(String reason) {
        var pending = mutationRefresh;
        if (pending == null) return;
        pending.invalidate(reason);
        clearRefresh();
        pending.publishFailure();
    }

    private static boolean matchingZone(NativeMutationRefresh.Pending pending, Message message) {
        return pending != null && message.hasPutZoneMsg() && message.getPutZoneMsg().hasZone()
                && pending.mapId.toString().equals(message.getPutZoneMsg().getZone().getId());
    }

    private static void finishMutationRefresh(MapToolClient client, Message message, long sequence) {
        var pending = mutationRefresh;
        if (pending == null) return;
        if (!matchingZone(pending, message)) {
            pending.checkScope(client, pending.originalZone);
            pending.publishFailure();
            return;
        }
        if (sequence <= pending.sentAfter) {
            pending.invalidate("Map replacement was received before the authoritative request");
            pending.publishFailure();
            return;
        }
        if (pending.latestCandidate.get() > sequence) {
            // Two same-map candidates overlap. We cannot identify which one is the reply,
            // nor safely give the same slot to a later request.
            StageOne.fail("Ambiguous native map refresh responses");
            failMutationRefresh("Ambiguous native map refresh responses");
            return;
        }
        var zone = client.getCampaign().getZone(pending.mapId);
        pending.checkScope(client, zone);
        mapEvent("map_reconciled", zone);
        clearRefresh();
        pending.publish(message.getPutZoneMsg().getZone());
    }

    public static void enqueue(MapToolClient client, Message message) {
        long sequence = receivedSequence.incrementAndGet();
        var receiving = mutationRefresh;
        if (matchingZone(receiving, message)) receiving.latestCandidate.accumulateAndGet(sequence, Math::max);
        EventQueue.invokeLater(() -> {
            if (StageOne.failure.get() != null || StageOne.stopping.getCount() == 0) {
                failMutationRefresh("Native session unavailable during map refresh");
                return;
            }
            try {
                if (mutationRefresh != null) mutationRefresh.checkScope(client, mutationRefresh.originalZone);
                // Preview snapshots depend on native geometry, terrain, actor and policy state,
                // independent of whether an event changes the public activity history.
                switch (message.getMessageTypeCase()) {
                    case SET_CAMPAIGN_MSG, PUT_ZONE_MSG, REMOVE_ZONE_MSG, UPDATE_CAMPAIGN_MSG,
                            SET_SERVER_POLICY_MSG, PLAYER_CONNECTED_MSG, PLAYER_DISCONNECTED_MSG,
                            SET_ZONE_GRID_SIZE_MSG, SET_WALL_TOPOLOGY_MSG, UPDATE_WALL_DATA_MSG,
                            UPDATE_MASK_TOPOLOGY_MSG, PUT_TOKEN_MSG, EDIT_TOKEN_MSG, REMOVE_TOKEN_MSG,
                            REMOVE_TOKENS_MSG, UPDATE_TOKEN_PROPERTY_MSG ->
                        NativePathPreview.movementInputsChanged();
                    default -> {}
                }
                apply(client, message);
                // Even an A-to-B-to-A policy or roster transition invalidates a proposal.
                // The observer may accept protobuf defaults; a mutation scope requires a
                // present native policy and campaign properties, including in the handshake.
                observeMutationPolicy(message);
                switch (message.getMessageTypeCase()) {
                    case SET_CAMPAIGN_MSG, PUT_ZONE_MSG, REMOVE_ZONE_MSG, PUT_TOKEN_MSG, EDIT_TOKEN_MSG,
                            REMOVE_TOKEN_MSG, REMOVE_TOKENS_MSG, UPDATE_TOKEN_PROPERTY_MSG ->
                        net.rptools.maptool.model.library.LibraryManager.reconcilePassiveTokens();
                    default -> {}
                }
                NativeAdapter.selection.reconcile(client);
                NativeExecution.invalidateStale();
                NativeAdapter.observeMutationScope();
                if (StageOne.failure.get() != null || StageOne.stopping.getCount() == 0)
                    failMutationRefresh("Native session unavailable during map refresh");
                else finishMutationRefresh(client, message, sequence);
            } catch (RuntimeException | LinkageError error) {
                StageOne.fail("Native event failed: " + message.getMessageTypeCase()
                        + " (" + error.getClass().getSimpleName() + ")");
                failMutationRefresh("Native event rejected during map refresh");
            }
        });
    }

    public static void malformed() {
        EventQueue.invokeLater(() -> {
            StageOne.fail("Malformed native message");
            failMutationRefresh("Malformed message during native map refresh");
        });
    }

    private static Zone zone(MapToolClient client, String id) {
        return Objects.requireNonNull(client.getCampaign().getZone(GUID.valueOf(id)), "Unknown map");
    }

    private static void mapEvent(String name, Zone zone) {
        NativeAdapter.event(name, Map.of("mapId", zone.getId().toString()));
    }

    private static void tokenEvent(String name, Zone zone, GUID id) {
        NativeAdapter.event(name, Map.of("mapId", zone.getId().toString(), "tokenId", id.toString()));
    }

    private static void putToken(Campaign campaign, Zone zone, Token token, boolean edit) {
        var prior = zone.getToken(token.getId());
        var before = prior == null ? null : NativeActivity.TokenObservation.capture(prior);
        if (edit) zone.editToken(token);
        else zone.putToken(token);
        String type = prior == null ? "token_added" :
                prior.getX() != token.getX() || prior.getY() != token.getY() ? "token_moved" : "token_updated";
        tokenEvent(type, zone, token.getId());
        var properties = prior == null ? null : NativePropertyChanges.compare(prior, token);
        NativeActivity.token(campaign, zone, type, NativeActivity.TokenObservation.capture(token), before, properties);
    }

    private static void removeTokens(Campaign campaign, Zone zone, List<GUID> ids) {
        var existing = ids.stream().distinct().filter(id -> zone.getToken(id) != null).toList();
        var removed = existing.stream().map(zone::getToken).map(NativeActivity.TokenObservation::capture).toList();
        zone.removeTokens(existing);
        existing.forEach(id -> tokenEvent("token_removed", zone, id));
        removed.forEach(token -> NativeActivity.token(campaign, zone, "token_removed", token, null, null));
    }

    // The protobuf oneof getters return defaults for a mismatched value type.
    // Check ordinary movement/property arguments before invoking the native setter,
    // preserving the native nullable string convention.
    private static void validateTokenUpdate(UpdateTokenPropertyMsg msg) {
        var types = msg.getValuesList().stream().map(TokenPropertyValueDto::getValueTypeCase).toList();
        boolean valid = switch (msg.getProperty()) {
            case setXY -> types.equals(List.of(INT_VALUE, INT_VALUE));
            case setX, setY, setZOrder, setFacing, deleteMacro -> types.equals(List.of(INT_VALUE));
            case setSnapToGridAndXY -> types.equals(List.of(BOOL_VALUE, INT_VALUE, INT_VALUE));
            case setProperty -> types.equals(List.of(STRING_VALUE, STRING_VALUE))
                    || types.equals(List.of(STRING_VALUE, VALUETYPE_NOT_SET));
            case setName, setGMName, setSpeechName, setNotes, setGMNotes, setLabel, setPropertyType,
                    resetProperty, setLayer, setShape, addOwner, setOpacity, setTerrainModifierOperation,
                    setSightType -> types.equals(List.of(STRING_VALUE));
            case setLayerShape -> types.equals(List.of(STRING_VALUE, STRING_VALUE));
            case setVisible, setVisibleOnlyToOwner, setIsAlwaysVisible, setSnapToGrid, setSnapToScale,
                    setOwnedByAll, setHasSight -> types.equals(List.of(BOOL_VALUE));
            case setPC, setNPC, clearAllOwners, clearLightSources, removeFacing, flipX, flipY, flipIso -> types.isEmpty();
            case setState -> types.equals(List.of(STRING_VALUE, BOOL_VALUE)) || types.equals(List.of(STRING_VALUE, DOUBLE_VALUE));
            case setAllStates -> types.equals(List.of(BOOL_VALUE)) || types.equals(List.of(DOUBLE_VALUE));
            case setScaleX, setScaleY, setTerrainModifier -> types.equals(List.of(DOUBLE_VALUE));
            case setScaleXY -> types.equals(List.of(DOUBLE_VALUE, DOUBLE_VALUE));
            case setLayout -> types.equals(List.of(DOUBLE_VALUE, INT_VALUE, INT_VALUE));
            case setFootprint -> types.equals(List.of(GRID, TOKEN_FOOT_PRINT));
            case setHaloColor -> types.isEmpty() || types.equals(List.of(INT_VALUE));
            case setTerrainModifiersIgnored -> types.equals(List.of(STRING_VALUES));
            case setMaskTopology -> types.equals(List.of(TOPOLOGY_TYPE, AREA));
            case setImageAsset -> types.equals(List.of(STRING_VALUE, STRING_VALUE))
                    || types.equals(List.of(VALUETYPE_NOT_SET, STRING_VALUE));
            case setPortraitImage, setCharsheetImage -> types.equals(List.of(STRING_VALUE))
                    || types.equals(List.of(VALUETYPE_NOT_SET));
            case addLightSource, removeLightSource -> types.equals(List.of(LIGHT_SOURCE_ID));
            case saveMacro -> types.equals(List.of(MACROS)) && msg.getValues(0).getMacros().getMacrosCount() == 1;
            case saveMacroList -> types.equals(List.of(MACROS, BOOL_VALUE));
            case UNRECOGNIZED -> false;
        };
        if (!valid) throw new IllegalArgumentException("Invalid token update parameters");
    }

    private static void apply(MapToolClient client, Message message) {
        switch (message.getMessageTypeCase()) {
            case SET_CAMPAIGN_MSG -> {
                var msg = message.getSetCampaignMsg();
                if (!msg.hasCampaign()) throw new IllegalArgumentException();
                if (refreshingMap != null) throw new IllegalStateException("Campaign replaced during reconciliation");
                NativeChat.clear();
                client.setCampaign(Campaign.fromDto(msg.getCampaign()));
                NativeActivity.clear();
                StageOne.campaignReceived();
                NativeAdapter.campaignUpdated(client);
            }
            case PLAYER_CONNECTED_MSG -> {
                if (!message.getPlayerConnectedMsg().hasPlayer()) throw new IllegalArgumentException();
                var player = Player.fromDto(message.getPlayerConnectedMsg().getPlayer());
                if (client instanceof NativeConnectedFixtureClient fixture) fixture.validateRosterAnnouncement(player);
                if (!client.getPlayerList().contains(player)) {
                    client.addPlayer(player);
                    NativeAdapter.event("player_connected", Map.of("name", player.getName(), "role", player.isGM() ? "GM" : "PLAYER"));
                }
            }
            case PLAYER_DISCONNECTED_MSG -> {
                if (!message.getPlayerDisconnectedMsg().hasPlayer()) throw new IllegalArgumentException();
                if (client instanceof NativeConnectedFixtureClient)
                    throw new IllegalStateException("Unexpected synthetic fixture roster departure");
                var player = Player.fromDto(message.getPlayerDisconnectedMsg().getPlayer());
                if (client.getPlayerList().contains(player)) {
                    client.removePlayer(player);
                    NativeAdapter.event("player_disconnected", Map.of("name", player.getName(), "role", player.isGM() ? "GM" : "PLAYER"));
                }
            }
            case MESSAGE_MSG -> {
                if (!message.getMessageMsg().hasMessage()) throw new IllegalArgumentException();
                NativeAdapter.chat(client, message.getMessageMsg().getMessage());
            }
            case EXEC_LINK_MSG -> {
                var msg = message.getExecLinkMsg();
                if (ExecFunction.isMessageForMe(msg.getTarget(), msg.getSource()))
                    StageOne.fail("Targeted peer macro execution is unsupported");
            }
            case EXEC_FUNCTION_MSG -> {
                var msg = message.getExecFunctionMsg();
                if (ExecFunction.isMessageForMe(msg.getTarget(), msg.getSource()))
                    StageOne.fail("Targeted peer function execution is unsupported");
            }
            case SET_LIVE_TYPING_LABEL_MSG, MOVE_POINTER_MSG, HIDE_POINTER_MSG, SHOW_POINTER_MSG,
                    HEARTBEAT_MSG,
                    START_TOKEN_MOVE_MSG, UPDATE_TOKEN_MOVE_MSG, STOP_TOKEN_MOVE_MSG,
                    TOGGLE_TOKEN_MOVE_WAYPOINT_MSG, RESTORE_ZONE_VIEW_MSG,
                    ENFORCE_ZONE_VIEW_MSG, ENFORCE_NOTIFICATION_MSG -> {
                // Renderer-only interaction, including drag previews. Committed positions
                // arrive through token property or complete token updates.
            }
            case UPDATE_PLAYER_STATUS_MSG -> {
                var msg = message.getUpdatePlayerStatusMsg();
                client.getPlayerList().stream().filter(p -> p.getName().equals(msg.getPlayer())).findFirst()
                        .ifPresent(player -> {
                            player.setZoneId(client instanceof NativeConnectedFixtureClient && msg.getZoneGuid().isEmpty()
                                    ? null : GUID.valueOf(msg.getZoneGuid()));
                            player.setLoaded(msg.getLoaded());
                            NativeAdapter.event("player_status_changed", Map.of("name", player.getName(),
                                    "mapId", msg.getZoneGuid(), "loaded", msg.getLoaded()));
                        });
            }
            case BOOT_PLAYER_MSG -> {
                if (client.getPlayer().getName().equals(message.getBootPlayerMsg().getPlayerName()))
                    StageOne.fail("Server booted native client");
            }
            case SET_FOW_MSG -> {
                var msg = message.getSetFowMsg();
                var z = zone(client, msg.getZoneGuid());
                z.setFogArea(Mapper.map(msg.getArea()), msg.getSelectedTokensList().stream().map(GUID::valueOf).collect(Collectors.toSet()));
                mapEvent("map_updated", z);
            }
            case EXPOSE_FOW_MSG -> {
                var msg = message.getExposeFowMsg();
                var z = zone(client, msg.getZoneGuid());
                z.exposeArea(Mapper.map(msg.getArea()), msg.getTokenGuidList().stream().map(GUID::valueOf).collect(Collectors.toSet()));
                mapEvent("map_updated", z);
            }
            case HIDE_FOW_MSG -> {
                var msg = message.getHideFowMsg();
                var z = zone(client, msg.getZoneGuid());
                z.hideArea(Mapper.map(msg.getArea()), msg.getTokenGuidList().stream().map(GUID::valueOf).collect(Collectors.toSet()));
                mapEvent("map_updated", z);
            }
            case CLEAR_EXPOSED_AREA_MSG -> {
                var msg = message.getClearExposedAreaMsg();
                var z = zone(client, msg.getZoneGuid());
                z.clearExposedArea(msg.getGlobalOnly());
                mapEvent("map_updated", z);
            }
            case UPDATE_EXPOSED_AREA_META_MSG -> {
                var msg = message.getUpdateExposedAreaMetaMsg();
                var z = zone(client, msg.getZoneGuid());
                z.setExposedAreaMetaData(msg.hasTokenGuid() ? GUID.valueOf(msg.getTokenGuid().getValue()) : null,
                        new ExposedAreaMetaData(Mapper.map(msg.getArea())));
                mapEvent("map_updated", z);
            }
            case UPDATE_MASK_TOPOLOGY_MSG -> {
                var msg = message.getUpdateMaskTopologyMsg();
                var z = zone(client, msg.getZoneGuid());
                z.updateMaskTopology(Mapper.map(msg.getArea()), msg.getErase(), Zone.TopologyType.valueOf(msg.getType().name()));
                mapEvent("map_updated", z);
            }
            case PUT_LABEL_MSG -> {
                var msg = message.getPutLabelMsg();
                var z = zone(client, msg.getZoneGuid());
                z.putLabel(Label.fromDto(msg.getLabel()));
                mapEvent("map_updated", z);
            }
            case REMOVE_LABEL_MSG -> {
                var msg = message.getRemoveLabelMsg();
                var z = zone(client, msg.getZoneGuid());
                z.removeLabel(GUID.valueOf(msg.getLabelGuid()));
                mapEvent("map_updated", z);
            }
            case DRAW_MSG -> {
                var msg = message.getDrawMsg();
                var z = zone(client, msg.getZoneGuid());
                var drawable = Drawable.fromDto(msg.getDrawable());
                if (z.getDrawnElements(drawable.getLayer()).stream()
                        .noneMatch(element -> element.getDrawable().getId().equals(drawable.getId()))) {
                    z.addDrawable(new DrawnElement(drawable, Pen.fromDto(msg.getPen())));
                    mapEvent("map_updated", z);
                }
            }
            case UPDATE_DRAWING_MSG -> {
                var msg = message.getUpdateDrawingMsg();
                var z = zone(client, msg.getZoneGuid());
                z.updateDrawable(DrawnElement.fromDto(msg.getDrawing()),
                        Pen.fromDto(msg.getPen()));
                mapEvent("map_updated", z);
            }
            case UNDO_DRAW_MSG -> {
                var msg = message.getUndoDrawMsg();
                var z = client.getCampaign().getZone(GUID.valueOf(msg.getZoneGuid()));
                if (z == null) return;
                z.removeDrawable(GUID.valueOf(msg.getDrawableGuid()));
                mapEvent("map_updated", z);
            }
            case CLEAR_ALL_DRAWINGS_MSG -> {
                var msg = message.getClearAllDrawingsMsg();
                var z = zone(client, msg.getZoneGuid());
                z.clearDrawables(Zone.Layer.valueOf(msg.getLayer()));
                mapEvent("map_updated", z);
            }
            case SET_WALL_TOPOLOGY_MSG -> {
                var msg = message.getSetWallTopologyMsg();
                var z = client.getCampaign().getZone(GUID.valueOf(msg.getZoneGuid()));
                if (z == null) return;
                z.replaceWalls(WallTopology.fromDto(msg.getTopology()));
                mapEvent("map_updated", z);
            }
            case UPDATE_WALL_DATA_MSG -> {
                var msg = message.getUpdateWallDataMsg();
                var z = client.getCampaign().getZone(GUID.valueOf(msg.getZoneGuid()));
                if (z == null) return;
                z.updateWall(Wall.fromDto(msg.getWall()));
                mapEvent("map_updated", z);
            }
            case SET_TOKEN_LOCATION_MSG -> {
                // Native receiver only acts for the special physical Table client.
                if (client.getPlayer().getName().equalsIgnoreCase("Table"))
                    throw new IllegalStateException("Table mode requires a renderer");
            }
            case PUT_ZONE_MSG -> {
                var msg = message.getPutZoneMsg();
                if (!msg.hasZone()) throw new IllegalArgumentException();
                var z = Zone.fromDto(msg.getZone());
                boolean added = client.getCampaign().getZone(z.getId()) == null;
                client.getCampaign().putZone(z);
                NativeActivity.forgetMap(z.getId());
                if (mutationRefresh != null && z.getId().equals(refreshingMap))
                    mutationRefresh.activityCursorReset = true;
                if (z.getId().equals(refreshingMap) && mutationRefresh == null) {
                    clearRefresh();
                    mapEvent("map_reconciled", z);
                }
                mapEvent(added ? "map_added" : "map_updated", z);
            }
            case REMOVE_ZONE_MSG -> {
                var id = GUID.valueOf(message.getRemoveZoneMsg().getZoneGuid());
                if (id.equals(refreshingMap)) throw new IllegalStateException("Map removed during reconciliation");
                var z = client.getCampaign().getZone(id);
                if (z != null) {
                    client.getCampaign().removeZone(id);
                    NativeActivity.forgetMap(id);
                    mapEvent("map_removed", z);
                }
            }
            case RENAME_ZONE_MSG -> {
                var msg = message.getRenameZoneMsg();
                var z = client.getCampaign().getZone(GUID.valueOf(msg.getZoneGuid()));
                if (z == null) return;
                z.setName(msg.getName());
                mapEvent("map_updated", z);
            }
            case CHANGE_ZONE_DISPLAY_NAME_MSG -> {
                var msg = message.getChangeZoneDisplayNameMsg();
                var z = client.getCampaign().getZone(GUID.valueOf(msg.getZoneGuid()));
                if (z == null) return;
                z.setPlayerAlias(msg.getName());
                mapEvent("map_updated", z);
            }
            case SET_ZONE_VISIBILITY_MSG -> {
                var msg = message.getSetZoneVisibilityMsg();
                var z = zone(client, msg.getZoneGuid());
                z.setVisible(msg.getIsVisible());
                mapEvent("map_updated", z);
            }
            case SET_ZONE_HAS_FOW_MSG -> {
                var msg = message.getSetZoneHasFowMsg();
                var z = zone(client, msg.getZoneGuid());
                z.setHasFog(msg.getHasFow());
                mapEvent("map_updated", z);
            }
            case SET_ZONE_GRID_SIZE_MSG -> {
                var msg = message.getSetZoneGridSizeMsg();
                var z = client.getCampaign().getZone(GUID.valueOf(msg.getZoneGuid()));
                if (z == null) return;
                z.getGrid().setSize(msg.getSize());
                z.getGrid().setOffset(msg.getXOffset(), msg.getYOffset());
                z.setGridColor(msg.getColor());
                mapEvent("map_updated", z);
            }
            case SET_VISION_TYPE_MSG -> {
                var msg = message.getSetVisionTypeMsg();
                var z = client.getCampaign().getZone(GUID.valueOf(msg.getZoneGuid()));
                if (z == null) return;
                z.setVisionType(Zone.VisionType.valueOf(msg.getVision().name()));
                mapEvent("map_updated", z);
            }
            case SET_BOARD_MSG -> {
                var msg = message.getSetBoardMsg();
                var z = zone(client, msg.getZoneGuid());
                z.setBoard(Mapper.map(msg.getPoint()), new MD5Key(msg.getAssetId()));
                mapEvent("map_updated", z);
            }
            case ENFORCE_ZONE_MSG -> {
                var z = client.getCampaign().getZone(GUID.valueOf(message.getEnforceZoneMsg().getZoneGuid()));
                if (z != null) mapEvent("map_view_requested", z);
            }
            case SET_CAMPAIGN_NAME_MSG -> {
                client.getCampaign().setName(message.getSetCampaignNameMsg().getName());
                NativeAdapter.campaignUpdated(client);
            }
            case SET_CAMPAIGN_LANDING_MAP_MSG -> {
                var msg = message.getSetCampaignLandingMapMsg();
                client.getCampaign().setLandingMapId(msg.hasLandingMapId() ? GUID.valueOf(msg.getLandingMapId()) : null);
                NativeAdapter.campaignUpdated(client);
            }
            case UPDATE_CAMPAIGN_MSG -> {
                client.getCampaign().replaceCampaignProperties(
                        CampaignProperties.fromDto(message.getUpdateCampaignMsg().getProperties()));
                NativeAdapter.campaignUpdated(client);
            }
            case UPDATE_GM_MACROS_MSG -> {
                client.getCampaign().setGmMacroButtonPropertiesArray(message.getUpdateGmMacrosMsg()
                        .getMacrosList().stream().map(MacroButtonProperties::fromDto).collect(Collectors.toList()));
                NativeAdapter.campaignUpdated(client);
            }
            case UPDATE_CAMPAIGN_MACROS_MSG -> {
                client.getCampaign().setMacroButtonPropertiesArray(message.getUpdateCampaignMacrosMsg()
                        .getMacrosList().stream().map(MacroButtonProperties::fromDto).collect(Collectors.toList()));
                NativeAdapter.campaignUpdated(client);
            }
            case SET_SERVER_POLICY_MSG -> client.setServerPolicy(ServerPolicy.fromDto(message.getSetServerPolicyMsg().getPolicy()));
            case UPDATE_DATA_STORE_MSG, UPDATE_DATA_NAMESPACE_MSG, UPDATE_DATA_MSG,
                    REMOVE_DATA_STORE_MSG, REMOVE_DATA_NAMESPACE_MSG, REMOVE_DATA_MSG -> NativeGameData.apply(message);
            case ADD_ADD_ON_LIBRARY_MSG -> NativeAddOns.add(message.getAddAddOnLibraryMsg().getAddOnsList());
            case REMOVE_ADD_ON_LIBRARY_MSG -> NativeAddOns.remove(message.getRemoveAddOnLibraryMsg().getNamespacesList());
            case REMOVE_ALL_ADD_ON_LIBRARIES_MSG -> NativeAddOns.clear();
            case START_ASSET_TRANSFER_MSG -> NativeLibraryAssets.header(message.getStartAssetTransferMsg().getHeader());
            case UPDATE_ASSET_TRANSFER_MSG -> NativeLibraryAssets.chunk(message.getUpdateAssetTransferMsg().getChunk());
            case PUT_ASSET_MSG -> NativeLibraryAssets.unavailable(message.getPutAssetMsg().getAsset());
            case PUT_TOKEN_MSG -> {
                var msg = message.getPutTokenMsg();
                if (!msg.hasToken()) throw new IllegalArgumentException();
                putToken(client.getCampaign(), zone(client, msg.getZoneGuid()), Token.fromDto(msg.getToken()), false);
            }
            case EDIT_TOKEN_MSG -> {
                var msg = message.getEditTokenMsg();
                if (!msg.hasToken()) throw new IllegalArgumentException();
                putToken(client.getCampaign(), zone(client, msg.getZoneGuid()), Token.fromDto(msg.getToken()), true);
            }
            case REMOVE_TOKEN_MSG -> {
                var msg = message.getRemoveTokenMsg();
                removeTokens(client.getCampaign(), zone(client, msg.getZoneGuid()), List.of(GUID.valueOf(msg.getTokenGuid())));
            }
            case REMOVE_TOKENS_MSG -> {
                var msg = message.getRemoveTokensMsg();
                removeTokens(client.getCampaign(), zone(client, msg.getZoneGuid()), msg.getTokenGuidList().stream().map(GUID::valueOf).toList());
            }
            case UPDATE_TOKEN_PROPERTY_MSG -> {
                var msg = message.getUpdateTokenPropertyMsg();
                validateTokenUpdate(msg);
                var z = zone(client, msg.getZoneGuid());
                var id = GUID.valueOf(msg.getTokenGuid());
                var token = z.getToken(id);
                // A late update after removal is harmless, but a missed creation is
                // indistinguishable. Request the authoritative map in either case.
                if (token == null) {
                    reconcile(client, z);
                    return;
                }
                var prior = NativeActivity.TokenObservation.capture(token);
                boolean storedPropertyUpdate = switch (msg.getProperty()) {
                    case setProperty, resetProperty -> true;
                    default -> false;
                };
                String propertyName = storedPropertyUpdate ? msg.getValues(0).getStringValue() : null;
                var beforeProperty = storedPropertyUpdate ? NativePropertyChanges.Single.capture(token, propertyName) : null;
                token.updateProperty(z, Token.Update.valueOf(msg.getProperty().name()), msg.getValuesList());
                var properties = beforeProperty == null ? NativePropertyChanges.unchanged()
                        : beforeProperty.compare(NativePropertyChanges.Single.capture(token, propertyName));
                String type = prior.x() != token.getX() || prior.y() != token.getY() ? "token_moved" : "token_updated";
                tokenEvent(type, z, id);
                NativeActivity.token(client.getCampaign(), z, type, NativeActivity.TokenObservation.capture(token), prior, properties);
            }
            case UPDATE_INITIATIVE_MSG -> {
                var msg = message.getUpdateInitiativeMsg();
                if (msg.hasList()) {
                    var z = zone(client, msg.getList().getZoneId());
                    var prior = NativeActivity.InitiativeObservation.capture(z.getInitiativeList());
                    var list = InitiativeList.fromDto(msg.getList());
                    list.setZone(z);
                    z.setInitiativeList(list);
                    mapEvent("initiative_updated", z);
                    NativeActivity.initiative(client.getCampaign(), z, prior);
                }
                if (msg.hasOwnerPermission()) {
                    client.getCampaign().setInitiativeOwnerPermissions(msg.getOwnerPermission().getValue());
                    NativeAdapter.campaignUpdated(client);
                }
            }
            case UPDATE_TOKEN_INITIATIVE_MSG -> {
                var msg = message.getUpdateTokenInitiativeMsg();
                var z = zone(client, msg.getZoneGuid());
                var list = z.getInitiativeList();
                var prior = NativeActivity.InitiativeObservation.capture(list);
                var id = GUID.valueOf(msg.getTokenGuid());
                int index = msg.getIndex();
                if (index < 0 || index >= list.getSize() || !list.getTokenInitiative(index).getId().equals(id)) {
                    var token = z.getToken(id);
                    var indexes = token == null ? List.<Integer>of() : list.indexOf(token);
                    if (indexes.size() != 1) {
                        reconcile(client, z);
                        return;
                    }
                    index = indexes.getFirst();
                }
                list.getTokenInitiative(index).update(msg.getIsHolding(),
                        msg.hasState() ? msg.getState().getValue() : null);
                mapEvent("initiative_updated", z);
                NativeActivity.initiative(client.getCampaign(), z, prior);
            }
            default -> StageOne.fail("Unsupported native event: " + message.getMessageTypeCase());
        }
    }
}
