# SPDX-License-Identifier: AGPL-3.0-or-later
"""Check the owner startup boundary with the guarded native blank campaign."""
import argparse
from contextlib import ExitStack
import json
import math
import os
from pathlib import Path
import runpy
import secrets
import shutil
import subprocess
import tempfile
import threading
import time
import uuid


PROBE = r"""
package net.rptools.maptool.headless;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.google.protobuf.StringValue;
import com.google.common.eventbus.Subscribe;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Map;
import java.util.List;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.AppPreferences;
import net.rptools.maptool.client.functions.DrawingFunctions;
import net.rptools.maptool.client.functions.DrawingGetterFunctions;
import net.rptools.maptool.client.functions.TokenLocationFunctions;
import net.rptools.maptool.client.macro.MacroManager;
import net.rptools.maptool.client.ui.zone.renderer.ZoneRenderer;
import net.rptools.maptool.client.walker.WalkerMetric;
import net.rptools.maptool.events.MapToolEventBus;
import net.rptools.maptool.model.Token;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.GridlessGrid;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.SquareGrid;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.ZoneFactory;
import net.rptools.maptool.model.ZonePoint;
import net.rptools.maptool.model.drawing.DrawableColorPaint;
import net.rptools.maptool.model.drawing.DrawnElement;
import net.rptools.maptool.model.drawing.Pen;
import net.rptools.maptool.model.drawing.ShapeDrawable;
import net.rptools.maptool.model.zones.DrawableAdded;
import net.rptools.maptool.model.zones.DrawableRemoved;
import net.rptools.maptool.model.zones.TokensChanged;
import net.rptools.maptool.model.tokens.TokenPanelChanged;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.TokenInitiativeDto;

public class StartupControlProbe {
    private static void spatialFilterFixture(java.nio.file.Path path) throws java.io.IOException {
        var campaign = MapTool.getCampaign();
        var square = ZoneFactory.createZone();
        square.setName("Range square");
        square.setGrid(new SquareGrid());
        square.getGrid().setSize(50);
        square.setUnitsPerCell(5);
        campaign.putZone(square);
        var source = new DimensionToken(square, "Range large", true);
        source.setSnapToGrid(true);
        var grid = square.getGrid();
        source.setFootprint(grid, grid.getFootprints().stream()
                .filter(footprint -> "Large".equals(footprint.getName())).findFirst().orElseThrow());
        placeAtCell(source, square, new CellPoint(0, 0));
        var footprint = source.getOccupiedCells(grid);
        int x = footprint.stream().mapToInt(cell -> cell.x).max().orElseThrow();
        int y = footprint.stream().mapToInt(cell -> cell.y).max().orElseThrow();
        var axial = new DimensionToken(square, "Range axial", true);
        var diagonal = new DimensionToken(square, "Range diagonal", true);
        var near = new DimensionToken(square, "Range near", true);
        var axialCell = new CellPoint(x + 3, y);
        var diagonalCell = new CellPoint(x + 2, y + 2);
        placeAtCell(axial, square, axialCell);
        placeAtCell(diagonal, square, diagonalCell);
        diagonal.setTerrainModifierOperation(Token.TerrainModifierOperation.BLOCK);
        var center = grid.getCellCenter(diagonalCell);
        var barrier = new java.awt.geom.Area(new java.awt.geom.Rectangle2D.Double(
                center.x - 5, center.y - 5, 10, 10));
        square.updateMaskTopology(barrier, false, Zone.TopologyType.MBL);
        square.updateMaskTopology(barrier, false, Zone.TopologyType.WALL_VBL);
        placeAtCell(near, square, new CellPoint(x + 1, y));
        var metric = AppPreferences.movementMetric.get();
        var defaultDistance = footprint.stream().mapToDouble(cell -> grid.cellDistance(cell, diagonalCell, metric))
                .min().orElseThrow();

        var measurementUnits = ZoneFactory.createZone();
        measurementUnits.setName("Measurement units");
        measurementUnits.setUnitsPerCell(10);
        campaign.putZone(measurementUnits);
        for (var gridType : java.util.List.of(new net.rptools.maptool.model.IsometricGrid(),
                new net.rptools.maptool.model.HexGridHorizontal(), new net.rptools.maptool.model.HexGridVertical())) {
            var zone = ZoneFactory.createZone();
            zone.setName(gridType.getClass().getSimpleName());
            zone.setGrid(gridType);
            gridType.setSize(50);
            zone.setUnitsPerCell(5);
            campaign.putZone(zone);
            var token = new DimensionToken(zone, "Measurement source", true);
            token.setSnapToGrid(true);
            token.setFootprint(gridType, gridType.getFootprints().stream()
                    .filter(item -> "Medium".equals(item.getName())).findFirst().orElseThrow());
            placeAtCell(token, zone, new CellPoint(0, 0));
        }
        var gridless = ZoneFactory.createZone();
        gridless.setName("Range gridless");
        gridless.setGrid(new GridlessGrid());
        gridless.getGrid().setSize(50);
        gridless.setUnitsPerCell(5);
        campaign.putZone(gridless);
        var from = new DimensionToken(gridless, "Range gridless source", false);
        var to = new DimensionToken(gridless, "Range gridless target", false);
        for (var token : java.util.List.of(from, to)) {
            token.setScaleX(1);
            token.setScaleY(1);
            token.setHeight(20);
            token.setSnapToGrid(false);
        }
        from.setX(10);
        from.setY(20);
        to.setX(40);
        to.setY(60);
        String crossMapError;
        try {
            TokenLocationFunctions.getInstance().getDistance(source, to, false, "NO_GRID");
            throw new AssertionError("Distance accepted exact tokens from different maps");
        } catch (net.rptools.parser.ParserException expected) {
            crossMapError = expected.getMessage();
        }
        Files.writeString(path, new Gson().toJson(Map.of(
                "square", Map.of("map", square.getName(), "source", source.getId().toString(),
                        "axial", axial.getId().toString(), "diagonal", diagonal.getId().toString(),
                        "near", near.getId().toString(), "corner", java.util.List.of(x, y),
                        "axialCell", java.util.List.of(axialCell.x, axialCell.y),
                        "diagonalCell", java.util.List.of(diagonalCell.x, diagonalCell.y),
                        "defaultDistance", defaultDistance, "defaultMetric", metric.name()),
                "gridless", Map.of("map", gridless.getName(), "source", from.getId().toString(),
                        "target", to.getId().toString()),
                "noGridBounds", java.util.List.of(bounds(square, source), bounds(square, diagonal)),
                "crossMapError", crossMapError)));
    }

    private static void placeAtCell(Token token, Zone zone, CellPoint cell) {
        var position = zone.getGrid().convert(cell);
        token.setX(position.x);
        token.setY(position.y);
    }

    private static java.util.List<Integer> bounds(Zone zone, Token token) {
        var bounds = token.getImageBounds(zone);
        return java.util.List.of(bounds.x, bounds.y, bounds.width, bounds.height);
    }

    private static final class ModelReadProbe {
        private Zone grasslands;
        private Zone destination;
        private Zone gridless;
        private Token large;
        private Token medium;
        private Token free;

        void install(Zone grasslands, Zone destination, Token large, Token pc) {
            this.grasslands = grasslands;
            this.destination = destination;
            this.large = large;
            large.setX(-93);
            large.setY(147);
            large.setAnchorX(7);
            large.setAnchorY(-9);
            large.setSnapToGrid(true);
            large.setFootprint(grasslands.getGrid(), grasslands.getGrid().getFootprints().stream()
                    .filter(footprint -> "Large".equals(footprint.getName())).findFirst().orElseThrow());
            medium = token(destination, large.getName(), Zone.Layer.TOKEN, Token.Type.PC);
            medium.setX(337);
            medium.setY(-251);
            medium.setSnapToScale(true);
            medium.setSnapToGrid(true);
            medium.setFootprint(destination.getGrid(), destination.getGrid().getFootprints().stream()
                    .filter(footprint -> "Medium".equals(footprint.getName())).findFirst().orElseThrow());
            gridless = ZoneFactory.createZone();
            gridless.setName("Console gridless");
            gridless.setGrid(new GridlessGrid());
            MapTool.getCampaign().putZone(gridless);
            free = token(gridless, "Console gridless token", Zone.Layer.TOKEN, Token.Type.NPC);
            free.setX(-32);
            free.setY(73);
            free.setWidth(29);
            free.setHeight(53);
            free.setAnchorX(3);
            free.setAnchorY(5);
            free.setSnapToScale(false);
            free.setSnapToGrid(false);
            installList(grasslands, 1, 4, entry(large, "13.11", true), entry(pc, "7 + Dex", false),
                    entry(large, null, false));
            installList(destination, 0, 2, entry(medium, "9", true));
            installList(gridless, -1, -1);
        }

        private TokenInitiativeDto entry(Token token, String state, boolean holding) {
            var entry = TokenInitiativeDto.newBuilder().setTokenId(token.getId().toString()).setHolding(holding);
            if (state != null) entry.setState(StringValue.of(state));
            return entry.build();
        }

        private void installList(Zone zone, int current, int round, TokenInitiativeDto... entries) {
            var dto = InitiativeListDto.newBuilder().setZoneId(zone.getId().toString()).setCurrent(current)
                    .setRound(round).setHideNpc(true).addAllTokens(java.util.List.of(entries)).build();
            var list = InitiativeList.fromDto(dto);
            list.setZone(zone);
            zone.setInitiativeList(list);
        }

        private Map<String, Object> read(Zone zone, Token token) {
            var bounds = token.getImageBounds(zone);
            var cell = zone.getGrid().convert(new ZonePoint(token.getX(), token.getY()));
            var list = zone.getInitiativeList();
            var entries = new ArrayList<Map<String, Object>>();
            for (var entry : list.getTokens()) {
                var row = new java.util.LinkedHashMap<String, Object>();
                row.put("holding", entry.isHolding());
                row.put("initiative", entry.getState());
                row.put("tokenId", entry.getId().toString());
                entries.add(row);
            }
            return Map.of("map", zone.getName(), "mapId", zone.getId().toString(), "tokenId", token.getId().toString(),
                    "pixels", java.util.List.of(bounds.x, bounds.y), "cells", java.util.List.of(cell.x, cell.y),
                    "size", token.isSnapToScale() ? token.getFootprint(zone.getGrid()).getName() : "",
                    "footprint", NativeSpatial.tokenFootprint(MapTool.getCampaign(), zone, token),
                    "initiative", Map.of("current", list.getCurrent(), "round", list.getRound(), "tokens", entries));
        }

        void snapshot(java.nio.file.Path path) throws java.io.IOException {
            Files.writeString(path, new com.google.gson.GsonBuilder().serializeNulls().create().toJson(Map.of(
                    "grasslands", read(grasslands, large), "destination", read(destination, medium),
                    "gridless", read(gridless, free),
                    "noInitiativeEntry", net.rptools.maptool.language.I18N.getText("macro.function.TokenInit.notOnList"))));
        }
    }

    private static final class DrawingZone extends Zone {
        private static final StackWalker STACK = StackWalker.getInstance();
        private int activeReads;
        private int inactiveReads;

        DrawingZone(Zone template) {
            super(template, true);
        }

        @Override
        public java.util.List<DrawnElement> getAllDrawnElements() {
            var getterClass = DrawingGetterFunctions.class.getName();
            if (STACK.walk(frames -> frames.anyMatch(frame -> getterClass.equals(frame.getClassName())))) {
                if (!java.awt.EventQueue.isDispatchThread() || MapTool.getFrame() != null
                        || java.awt.Window.getWindows().length != 0)
                    throw new AssertionError("Drawing access was not on the windowless model thread");
                if (NativeContext.currentZone() == this) activeReads++;
                else inactiveReads++;
            }
            return super.getAllDrawnElements();
        }
    }

    private static final class MovementHistoryProbe {
        private Zone home;
        private Zone history;
        private Token actor;

        void snapshot(java.nio.file.Path output, String action) throws ReflectiveOperationException {
            var client = MapTool.getCampaign();
            var server = MapTool.getServer().getCampaign();
            switch (action) {
                case "movement-history-before" -> {
                    home = NativeContext.currentZone();
                    history = ZoneFactory.createZone();
                    history.setName("History map");
                    history.setGrid(new SquareGrid());
                    history.getGrid().setSize(50);
                    history.getGrid().setOffset(10, 20);
                    history.setUnitsPerCell(5);
                    history.setAStarRounding(Zone.AStarRoundingOptions.NONE);
                    AppPreferences.movementMetric.set(WalkerMetric.ONE_TWO_ONE);
                    client.putZone(history);

                    actor = token(history, "History actor", Zone.Layer.TOKEN, Token.Type.PC);
                    actor.setSnapToGrid(true);
                    var path = new net.rptools.maptool.model.Path<CellPoint>();
                    var last = new CellPoint(2, 1, 3, 2);
                    last.setAStarCanceled(true);
                    path.appendWaypoint(new CellPoint(0, 0));
                    path.appendPartialPath(List.of(new CellPoint(1, 0), last));
                    actor.setLastPath(path);

                    var target = token(history, "History target", Zone.Layer.TOKEN, Token.Type.NPC);
                    target.setSnapToGrid(false);
                    target.setSnapToScale(false);
                    target.setWidth(20);
                    target.setHeight(20);
                    target.setX(65);
                    target.setY(25);

                    var free = token(history, "History free", Zone.Layer.TOKEN, Token.Type.PC);
                    free.setSnapToGrid(false);
                    free.setSnapToScale(false);
                    free.setWidth(20);
                    free.setHeight(20);
                    free.setX(170);
                    free.setY(170);
                    var pixelPath = new net.rptools.maptool.model.Path<ZonePoint>();
                    pixelPath.appendWaypoint(new ZonePoint(10, 30));
                    pixelPath.appendPartialPath(List.of(new ZonePoint(110, 30), new ZonePoint(110, 70)));
                    free.setLastPath(pixelPath);
                    token(history, "History unmoved", Zone.Layer.TOKEN, Token.Type.PC);
                    token(home, "History target", Zone.Layer.TOKEN, Token.Type.NPC);
                    server.putZone(Zone.fromDto(history.toDto()));
                    server.putZone(Zone.fromDto(home.toDto()));
                }
                case "movement-history-player" -> setChatActor(actor, Player.Role.PLAYER);
                case "movement-history-gm" -> setChatActor(null, Player.Role.GM);
                case "movement-history-ambiguous" -> home.putToken(Token.fromDto(actor.toDto()));
                case "movement-history-restored" -> home.removeToken(actor.getId());
                default -> {}
            }
            try {
                var current = NativeContext.currentZone();
                if (MapTool.getFrame() != null || java.awt.Window.getWindows().length != 0
                        || !java.awt.EventQueue.isDispatchThread()) {
                    throw new AssertionError("Expected a windowless native history probe on the EDT");
                }
                Files.writeString(output, new Gson().toJson(Map.of(
                        "current", current.getName(),
                        "actor", actor.getId().toString(),
                        "history", digest(history.toDto()),
                        "home", digest(home.toDto()),
                        "server", digest(server.getZone(history.getId()).toDto()),
                        "serverHome", digest(server.getZone(home.getId()).toDto()))));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static String digest(com.google.protobuf.Message model) {
            try {
                return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                        .digest(model.toByteArray()));
            } catch (java.security.NoSuchAlgorithmException failure) {
                throw new AssertionError(failure);
            }
        }

        private static void setChatActor(Token token, Player.Role role) throws ReflectiveOperationException {
            var type = net.rptools.maptool.client.ui.commandpanel.CommandPanel.TokenIdentity.class;
            var constructor = type.getDeclaredConstructor(Token.class);
            constructor.setAccessible(true);
            var identity = MapTool.class.getDeclaredField("headlessChatIdentity");
            identity.setAccessible(true);
            identity.set(null, constructor.newInstance(token));
            MapTool.getPlayer().setRole(role);
        }
    }

    private static final class RegistrationProbe {
        private final java.nio.file.Path root;
        private final List<Map<String, String>> events = new ArrayList<>();
        private final java.util.Queue<Map<String, Object>> wire = new java.util.concurrent.ConcurrentLinkedQueue<>();

        RegistrationProbe(java.nio.file.Path root) {
            this.root = root;
        }

        @Subscribe public void added(net.rptools.maptool.model.zones.ZoneAdded event) {
            var zone = event.zone();
            var serverZone = MapTool.getServer().getCampaign().getZone(zone.getId());
            record(serverZone == zone ? "server-add" : "client-add", zone);
        }

        @Subscribe public void removed(net.rptools.maptool.model.zones.ZoneRemoved event) {
            record("removed", event.zone());
        }

        @Subscribe public void loading(net.rptools.maptool.client.events.ZoneLoading event) {
            record("loading", event.zone());
        }

        @Subscribe public void activated(net.rptools.maptool.client.events.ZoneActivated event) {
            record("activated", event.zone());
        }

        @Subscribe public void loaded(net.rptools.maptool.client.events.ZoneLoaded event) {
            record("loaded", event.zone());
            try {
                if (!Files.deleteIfExists(root.resolve("hold-registration-loaded"))) return;
                try (var watcher = root.getFileSystem().newWatchService()) {
                    root.register(watcher, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
                    signal(root, "registration-loaded-held");
                    var release = root.resolve("release-registration-loaded");
                    while (!Files.exists(release)) {
                        var key = watcher.poll(8, java.util.concurrent.TimeUnit.SECONDS);
                        if (key == null) throw new AssertionError("Fixture did not release the loaded event");
                        key.reset();
                    }
                }
            } catch (java.io.IOException | InterruptedException failure) {
                throw new AssertionError("Fixture could not observe the owner admission boundary", failure);
            }
        }

        private void record(String kind, Zone zone) {
            if (!java.awt.EventQueue.isDispatchThread()) throw new AssertionError("Zone event outside the EDT");
            events.add(Map.of("type", kind, "id", zone.getId().toString()));
        }

        private void observeServer() {
            try {
                var server = MapTool.getServer();
                var field = server.getClass().getDeclaredField("router");
                field.setAccessible(true);
                var router = field.get(server);
                var clientsField = router.getClass().getDeclaredField("clients");
                clientsField.setAccessible(true);
                var clients = (Map<?, ?>) clientsField.get(router);
                if (clients.size() != 1) throw new AssertionError("Expected one disposable personal connection");
                var connection = (net.rptools.clientserver.simple.connection.Connection) clients.values().iterator().next();
                connection.addMessageHandler((connectionId, bytes) -> {
                    try {
                        var msg = net.rptools.maptool.server.proto.Message.parseFrom(bytes);
                        switch (msg.getMessageTypeCase()) {
                            case PUT_ZONE_MSG -> wire.add(Map.of("type", "put", "id", msg.getPutZoneMsg().getZone().getId()));
                            case REMOVE_ZONE_MSG -> wire.add(Map.of("type", "remove", "id", msg.getRemoveZoneMsg().getZoneGuid()));
                            case UPDATE_INITIATIVE_MSG -> wire.add(Map.of("type", "initiative",
                                    "id", msg.getUpdateInitiativeMsg().getList().getZoneId()));
                            case UPDATE_PLAYER_STATUS_MSG -> {
                                var status = msg.getUpdatePlayerStatusMsg();
                                wire.add(Map.of("type", "player", "id", status.getZoneGuid(), "loaded", status.getLoaded()));
                            }
                            default -> {}
                        }
                    } catch (com.google.protobuf.InvalidProtocolBufferException failure) {
                        throw new AssertionError(failure);
                    }
                });
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError("Could not observe the native personal server connection", failure);
            }
        }

        void snapshot(java.nio.file.Path output, String action) {
            var client = MapTool.getCampaign();
            var server = MapTool.getServer().getCampaign();
            var details = new java.util.LinkedHashMap<String, Object>();
            if (action.equals("zone-registration-before")) {
                new MapToolEventBus().getMainEventBus().register(this);
                observeServer();
            } else if (action.equals("zone-registration-keep-grasslands")) {
                var zone = NativeContext.currentZone();
                var created = token(zone, "Keep Grasslands", Zone.Layer.TOKEN, Token.Type.NPC);
                server.getZone(zone.getId()).putToken(Token.fromDto(created.toDto()));
            } else if (action.equals("zone-registration-seed-copy")) {
                var zone = NativeContext.zoneByName("Inactive source");
                var asset = NativeContext.currentZone().getAllAssetIds().iterator().next();
                var source = new Token("Fog and light", asset);
                source.setLayer(Zone.Layer.TOKEN);
                source.setType(Token.Type.PC);
                zone.putToken(source);
                source.setExposedAreaGUID(new GUID());
                var light = client.getLightSources().getCategories().iterator().next().lights().iterator().next();
                source.addLightSource(light.getId());
                zone.exposeArea(new java.awt.geom.Area(new java.awt.Rectangle(12, 15, 20, 25)), source);
                var initiative = zone.getInitiativeList();
                initiative.setZone(null);
                var entry = initiative.insertToken(0, source);
                entry.setHolding(true);
                entry.setState("Ready to act");
                initiative.setCurrent(0);
                initiative.setRound(3);
                initiative.setZone(zone);
                var shape = new ShapeDrawable(new GUID(), new java.awt.Rectangle(12, 15, 20, 25), false);
                shape.setName("Copy drawing");
                zone.addDrawable(new DrawnElement(shape, new Pen()));
                server.putZone(Zone.fromDto(zone.toDto()));
            } else if (action.equals("zone-registration-failed-send")) {
                var zone = new Zone(ZoneFactory.createZone()) {
                    @Override public net.rptools.maptool.server.proto.ZoneDto toDto() {
                        throw new IllegalStateException("Fixture rejected zone serialization");
                    }
                };
                zone.setName("Unsent registration");
                try {
                    MapTool.addZone(zone, false);
                    throw new AssertionError("Expected fixture send failure");
                } catch (IllegalStateException expected) {
                    details.put("failure", expected.getCause().getMessage());
                    details.put("partialId", zone.getId().toString());
                }
            }
            if (client == server || MapTool.getFrame() != null || java.awt.Window.getWindows().length != 0)
                throw new AssertionError("Expected separate windowless client and server models");
            details.put("client", client.getZones().stream().map(RegistrationProbe::zoneData).toList());
            details.put("server", server.getZones().stream().map(RegistrationProbe::zoneData).toList());
            details.put("events", events);
            details.put("wire", List.copyOf(wire));
            details.put("active", NativeContext.currentZone().getId().toString());
            var player = MapTool.getPlayer();
            details.put("playerZone", player.getZoneId().toString());
            details.put("playerLoaded", player.getLoaded());
            var roster = MapTool.getPlayerList().getFirst();
            details.put("rosterZone", roster.getZoneId().toString());
            details.put("rosterLoaded", roster.getLoaded());
            try {
                Files.writeString(output, new Gson().toJson(details));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static Map<String, Object> zoneData(Zone zone) {
            var data = new java.util.LinkedHashMap<String, Object>(mapMetadata(zone));
            var grid = zone.getGrid();
            data.put("gridOffset", List.of(grid.getOffsetX(), grid.getOffsetY()));
            data.put("units", zone.getUnitsPerCell());
            data.put("assets", zone.getAllAssetIds().stream().map(Object::toString).sorted().toList());
            data.put("tokenIds", zone.getAllTokens().stream().map(t -> t.getId().toString()).toList());
            data.put("lights", zone.getAllTokens().stream().map(t -> t.getLightSources().stream()
                    .map(light -> light.getId().toString()).toList()).toList());
            data.put("background", switch (zone.getBackgroundPaint()) {
                case DrawableColorPaint color -> Integer.toHexString(color.getColor());
                case net.rptools.maptool.model.drawing.DrawableTexturePaint texture -> texture.getAssetId().toString();
                default -> "other";
            });
            data.put("drawingIds", zone.getAllDrawnElements().stream()
                    .map(d -> d.getDrawable().getId().toString()).toList());
            data.put("fogKeys", zone.getExposedAreaMetaData().keySet().stream().map(Object::toString).sorted().toList());
            data.put("copiedExposure", zone.getExposedAreaMetaData().values().stream()
                    .anyMatch(m -> m.getExposedAreaHistory().contains(18, 20)));
            var initiative = zone.getInitiativeList().toDto();
            data.put("initiative", Map.of("zone", initiative.getZoneId(), "round", initiative.getRound(),
                    "current", initiative.getCurrent(), "entries", initiative.getTokensList().stream()
                    .map(entry -> Map.of("token", entry.getTokenId(), "holding", entry.getHolding(),
                            "state", entry.getState().getValue())).toList()));
            return data;
        }
    }

    private static Map<String, Object> mapMetadata(Zone zone) {
        return Map.of("id", zone.getId().toString(), "name", zone.getName(),
                "displayName", zone.getDisplayName(), "visible", zone.isVisible(),
                "vision", zone.getVisionType().toString(), "gridSize", zone.getGrid().getSize(),
                "tokens", zone.getAllTokens().size());
    }

    private static void mapMetadataSnapshot(java.nio.file.Path output, boolean install) {
        try {
            var client = MapTool.getCampaign();
            var server = MapTool.getServer().getCampaign();
            if (install) {
                var zone = ZoneFactory.createZone();
                zone.setName("Console metadata map");
                zone.setPlayerAlias("Original display");
                zone.setVisible(true);
                zone.getGrid().setSize(75);
                client.putZone(zone);
                server.putZone(Zone.fromDto(zone.toDto()));
            }
            if (client == server || !java.awt.EventQueue.isDispatchThread()
                    || MapTool.getFrame() != null || java.awt.Window.getWindows().length != 0) {
                throw new AssertionError("Expected separate windowless client and server models on the EDT");
            }
            Files.writeString(output, new Gson().toJson(Map.of(
                    "active", NativeContext.currentZone().getId().toString(),
                    "client", client.getZones().stream().map(StartupControlProbe::mapMetadata).toList(),
                    "server", server.getZones().stream().map(StartupControlProbe::mapMetadata).toList())));
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static final class DrawingOracle extends DrawingFunctions {
        private final GUID sharedDrawing = new GUID();
        private final GUID grasslandsOnly = new GUID();
        private DrawingZone destination;
        private final GUID batchTarget = new GUID();
        private final GUID batchPeer = new GUID();
        private Zone batchMap;
        private Zone serverBatchMap;
        private Zone activeMap;
        private int serverAdds;
        private int serverRemoves;

        DrawingOracle() {
            super(2, 2);
        }

        void install(java.nio.file.Path root, Zone grasslands, DrawingZone destination)
                throws java.io.IOException, net.rptools.parser.ParserException {
            this.destination = destination;
            addDrawing(grasslands, sharedDrawing, false);
            addDrawing(destination, sharedDrawing, true);
            addDrawing(grasslands, grasslandsOnly, false);
            Files.writeString(root.resolve("drawing-baseline.json"), new Gson().toJson(Map.of(
                    "sharedId", sharedDrawing.toString(), "grasslandsOnlyId", grasslandsOnly.toString(),
                    "grasslands", expected(grasslands), "destination", expected(destination))));
        }

        void batchSnapshot(java.nio.file.Path output, boolean install) {
            try {
                if (install) {
                    activeMap = NativeContext.currentZone();
                    batchMap = ZoneFactory.createZone();
                    batchMap.setName("Console drawing batch");
                    addDrawing(activeMap, batchTarget, true);
                    addDrawing(batchMap, batchTarget, false);
                    addDrawing(batchMap, batchPeer, false);
                    var peer = batchMap.getAllDrawnElements().get(1);
                    peer.getPen().setThickness(7.5f);
                    MapTool.getCampaign().putZone(batchMap);
                    serverBatchMap = Zone.fromDto(batchMap.toDto());
                    MapTool.getServer().getCampaign().putZone(serverBatchMap);
                    new MapToolEventBus().getMainEventBus().register(this);
                }
                if (NativeContext.currentZone() != activeMap || !java.awt.EventQueue.isDispatchThread()
                        || MapTool.getFrame() != null || java.awt.Window.getWindows().length != 0) {
                    throw new AssertionError("Drawing fixture lost its active map or windowless model thread");
                }
                Files.writeString(output, new Gson().toJson(Map.of(
                        "mapName", batchMap.getName(), "mapId", batchMap.getId().toString(),
                        "activeMap", activeMap.getName(), "target", batchTarget.toString(),
                        "peer", batchPeer.toString(), "active", batchDrawings(activeMap),
                        "client", batchDrawings(batchMap), "server", batchDrawings(serverBatchMap),
                        "serverAdds", serverAdds, "serverRemoves", serverRemoves)));
            } catch (java.io.IOException | net.rptools.parser.ParserException failure) {
                throw new IllegalStateException("Drawing model snapshot failed", failure);
            }
        }

        private List<com.google.gson.JsonObject> batchDrawings(Zone zone) throws net.rptools.parser.ParserException {
            var result = new ArrayList<com.google.gson.JsonObject>();
            for (var element : zone.getAllDrawnElements()) {
                var info = getDrawingJSONInfo("fixture", zone, element.getDrawable().getId());
                info.addProperty("squareCap", element.getPen().getSquareCap());
                result.add(info);
            }
            return result;
        }

        @Subscribe
        public void drawingAdded(DrawableAdded change) {
            if (change.zone() == serverBatchMap) serverAdds++;
        }

        @Subscribe
        public void drawingRemoved(DrawableRemoved change) {
            if (change.zone() == serverBatchMap) serverRemoves++;
        }

        private void addDrawing(Zone map, GUID id, boolean second) {
            var bounds = second ? new java.awt.Rectangle(80, 35, 70, 20) : new java.awt.Rectangle(10, 15, 30, 40);
            var drawing = new ShapeDrawable(id, bounds, false);
            drawing.setName(second ? "Destination drawing" : "Grasslands drawing");
            drawing.setLayer(second ? Zone.Layer.GM : Zone.Layer.OBJECT);
            var pen = new Pen(new DrawableColorPaint(second ? java.awt.Color.BLUE : java.awt.Color.RED),
                    second ? 7.5f : 3.5f, second, !second);
            pen.setBackgroundPaint(new DrawableColorPaint(second ? java.awt.Color.YELLOW : java.awt.Color.GREEN));
            pen.setOpacity(second ? 0.5f : 0.25f);
            map.addDrawable(new DrawnElement(drawing, pen));
        }

        private Map<String, String> expected(Zone map) throws net.rptools.parser.ParserException {
            var pen = getPen("fixture", map, sharedDrawing);
            return Map.of(
                    "getDrawingLayer", getDrawable("fixture", map, sharedDrawing).getLayer().name(),
                    "getDrawingOpacity", Float.toString(pen.getOpacity()),
                    "getDrawingProperties", pen.toString(),
                    "getPenColor", paintToString(pen.getPaint()),
                    "getFillColor", paintToString(pen.getBackgroundPaint()),
                    "getDrawingEraser", pen.isEraser() ? "1" : "0",
                    "getPenWidth", Float.toString(pen.getThickness()),
                    "getLineCap", pen.getSquareCap() ? "1" : "0",
                    "getDrawingInfo", getDrawingJSONInfo("fixture", map, sharedDrawing).toString());
        }

        void snapshot(java.nio.file.Path output) {
            try {
                Files.writeString(output, new Gson().toJson(Map.of("activeReads", destination.activeReads,
                        "inactiveReads", destination.inactiveReads, "mapId", destination.getId().toString())));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }
    }

    private static final class DimensionToken extends Token {
        private final Zone owner;
        private int activeReads;
        private int inactiveReads;

        DimensionToken(Zone owner, String name, boolean snapped) {
            this.owner = owner;
            setName(name);
            setLayer(Zone.Layer.TOKEN);
            setType(Token.Type.NPC);
            setWidth(30);
            setHeight(18);
            setScaleX(1.5);
            setScaleY(2.0);
            setSnapToScale(snapped);
            owner.putToken(this);
        }

        @Override
        public ZoneRenderer getZoneRenderer() {
            throw new AssertionError("Dimension getter consulted a renderer");
        }

        @Override
        public java.awt.Rectangle getImageBounds(Zone zone) {
            if (zone != owner || owner.getToken(getId()) != this
                    || !java.awt.EventQueue.isDispatchThread() || MapTool.getFrame() != null
                    || java.awt.Window.getWindows().length != 0)
                throw new AssertionError("Dimension getter did not receive the exact windowless owning map");
            if (NativeContext.currentZone() == owner) activeReads++;
            else inactiveReads++;
            return super.getImageBounds(zone);
        }

        Map<String, Object> evidence(Zone otherMap) {
            var expected = super.getImageBounds(owner);
            var otherBounds = super.getImageBounds(otherMap);
            return Map.of("tokenId", getId().toString(), "mapId", owner.getId().toString(),
                    "width", expected.width, "height", expected.height,
                    "otherMapWidth", otherBounds.width, "otherMapHeight", otherBounds.height,
                    "activeReads", activeReads, "inactiveReads", inactiveReads);
        }

        java.awt.Rectangle modelBounds() {
            return super.getImageBounds(owner);
        }
    }

    public static class PropertyProbe {
        private final java.nio.file.Path root;
        private Zone map;
        private Zone serverMap;
        private DimensionToken clientToken;
        private DimensionToken destinationToken;
        private Token serverToken;
        private Zone temporaryMap;
        private Token temporaryToken;
        private int clientChanges;
        private int serverChanges;
        private int sharedSenderChanges;
        private int clientPanelChanges;
        private int serverPanelChanges;
        private GUID fixtureLight;
        private String campaignId;

        PropertyProbe(java.nio.file.Path root) {
            this.root = root;
        }

        void install(Zone map, DimensionToken token) {
            this.map = map;
            clientToken = token;
            clientToken.setProperty("ConsoleProbe", "before");
            clientToken.setProperty("KeepMe", "unrelated");
            var serverCampaign = MapTool.getServer().getCampaign();
            campaignId = serverCampaign.getId().toString();
            serverMap = serverCampaign.getZone(map.getId());
            serverToken = Token.fromDto(clientToken.toDto());
            serverMap.putToken(serverToken);
            if (serverCampaign == MapTool.getCampaign() || serverMap == map || serverToken == clientToken)
                throw new AssertionError("Expected distinct client and server models");
            new MapToolEventBus().getMainEventBus().register(this);
        }

        @Subscribe
        public void changed(TokensChanged change) {
            if (change.zone() == map && change.tokens().stream().anyMatch(token -> token == clientToken)) {
                clientChanges++;
                if (StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                        frame.getClassName().equals("net.rptools.maptool.client.ServerCommandClientImpl")
                        && frame.getMethodName().equals("updateTokenProperty"))))
                    sharedSenderChanges++;
            }
            if (change.zone() == serverMap && change.tokens().stream().anyMatch(token -> token == serverToken)) {
                serverChanges++;
                signal(root, "server-property-applied");
            }
        }

        @Subscribe
        public void panelChanged(TokenPanelChanged change) {
            if (change.token() == clientToken) clientPanelChanges++;
            if (change.token() == serverToken) serverPanelChanges++;
        }

        void sharedUpdateSnapshot(java.nio.file.Path path) {
            var result = Map.of(
                    "activeMap", NativeContext.currentZone().getId().toString(),
                    "client", sharedFields(clientToken), "server", sharedFields(serverToken),
                    "clientChanges", clientChanges, "serverChanges", serverChanges,
                    "senderChanges", sharedSenderChanges, "clientPanelChanges", clientPanelChanges,
                    "serverPanelChanges", serverPanelChanges, "ownerMap", map.getId().toString(),
                    "tokenId", clientToken.getId().toString());
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static Map<String, Object> sharedFields(Token token) {
            var dto = token.toDto().toBuilder().clearGmName().clearSpeechName().removeState("Dead").build();
            return Map.of("gmName", token.getGMName() == null ? "" : token.getGMName(),
                    "speechName", token.getSpeechName() == null ? "" : token.getSpeechName(),
                    "dead", Boolean.TRUE.equals(token.getState("Dead")),
                    "unrelated", java.util.Base64.getEncoder().encodeToString(dto.toByteArray()));
        }

        void sizeSnapshot(java.nio.file.Path path) {
            var active = NativeContext.currentZone();
            var result = Map.of(
                    "activeGrid", active.getGrid().getClass().getSimpleName(),
                    "ownerGrid", map.getGrid().getClass().getSimpleName(),
                    "client", sizeFields(map, clientToken), "server", sizeFields(serverMap, serverToken),
                    "clientChanges", clientChanges, "serverChanges", serverChanges,
                    "senderChanges", sharedSenderChanges);
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static Map<String, Object> sizeFields(Zone zone, Token token) {
            var grid = zone.getGrid();
            var footprint = token.getFootprint(grid);
            var dto = token.toDto().toBuilder()
                    .clearSnapToScale().removeSizeMap(grid.getClass().getName()).build();
            return Map.of("snapped", token.isSnapToScale(), "footprint", footprint.getName(),
                    "footprintId", footprint.getId().toString(), "default", grid.getDefaultFootprint().getName(),
                    "occupiedCells", token.getOccupiedCells(grid).size(), "tokenId", token.getId().toString(),
                    "mapId", zone.getId().toString(),
                    "unrelated", java.util.Base64.getEncoder().encodeToString(dto.toByteArray()));
        }

        void drawOrderSnapshot(java.nio.file.Path path, boolean prepare) {
            if (prepare) {
                for (int order : new int[]{-120, 120}) {
                    var peer = new Token();
                    peer.setName("Draw order peer " + order);
                    peer.setLayer(Zone.Layer.TOKEN);
                    peer.setZOrder(order);
                    map.putToken(peer);
                    serverMap.putToken(Token.fromDto(peer.toDto()));
                }
            }
            var active = NativeContext.currentZone();
            var result = Map.of(
                    "activeMap", active.getId().toString(), "activeOrder", orderEntries(active),
                    "client", orderFields(map, clientToken), "server", orderFields(serverMap, serverToken),
                    "clientChanges", clientChanges, "serverChanges", serverChanges,
                    "senderChanges", sharedSenderChanges);
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static List<Map<String, Object>> orderEntries(Zone zone) {
            return zone.getTokensFiltered(token -> true).stream()
                    .map(token -> Map.<String, Object>of("id", token.getId().toString(), "z", token.getZOrder()))
                    .toList();
        }

        private static Map<String, Object> orderFields(Zone zone, Token target) {
            var encode = java.util.Base64.getEncoder();
            var peers = new java.util.LinkedHashMap<String, String>();
            for (var token : zone.getTokensFiltered(token -> token != target))
                peers.put(token.getId().toString(), encode.encodeToString(token.toDto().toByteArray()));
            return Map.of("mapId", zone.getId().toString(), "tokenId", target.getId().toString(),
                    "z", target.getZOrder(), "first", zone.getSmallestZOrder(), "last", zone.getLargestZOrder(),
                    "order", orderEntries(zone), "peers", peers,
                    "unrelated", encode.encodeToString(target.toDto().toBuilder().clearZ().build().toByteArray()));
        }

        void barSnapshot(java.nio.file.Path path) {
            var result = Map.of(
                    "activeMap", NativeContext.currentZone().getId().toString(),
                    "client", barFields(map, clientToken), "server", barFields(serverMap, serverToken),
                    "clientChanges", clientChanges, "serverChanges", serverChanges,
                    "senderChanges", sharedSenderChanges);
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static Map<String, Object> barFields(Zone zone, Token token) {
            var dto = token.toDto();
            var state = dto.getStateMap().get("Health");
            var kind = state == null ? "absent" : state.hasBoolValue() ? "boolean" : "number";
            Object value = switch (kind) {
                case "boolean" -> state.getBoolValue();
                case "number" -> state.getDoubleValue();
                default -> "";
            };
            var unrelated = dto.toBuilder().removeState("Health").build();
            return Map.of("mapId", zone.getId().toString(), "tokenId", token.getId().toString(),
                    "kind", kind, "value", value,
                    "unrelated", java.util.Base64.getEncoder().encodeToString(unrelated.toByteArray()));
        }

        void bulkStateSnapshot(java.nio.file.Path path) {
            var result = Map.of(
                    "activeMap", NativeContext.currentZone().getId().toString(),
                    "client", bulkStateFields(map, clientToken, MapTool.getCampaign()),
                    "server", bulkStateFields(serverMap, serverToken, MapTool.getServer().getCampaign()),
                    "clientChanges", clientChanges, "serverChanges", serverChanges,
                    "senderChanges", sharedSenderChanges);
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static Map<String, Object> bulkStateFields(Zone zone, Token token,
                                                            net.rptools.maptool.model.Campaign campaign) {
            var names = campaign.getTokenStatesMap().keySet().stream().sorted().toList();
            var dto = token.toDto();
            var unchanged = dto.toBuilder();
            var states = new java.util.LinkedHashMap<String, Boolean>();
            for (var name : names) {
                var state = dto.getStateMap().get(name);
                if (state != null) {
                    if (!state.hasBoolValue()) throw new AssertionError("Non-Boolean campaign state " + name);
                    states.put(name, state.getBoolValue());
                }
                unchanged.removeState(name);
            }
            var bar = dto.getStateMap().get("Health");
            return Map.of("mapId", zone.getId().toString(), "tokenId", token.getId().toString(),
                    "definitions", names, "states", states,
                    "bar", bar != null && bar.hasDoubleValue() ? bar.getDoubleValue() : "",
                    "unrelated", java.util.Base64.getEncoder().encodeToString(unchanged.build().toByteArray()));
        }

        void flipSnapshot(java.nio.file.Path path) {
            var result = Map.of(
                    "activeMap", NativeContext.currentZone().getId().toString(),
                    "client", flipFields(map, clientToken), "server", flipFields(serverMap, serverToken),
                    "clientChanges", clientChanges, "serverChanges", serverChanges,
                    "senderChanges", sharedSenderChanges);
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static Map<String, Object> flipFields(Zone zone, Token token) {
            var unchanged = token.toDto().toBuilder().clearIsFlippedX().clearIsFlippedY().clearIsFlippedIso().build();
            return Map.of("mapId", zone.getId().toString(), "tokenId", token.getId().toString(),
                    "x", token.isFlippedX(), "y", token.isFlippedY(), "iso", token.getIsFlippedIso(),
                    "unrelated", java.util.Base64.getEncoder().encodeToString(unchanged.toByteArray()));
        }

        void dimensionWriteSnapshot(java.nio.file.Path path) {
            var active = NativeContext.currentZone();
            var reads = clientToken.evidence(active);
            var result = Map.of(
                    "activeMap", active.getId().toString(),
                    "activeReads", reads.get("activeReads"), "inactiveReads", reads.get("inactiveReads"),
                    "otherWidth", reads.get("otherMapWidth"), "otherHeight", reads.get("otherMapHeight"),
                    "client", dimensionWriteFields(map, clientToken, clientToken.modelBounds()),
                    "server", dimensionWriteFields(serverMap, serverToken, serverToken.getImageBounds(serverMap)),
                    "clientChanges", clientChanges, "serverChanges", serverChanges, "senderChanges", sharedSenderChanges);
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static Map<String, Object> dimensionWriteFields(Zone zone, Token token, java.awt.Rectangle bounds) {
            var unchanged = token.toDto().toBuilder().clearSnapToScale().clearScaleX().clearScaleY().build();
            return Map.of("mapId", zone.getId().toString(), "tokenId", token.getId().toString(),
                    "width", bounds.width, "height", bounds.height,
                    "imageWidth", token.getWidth(), "imageHeight", token.getHeight(),
                    "scaleX", token.getScaleX(), "scaleY", token.getScaleY(), "snapped", token.isSnapToScale(),
                    "unrelated", java.util.Base64.getEncoder().encodeToString(unchanged.toByteArray()));
        }

        void propertySchemaSnapshot(java.nio.file.Path path, boolean prepare) {
            var clientCampaign = MapTool.getCampaign();
            var serverCampaign = MapTool.getServer().getCampaign();
            if (prepare) {
                for (var campaign : List.of(clientCampaign, serverCampaign)) {
                    campaign.putTokenType("Console Compatibility", List.of(
                            new net.rptools.maptool.model.TokenProperty(
                                    "ConsoleProbe", null, false, false, false, "17")));
                }
            }
            var result = Map.of(
                    "activeMap", NativeContext.currentZone().getId().toString(),
                    "client", propertySchemaFields(map, clientToken, clientCampaign),
                    "server", propertySchemaFields(serverMap, serverToken, serverCampaign),
                    "clientChanges", clientChanges, "serverChanges", serverChanges,
                    "senderChanges", sharedSenderChanges);
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static Map<String, Object> propertySchemaFields(Zone zone, Token token,
                                                                net.rptools.maptool.model.Campaign campaign) {
            var raw = token.getProperty("ConsoleProbe");
            var fallback = token.getPropertyDefault("ConsoleProbe", campaign.getCampaignProperties());
            var unchanged = token.toDto().toBuilder().clearPropertyType();
            for (var key : token.toDto().getPropertiesMap().keySet())
                if (key.equalsIgnoreCase("ConsoleProbe")) unchanged.removeProperties(key);
            return Map.of("mapId", zone.getId().toString(), "tokenId", token.getId().toString(),
                    "type", token.getPropertyType(), "raw", raw != null ? raw : "",
                    "overridePresent", raw != null, "fallback", fallback != null ? fallback : "",
                    "unrelated", java.util.Base64.getEncoder().encodeToString(unchanged.build().toByteArray()));
        }

        void tokenLayoutSnapshot(java.nio.file.Path path) {
            var result = Map.of(
                    "activeMap", NativeContext.currentZone().getId().toString(),
                    "client", layoutFields(map, clientToken), "server", layoutFields(serverMap, serverToken),
                    "clientChanges", clientChanges, "serverChanges", serverChanges,
                    "senderChanges", sharedSenderChanges);
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static Map<String, Object> layoutFields(Zone zone, Token token) {
            var unchanged = token.toDto().toBuilder().clearTokenShape().clearSizeScale()
                    .clearAnchorX().clearAnchorY().clearSnapToGrid().build();
            return Map.of("mapId", zone.getId().toString(), "tokenId", token.getId().toString(),
                    "shape", token.getShape().name(), "scale", token.getSizeScale(),
                    "anchorX", token.getAnchorX(), "anchorY", token.getAnchorY(),
                    "snapToGrid", token.isSnapToGrid(),
                    "unrelated", java.util.Base64.getEncoder().encodeToString(unchanged.toByteArray()));
        }

        void updateFixtureCondition(String condition) {
            switch (condition) {
                case "role-player" -> MapTool.getPlayer().setRole(Player.Role.PLAYER);
                case "role-gm" -> MapTool.getPlayer().setRole(Player.Role.GM);
                case "light-attached" -> {
                    fixtureLight = new GUID();
                    clientToken.addLightSource(fixtureLight);
                }
                case "light-removed" -> clientToken.removeLightSource(fixtureLight);
                default -> throw new AssertionError(condition);
            }
            signal(root, condition + "-settled");
        }

        void prepareTarget(String scenario) {
            var campaign = MapTool.getCampaign();
            temporaryToken = Token.fromDto(clientToken.toDto());
            if ("ambiguous".equals(scenario)) {
                temporaryMap = NativeContext.zoneByName("Console destination");
                temporaryMap.putToken(temporaryToken);
            } else {
                temporaryMap = ZoneFactory.createZone();
                if ("owner-unavailable".equals(scenario))
                    temporaryToken.setId(new net.rptools.maptool.model.GUID());
                if ("retired-token".equals(scenario)) {
                    map.removeToken(clientToken.getId());
                    temporaryToken = clientToken;
                }
                temporaryMap.putToken(temporaryToken);
                NativeContext.installDetachedCampaign(campaign, temporaryMap);
            }
        }

        void snapshot(java.nio.file.Path path) {
            var result = new java.util.LinkedHashMap<String, Object>();
            result.put("campaignId", campaignId);
            result.put("mapId", serverMap.getId().toString());
            result.put("tokenId", serverToken.getId().toString());
            result.put("clientProperties", clientToken.toDto().getPropertiesMap());
            result.put("serverProperties", serverToken.toDto().getPropertiesMap());
            result.put("clientChanges", clientChanges);
            result.put("serverChanges", serverChanges);
            if (temporaryToken != null) {
                result.put("temporaryProperties", temporaryToken.toDto().getPropertiesMap());
                temporaryMap.removeToken(temporaryToken.getId());
                if (temporaryToken == clientToken) map.putToken(clientToken);
                temporaryToken = null;
                temporaryMap = null;
                NativeContext.installDetachedCampaign(MapTool.getCampaign(), map);
            }
            try {
                Files.writeString(path, new Gson().toJson(result));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        void dimensions(java.nio.file.Path path) {
            var evidence = Map.of("grasslands", clientToken.evidence(destinationToken.owner),
                    "destination", destinationToken.evidence(map),
                    "selectedOnGrasslands", NativeContext.selected(map).contains(clientToken));
            try {
                Files.writeString(path, new Gson().toJson(evidence));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }
    }

    private static final class MovementZone extends Zone {
        boolean failAfterPosition;

        MovementZone() {
            super(ZoneFactory.createZone(), true);
        }

        @Override
        public void tokenChanged(Token token) {
            if (failAfterPosition) {
                failAfterPosition = false;
                throw new IllegalStateException("Fixture failed after applying position");
            }
            super.tokenChanged(token);
        }
    }

    private static final class TokenMovementProbe {
        private final List<Token> actors = new ArrayList<>();
        private final List<Zone> zones = new ArrayList<>();
        private final List<String> changes = new ArrayList<>();
        private final java.util.Queue<Map<String, Object>> wire = new java.util.concurrent.ConcurrentLinkedQueue<>();
        private net.rptools.clientserver.simple.connection.DirectConnection.Pair observerLinks;
        private net.rptools.maptool.client.MapToolClient observer;
        private Zone home;

        private void install() throws Exception {
            home = NativeContext.currentZone();
            var campaign = MapTool.getCampaign();
            var server = MapTool.getServer();
            var grids = List.of(new SquareGrid(), new net.rptools.maptool.model.HexGridHorizontal(),
                    new net.rptools.maptool.model.IsometricGrid(), new GridlessGrid());
            for (var grid : grids) {
                var zone = new MovementZone();
                zone.setName(grid.getClass().getSimpleName());
                zone.setGrid(grid);
                grid.setSize(83);
                grid.setOffset(13, 29);
                var actor = token(zone, "Movement " + zone.getName(), Zone.Layer.TOKEN, Token.Type.PC);
                actor.setSnapToScale(grid.getCapabilities().isSnapToGridSupported());
                actor.setSnapToGrid(grid.getCapabilities().isSnapToGridSupported());
                if (grid instanceof SquareGrid) {
                    actor.setFootprint(grid, grid.getFootprints().stream()
                            .filter(footprint -> "Large".equals(footprint.getName())).findFirst().orElseThrow());
                }
                actor.setWidth(37);
                actor.setHeight(23);
                actor.setX(310);
                actor.setY(157);
                actor.setProperty("Movement sentinel", "unchanged");
                var history = new net.rptools.maptool.model.Path<ZonePoint>();
                history.appendWaypoint(new ZonePoint(17, 24));
                history.appendPartialPath(List.of(new ZonePoint(32, 61)));
                actor.setLastPath(history);
                var destination = grid.convert(new CellPoint(-2, 3));
                var wall = new java.awt.geom.Area(new java.awt.Rectangle(destination.x - 5, destination.y - 5, 200, 200));
                zone.updateMaskTopology(wall, false, Zone.TopologyType.MBL);
                zone.updateMaskTopology(wall, false, Zone.TopologyType.WALL_VBL);
                campaign.putZone(zone);
                server.getCampaign().putZone(Zone.fromDto(zone.toDto()));
                actors.add(actor);
                zones.add(zone);
            }
            var library = token(home, "Lib:movement-fixture-veto", Zone.Layer.TOKEN, Token.Type.NPC);
            library.setOwnedByAll(false);
            library.addOwner(MapTool.getPlayer().getName());
            var button = new net.rptools.maptool.model.MacroButtonProperties(1);
            button.setLabel("onTokenMove");
            button.setCommand("[h:setProperty('Movement sentinel','veto ran')][h:tokens.denyMove=1]");
            button.setAllowPlayerEdits(false);
            button.setTokenId(library);
            library.saveMacro(button);
            net.rptools.maptool.model.library.LibraryManager.reconcilePassiveTokens();
            var callbacks = new net.rptools.maptool.model.library.LibraryManager().getLegacyEventTargets("onTokenMove").join();
            if (callbacks.stream().noneMatch(lib -> "movement-fixture-veto".equalsIgnoreCase(lib.getNamespace().join()))) {
                throw new AssertionError("The native movement veto fixture was not discoverable");
            }
            var peer = new net.rptools.maptool.model.player.LocalPlayer("Movement fixture observer", Player.Role.GM, "");
            observerLinks = net.rptools.clientserver.simple.connection.DirectConnection.create("movement-observer");
            observer = new net.rptools.maptool.client.MapToolClient(server,
                    net.rptools.maptool.model.Campaign.fromDto(server.getCampaign().toDto()), peer, observerLinks.clientSide());
            var handler = new net.rptools.maptool.client.ClientMessageHandler(observer);
            // Apply the pinned desktop receive path to the peer without rebinding the primary Headless selection.
            var applyUpdate = handler.getClass().getDeclaredMethod("handle",
                    net.rptools.maptool.server.proto.UpdateTokenPropertyMsg.class);
            applyUpdate.setAccessible(true);
            observerLinks.clientSide().addMessageHandler((connectionId, bytes) -> {
                try {
                    var msg = net.rptools.maptool.server.proto.Message.parseFrom(bytes);
                    switch (msg.getMessageTypeCase()) {
                        case UPDATE_TOKEN_PROPERTY_MSG -> {
                            var update = msg.getUpdateTokenPropertyMsg();
                            if (update.getProperty().name().equals("setXY")) {
                                wire.add(Map.of("zone", update.getZoneGuid(), "token", update.getTokenGuid(),
                                        "property", update.getProperty().name(),
                                        "point", update.getValuesList().stream().map(p -> p.getIntValue()).toList()));
                                applyUpdate.invoke(handler, update);
                            }
                        }
                        case START_TOKEN_MOVE_MSG, UPDATE_TOKEN_MOVE_MSG, STOP_TOKEN_MOVE_MSG, PUT_TOKEN_MSG ->
                                wire.add(Map.of("unexpected", msg.getMessageTypeCase().name()));
                        default -> {}
                    }
                } catch (com.google.protobuf.InvalidProtocolBufferException | ReflectiveOperationException failure) {
                    throw new AssertionError(failure);
                }
            });
            observerLinks.clientSide().open();
            observerLinks.serverSide().open();
            server.addLocalConnection(observerLinks.serverSide(), peer);
            new MapToolEventBus().getMainEventBus().register(this);
        }

        void snapshot(java.nio.file.Path output, String action) {
            try {
                switch (action) {
                    case "token-movement-before" -> install();
                    case "token-movement-role-player" -> MovementHistoryProbe.setChatActor(null, Player.Role.PLAYER);
                    case "token-movement-role-gm" -> MovementHistoryProbe.setChatActor(null, Player.Role.GM);
                    case "token-movement-duplicate" -> home.putToken(Token.fromDto(actors.getFirst().toDto()));
                    case "token-movement-restore" -> home.removeToken(actors.getFirst().getId());
                    case "token-movement-inject" -> ((MovementZone) zones.getFirst()).failAfterPosition = true;
                    case "token-movement-close" -> {
                        observerLinks.clientSide().close();
                        observerLinks.serverSide().close();
                    }
                    default -> {}
                }
                if (!java.awt.EventQueue.isDispatchThread() || MapTool.getFrame() != null
                        || java.awt.Window.getWindows().length != 0) {
                    throw new AssertionError("Movement left the windowless EDT");
                }
                var records = new ArrayList<Map<String, Object>>();
                for (int i = 0; i < zones.size(); i++) {
                    var zone = zones.get(i);
                    var actor = actors.get(i);
                    var id = actor.getId();
                    var grid = zone.getGrid();
                    var cell = grid.convert(new CellPoint(-2, 3));
                    var aligned = grid.convert(new CellPoint(4, 2));
                    var bounds = actor.getImageBounds(zone);
                    var peerToken = observer.getCampaign().getZone(zone.getId()).getToken(id);
                    records.add(Map.of("id", id.toString(), "map", zone.getName(), "zone", zone.getId().toString(),
                            "offset", List.of(bounds.x - actor.getX(), bounds.y - actor.getY()),
                            "targets", Map.of("cell", List.of(cell.x, cell.y), "aligned", List.of(aligned.x, aligned.y)),
                            "client", state(actor),
                            "server", state(MapTool.getServer().getCampaign().getZone(zone.getId()).getToken(id)),
                            "peer", state(peerToken), "mbl", zone.getMaskTopology(Zone.TopologyType.MBL).contains(cell.x + 1, cell.y + 1),
                            "footprint", actor.getFootprint(grid).getName()));
                }
                var decoy = home.getToken(actors.getFirst().getId());
                Files.writeString(output, new Gson().toJson(Map.of(
                        "active", NativeContext.currentZone().getId().toString(), "home", home.getId().toString(),
                        "actors", records, "changes", List.copyOf(changes), "wire", List.copyOf(wire),
                        "decoy", decoy == null ? List.of() : List.of(decoy.getX(), decoy.getY()),
                        "observerOpen", observerLinks.clientSide().isAlive() && observerLinks.serverSide().isAlive())));
            } catch (Exception failure) {
                throw new IllegalStateException("Could not inspect native movement fixture", failure);
            }
        }

        private static Map<String, Object> state(Token token) {
            return Map.of("point", List.of(token.getX(), token.getY()), "previous", List.of(token.getLastX(), token.getLastY()),
                    "history", java.util.Base64.getEncoder().encodeToString(token.toDto().getLastPath().toByteArray()),
                    "sentinel", token.getProperty("Movement sentinel"));
        }

        @Subscribe
        public void tokenChanged(TokensChanged event) {
            if (event.tokens().stream().noneMatch(token -> actors.stream().anyMatch(a -> a.getId().equals(token.getId()))))
                return;
            if (zones.stream().anyMatch(zone -> zone == event.zone())) changes.add("client");
            else if (MapTool.getServer().getCampaign().getZone(event.zone().getId()) == event.zone()) changes.add("server");
            else if (observer.getCampaign().getZone(event.zone().getId()) == event.zone()) changes.add("peer");
        }
    }

    private static final class ApplicationInfoProbe {
        private Zone home;
        private Zone hidden;

        void snapshot(java.nio.file.Path output, String action) {
            try {
                var client = MapTool.getCampaign();
                var server = MapTool.getServer().getCampaign();
                if ("application-info-before".equals(action)) {
                    home = NativeContext.currentZone();
                    hidden = ZoneFactory.createZone();
                    hidden.setName("Hidden application fixture");
                    hidden.setPlayerAlias("Hidden display name");
                    hidden.setVisible(false);
                    hidden.setUnitsPerCell(7);
                    hidden.setGrid(new SquareGrid());
                    hidden.getGrid().setSize(64);
                    hidden.getGrid().setOffset(13, 21);
                    token(hidden, "Lib:ApplicationFixture", Zone.Layer.GM, Token.Type.NPC)
                            .setProperty("libversion", "2.1-fixture");
                    token(hidden, "Image:ApplicationFixture", Zone.Layer.OBJECT, Token.Type.NPC);
                    client.putZone(hidden);
                    server.putZone(Zone.fromDto(hidden.toDto()));
                    server.putZone(Zone.fromDto(home.toDto()));
                }
                if (!java.awt.EventQueue.isDispatchThread() || MapTool.getFrame() != null
                        || java.awt.Window.getWindows().length != 0) {
                    throw new AssertionError("Application info left the windowless EDT");
                }
                var current = NativeContext.currentZone();
                var grid = current.getGrid();
                var encoder = java.util.Base64.getEncoder();
                Files.writeString(output, new Gson().toJson(Map.of(
                        "active", current.getId().toString(), "home", home.getId().toString(),
                        "hidden", hidden.getId().toString(), "name", current.getName(), "display", current.getDisplayName(),
                        "grid", List.of(grid.getSize(), grid.getOffsetX(), grid.getOffsetY(), current.getUnitsPerCell()),
                        "version", MapTool.getVersion(),
                        "client", client.getZones().stream().map(z -> encoder.encodeToString(z.toDto().toByteArray())).toList(),
                        "server", server.getZones().stream().map(z -> encoder.encodeToString(z.toDto().toByteArray())).toList())));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }
    }

    private static final class TokenLifecycleProbe {
        private Zone home;
        private Zone sourceMap;
        private Zone serverHome;
        private Zone serverSource;
        private Token source;
        private String assetId;
        private final List<String> added = new ArrayList<>();
        private final List<String> removed = new ArrayList<>();

        void snapshot(java.nio.file.Path output, String action) {
            try {
                if ("token-lifecycle-before".equals(action)) {
                    var asset = net.rptools.maptool.model.Asset.createImageAsset("Lifecycle fixture",
                            new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB));
                    net.rptools.maptool.model.AssetManager.putAsset(asset);
                    assetId = asset.getMD5Key().toString();
                    home = NativeContext.currentZone();
                    sourceMap = ZoneFactory.createZone();
                    sourceMap.setName("Lifecycle source");
                    sourceMap.setGrid(new SquareGrid());
                    sourceMap.getGrid().setSize(85);
                    sourceMap.getGrid().setOffset(10, 20);
                    source = token(sourceMap, "Lifecycle source token", Zone.Layer.TOKEN, Token.Type.NPC);
                    source.setImageAsset(null, asset.getMD5Key());
                    source.setExposedAreaGUID(new GUID());
                    source.setX(41);
                    source.setY(52);
                    source.setLabel("Preserved label");
                    source.setProperty("Lifecycle", "source data");
                    var decoy = token(home, source.getName(), Zone.Layer.TOKEN, Token.Type.NPC);
                    decoy.setLabel("Active map decoy");
                    // Match the exposure key on the destination to exercise the native copy collision check.
                    decoy.setExposedAreaGUID(source.getExposedAreaGUID());
                    MapTool.getCampaign().putZone(sourceMap);
                    var server = MapTool.getServer().getCampaign();
                    serverHome = Zone.fromDto(home.toDto());
                    serverSource = Zone.fromDto(sourceMap.toDto());
                    server.putZone(serverHome);
                    server.putZone(serverSource);
                    new MapToolEventBus().getMainEventBus().register(this);
                } else if ("token-lifecycle-duplicate".equals(action)) {
                    home.putToken(Token.fromDto(source.toDto()));
                } else if ("token-lifecycle-restored".equals(action)) {
                    home.removeToken(source.getId());
                }
                if (NativeContext.currentZone() != home || !java.awt.EventQueue.isDispatchThread()
                        || MapTool.getFrame() != null || java.awt.Window.getWindows().length != 0) {
                    throw new AssertionError("Lifecycle fixture lost the windowless active map");
                }
                var cell = home.getGrid().convert(new CellPoint(2, 3));
                Files.writeString(output, new Gson().toJson(Map.of(
                        "active", home.getId().toString(), "sourceMap", sourceMap.getId().toString(),
                        "sourceId", source.getId().toString(), "asset", assetId, "cell", List.of(cell.x, cell.y),
                        "client", List.of(tokens(home), tokens(sourceMap)),
                        "server", List.of(tokens(serverHome), tokens(serverSource)),
                        "serverAdds", added, "serverRemoves", removed)));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        private static List<Map<String, Object>> tokens(Zone zone) {
            return zone.getAllTokens().stream().map(token -> Map.<String, Object>of(
                    "id", token.getId().toString(), "name", token.getName(),
                    "label", java.util.Objects.toString(token.getLabel(), ""),
                    "asset", java.util.Objects.toString(token.getImageAssetId(), ""),
                    "property", java.util.Objects.toString(token.getProperty("Lifecycle"), ""),
                    "exposure", java.util.Objects.toString(token.getExposedAreaGUID(), ""),
                    "z", token.getZOrder(), "point", List.of(token.getX(), token.getY()))).toList();
        }

        @Subscribe
        public void tokensAdded(net.rptools.maptool.model.zones.TokensAdded event) {
            if (event.zone() == serverHome || event.zone() == serverSource) {
                event.tokens().forEach(token -> added.add(token.getId().toString()));
            }
        }

        @Subscribe
        public void tokensRemoved(net.rptools.maptool.model.zones.TokensRemoved event) {
            if (event.zone() == serverHome || event.zone() == serverSource) {
                event.tokens().forEach(token -> removed.add(token.getId().toString()));
            }
        }
    }

    public static void main(String[] args) {
        var root = java.nio.file.Path.of(System.getProperty("isolated.root"));
        var ready = new java.util.concurrent.atomic.AtomicBoolean();
        var populated = new java.util.concurrent.atomic.AtomicBoolean();
        var properties = new PropertyProbe(root);
        var drawings = new DrawingOracle();
        var registration = new RegistrationProbe(root);
        var movementHistory = new MovementHistoryProbe();
        var tokenLifecycle = new TokenLifecycleProbe();
        var tokenMovement = new TokenMovementProbe();
        var applicationInfo = new ApplicationInfoProbe();
        var model = new ModelReadProbe();
        System.setIn(new java.io.FilterInputStream(System.in) {
            @Override public int read(byte[] bytes, int offset, int length) throws java.io.IOException {
                int count = super.read(bytes, offset, length);
                if (count > 0 && !ready.get()) signal(root, "early-java-input");
                if (count > 0 && ready.get() && java.nio.file.Files.exists(root.resolve("populate-get-tokens"))
                        && populated.compareAndSet(false, true)) {
                    try {
                        java.awt.EventQueue.invokeAndWait(() -> {
                            var player = net.rptools.maptool.client.MapTool.getPlayer();
                            if (!player.isGM() || !"Anonymous User".equals(player.getName()))
                                throw new AssertionError("Expected the native local GM");
                            var zone = NativeContext.currentZone();
                            var npc = new DimensionToken(zone, "Console NPC", true);
                            properties.install(zone, npc);
                            NativeContext.selection(zone).addTokensToSelection(java.util.List.of(npc.getId()));
                            var pc = token(zone, "Console PC", Zone.Layer.GM, Token.Type.PC);
                            var object = token(zone, "Console object", Zone.Layer.OBJECT, Token.Type.NPC);
                            token(zone, "Lib:console-fixture", Zone.Layer.TOKEN, Token.Type.NPC);
                            var destination = new DrawingZone(ZoneFactory.createZone());
                            destination.setName("Console destination");
                            destination.getGrid().setSize(zone.getGrid().getSize() * 2);
                            MapTool.getCampaign().putZone(destination);
                            properties.destinationToken = new DimensionToken(destination, "Console free-size token", false);
                            try {
                                drawings.install(root, zone, destination);
                                var gson = new Gson();
                                var lines = gson.fromJson(Files.readString(root.resolve("native-lines.json")), String[].class);
                                var results = new ArrayList<String>();
                                for (var line : lines) results.add(MapTool.getParser().parseLine(line));
                                Files.writeString(root.resolve("native-expression.json"), gson.toJson(results));
                                Files.writeString(root.resolve("fixture-ids.json"), gson.toJson(Map.of(
                                        "npc", npc.getId().toString(), "pc", pc.getId().toString(),
                                        "object", object.getId().toString(), "destination", destination.getId().toString())));
                                MacroManager.executeMacro("/s get-tokens-chat-control [r: getTokens('|')]");
                            } catch (Exception failure) {
                                throw new IllegalStateException("Native chat expression comparison failed", failure);
                            }
                        });
                    } catch (ReflectiveOperationException | InterruptedException failure) {
                        throw fixtureFailure(root, failure);
                    }
                }
                if (count > 0 && ready.get() && Files.exists(root.resolve("token-fixture-action"))) {
                    var marker = root.resolve("token-fixture-action");
                    var action = Files.readString(marker);
                    Files.delete(marker);
                    try {
                        java.awt.EventQueue.invokeAndWait(() -> {
                            if (action.startsWith("snapshot-")) {
                                properties.snapshot(root.resolve(action + ".json"));
                            } else if (action.startsWith("file-new-snapshot-")) {
                                var nativeClient = MapTool.getClient();
                                var nativeServer = MapTool.getServer();
                                var selected = NativeContext.currentZone();
                                var player = MapTool.getPlayer();
                                var roster = MapTool.getPlayerList().getFirst();
                                var clientCampaign = nativeClient.getCampaign();
                                var serverCampaign = nativeServer.getCampaign();
                                var state = Map.of(
                                        "client", Map.of("id", clientCampaign.getId().toString(),
                                                "maps", clientCampaign.getZones().stream().map(z -> z.getId().toString()).toList(),
                                                "tokens", clientCampaign.getZones().stream().mapToInt(z -> z.getAllTokens().size()).sum()),
                                        "server", Map.of("id", serverCampaign.getId().toString(),
                                                "maps", serverCampaign.getZones().stream().map(z -> z.getId().toString()).toList(),
                                                "tokens", serverCampaign.getZones().stream().mapToInt(z -> z.getAllTokens().size()).sum()),
                                        "currentMap", selected.getId().toString(),
                                        "player", Map.of("name", player.getName(), "gm", player.isGM(),
                                                "loaded", player.getLoaded(), "zone", player.getZoneId().toString()),
                                        "roster", Map.of("name", roster.getName(), "gm", roster.isGM(),
                                                "loaded", roster.getLoaded(), "zone", roster.getZoneId().toString()),
                                        "personal", nativeServer.isPersonalServer(),
                                        "windows", java.awt.Window.getWindows().length);
                                try {
                                    Files.writeString(root.resolve(action + ".json"), new Gson().toJson(state));
                                } catch (java.io.IOException failure) {
                                    throw new java.io.UncheckedIOException(failure);
                                }
                            } else if (action.startsWith("shared-update-")) {
                                properties.sharedUpdateSnapshot(root.resolve(action + ".json"));
                            } else if (action.startsWith("token-size-")) {
                                properties.sizeSnapshot(root.resolve(action + ".json"));
                            } else if (action.startsWith("draw-order-")) {
                                properties.drawOrderSnapshot(root.resolve(action + ".json"), "draw-order-before".equals(action));
                            } else if (action.startsWith("token-bar-")) {
                                properties.barSnapshot(root.resolve(action + ".json"));
                            } else if (action.startsWith("bulk-state-")) {
                                properties.bulkStateSnapshot(root.resolve(action + ".json"));
                            } else if (action.startsWith("token-flip-")) {
                                properties.flipSnapshot(root.resolve(action + ".json"));
                            } else if (action.startsWith("dimension-write-")) {
                                properties.dimensionWriteSnapshot(root.resolve(action + ".json"));
                            } else if (action.startsWith("property-schema-")) {
                                properties.propertySchemaSnapshot(root.resolve(action + ".json"),
                                        "property-schema-before".equals(action));
                            } else if (action.startsWith("token-layout-")) {
                                properties.tokenLayoutSnapshot(root.resolve(action + ".json"));
                            } else if (action.startsWith("role-") || action.startsWith("light-")) {
                                properties.updateFixtureCondition(action);
                            } else if (action.startsWith("dimensions-")) {
                                properties.dimensions(root.resolve(action + ".json"));
                            } else if (action.startsWith("application-info-")) {
                                applicationInfo.snapshot(root.resolve(action + ".json"), action);
                            } else if (action.startsWith("token-movement-")) {
                                tokenMovement.snapshot(root.resolve(action + ".json"), action);
                            } else if (action.startsWith("token-lifecycle-")) {
                                tokenLifecycle.snapshot(root.resolve(action + ".json"), action);
                            } else if (action.startsWith("movement-history-")) {
                                try {
                                    movementHistory.snapshot(root.resolve(action + ".json"), action);
                                } catch (ReflectiveOperationException failure) {
                                    throw new IllegalStateException(failure);
                                }
                            } else if (action.startsWith("zone-registration-")) {
                                registration.snapshot(root.resolve(action + ".json"), action);
                            } else if (action.startsWith("map-metadata-")) {
                                mapMetadataSnapshot(root.resolve(action + ".json"), "map-metadata-before".equals(action));
                            } else if (action.startsWith("drawing-batch-")) {
                                drawings.batchSnapshot(root.resolve(action + ".json"),
                                        "drawing-batch-before".equals(action));
                            } else if ("drawing-observed".equals(action)) {
                                drawings.snapshot(root.resolve(action + ".json"));
                            } else if (action.startsWith("model-read-")) {
                                if ("model-read-baseline".equals(action)) {
                                    var home = properties.map;
                                    var pc = home.resolveToken("Console PC");
                                    model.install(home, drawings.destination, properties.clientToken, pc);
                                }
                                try {
                                    model.snapshot(root.resolve(action + ".json"));
                                } catch (java.io.IOException failure) {
                                    throw new java.io.UncheckedIOException(failure);
                                }
                            } else if ("spatial-filter-baseline".equals(action)) {
                                try {
                                    spatialFilterFixture(root.resolve(action + ".json"));
                                } catch (java.io.IOException failure) {
                                    throw new java.io.UncheckedIOException(failure);
                                }
                            } else if ("disconnect".equals(action)) {
                                MapTool.getClient().close();
                                if (MapTool.getClient().getConnection().isAlive())
                                    throw new AssertionError("Native connection remained open");
                            } else {
                                properties.prepareTarget(action);
                            }
                        });
                    } catch (ReflectiveOperationException | InterruptedException failure) {
                        throw fixtureFailure(root, failure);
                    }
                }
                if (count > 0 && ready.get() && Files.deleteIfExists(root.resolve("check-line-context"))) {
                    try {
                        java.awt.EventQueue.invokeAndWait(() -> {
                            try {
                                MapTool.getParser().getMacroName();
                                throw new AssertionError("Unexpected native macro frame between requests");
                            } catch (java.util.EmptyStackException expected) {
                                signal(root, "native-context-clean");
                            }
                        });
                    } catch (ReflectiveOperationException | InterruptedException failure) {
                        throw new java.io.IOException(failure);
                    }
                }
                if (count > 0 && ready.get() && java.nio.file.Files.deleteIfExists(root.resolve("clear-get-tokens-map"))) {
                    try {
                        java.awt.EventQueue.invokeAndWait(() -> NativeContext.installDetachedCampaign(
                                net.rptools.maptool.client.MapTool.getCampaign(), null));
                    } catch (ReflectiveOperationException | InterruptedException failure) {
                        throw new java.io.IOException(failure);
                    }
                }
                return count;
            }
        });
        var wire = System.out;
        System.setOut(new java.io.PrintStream(wire, true, java.nio.charset.StandardCharsets.UTF_8) {
            @Override public void write(byte[] bytes, int offset, int length) {
                var text = new String(bytes, offset, length, java.nio.charset.StandardCharsets.UTF_8);
                if (text.contains("\"event\":\"test_blank_roster_held\"")) signal(root, "startup-held");
                if (text.contains("\"event\":\"ready\"")) {
                    ready.set(true);
                    signal(root, "java-ready");
                }
                if (text.contains("\"event\":\"map_updated\"") && Files.exists(root.resolve("observe-map-metadata"))) {
                    try {
                        Files.writeString(root.resolve("map-metadata-events.jsonl"), text.strip() + "\n",
                                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                    } catch (java.io.IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                }
                if (text.contains("\"event\":\"presentation\"")) {
                    var data = JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("data");
                    if ("chat".equals(data.get("kind").getAsString())) {
                        var message = data.getAsJsonObject("details").get("message").getAsString();
                        var name = message.contains("get-tokens-chat-control") ? "native-chat" :
                                message.contains("hidden-console-message") ? "hidden-message" : null;
                        if (name != null) {
                            try {
                                Files.writeString(root.resolve(name), message);
                            } catch (java.io.IOException failure) {
                                throw new java.io.UncheckedIOException(failure);
                            }
                        }
                    }
                }
                super.write(bytes, offset, length);
            }
        });
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (net.rptools.maptool.client.MapTool.getClient() == null
                    && net.rptools.maptool.client.MapTool.getServer() == null
                    && net.rptools.maptool.client.MapTool.getCampaign() == null
                    && IsolatedNetworkGuard.offlineNetworkChecks() == 0
                    && IsolatedNetworkGuard.offlineProtectedWrites() == 0)
                signal(root, "native-cleanup");
        }));
        var fileNewDisconnect = new java.util.concurrent.atomic.AtomicBoolean();
        new MapToolEventBus().getMainEventBus().register(new Object() {
            @Subscribe public void activated(net.rptools.maptool.client.events.ZoneActivated event) {
                if (Files.exists(root.resolve("file-new-disconnect")) &&
                        fileNewDisconnect.compareAndSet(false, true)) {
                    java.awt.EventQueue.invokeLater(() -> MapTool.getClient().close());
                }
            }
        });
        OfflineLifecycleMonitor.main(args);
    }

    private static Token token(Zone zone, String name, Zone.Layer layer, Token.Type type) {
        var token = new Token();
        token.setName(name);
        token.setLayer(layer);
        token.setType(type);
        zone.putToken(token);
        return token;
    }

    private static java.io.IOException fixtureFailure(java.nio.file.Path root, Exception failure)
            throws java.io.IOException {
        var trace = new java.io.StringWriter();
        failure.printStackTrace(new java.io.PrintWriter(trace));
        Files.writeString(root.resolve("fixture-error.txt"), trace.toString());
        return new java.io.IOException(failure);
    }

    private static void signal(java.nio.file.Path root, String name) {
        try {
            java.nio.file.Files.writeString(root.resolve(name), "");
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }
}
"""


def wait_for_file(path, timeout=15):
    expiry = time.monotonic() + timeout
    while not path.exists():
        assert time.monotonic() < expiry, path.name
        time.sleep(0.025)


def write(child, line):
    child.stdin.write(line + "\n")
    child.stdin.flush()


def movement_history_batch(console_value, console_status, console, stage):
    results = {"calls": {}}

    def snapshot(label):
        action = "movement-history-" + label
        (stage / "token-fixture-action").write_text(action, encoding="utf-8")
        console_status()
        result = json.loads((stage / f"{action}.json").read_text(encoding="utf-8"))
        results[label] = result
        return result

    def expect(alias, arguments, expected, *, context="History actor", decode=str, tail=""):
        prefix = f"[h: switchToken('{context}')]" if context else ""
        actual = decode(console_value(f"{prefix}{tail}[r: {alias}({arguments})]"))
        assert actual == expected, (alias, arguments, actual, expected)
        results["calls"].setdefault(alias, []).append({"args": arguments, "value": actual})

    def reject(line):
        write(console, line)
        console_status()

    before = snapshot("before")
    assert before["current"] == "Grasslands"
    reject("getLastPath()")
    assert console_value("setCurrentMap('History map')") == "History map"

    pixels = [{"x": 10, "y": 20}, {"x": 60, "y": 20}, {"x": 110, "y": 70, "fail": 1}]
    cells = [{"x": 0, "y": 0}, {"x": 1, "y": 0}, {"x": 2, "y": 1, "fail": 1}]
    hit = [{"x": 60, "y": 20}]
    polygon = """'[{"x":66,"y":26},{"x":79,"y":26},{"x":79,"y":39},{"x":66,"y":39}]'"""
    explicit = """'[{"x":110,"y":70},{"x":60,"y":20}]'"""
    expect("getLastPath", "", pixels, decode=json.loads)
    expect("getLastPath", "0", cells, decode=json.loads)
    expect("movedOverPoints", polygon, hit, decode=json.loads)
    expect("movedOverPoints", f"{polygon}, {explicit}", hit, decode=json.loads)
    expect("movedOverToken", "'History target'", hit, decode=json.loads)
    expect("movedOverToken", f"'History target', {explicit}", hit, decode=json.loads)
    expect("getMoveCount", "", "10")
    expect("getMoveCount", "0", "10")
    expect("getMoveCount", "1", "1")
    expect("getMoveCount", "0, 1", "15")
    expect("getMoveCount", "1, 1", "1")
    expect("getLastPath", "0", [{"x": 10, "y": 30}, {"x": 110, "y": 30}, {"x": 110, "y": 70}],
           context="History free", decode=json.loads)
    expect("movedOverToken", "'History target'", [{"x1": 10, "y1": 30, "x2": None, "y2": None}, {"x1": None, "y1": None, "x2": 110, "y2": 30}],
           context="History free", decode=json.loads)
    expect("getMoveCount", "", "14", context="History free")
    expect("getLastPath", "", [], context="History unmoved", decode=json.loads)
    expect("getMoveCount", "", "0", context="History unmoved")
    expect("movedOverToken", "'History target'", [], context="History unmoved", decode=json.loads)

    reject("[h: switchToken('History actor')][r: movedOverToken('Absent history target')]")
    reject("[h: switchToken('History actor')][r: getLastPath('not numeric')]")
    snapshot("player")
    expect("getLastPath", "0", cells, context=None, decode=json.loads)
    expect("getMoveCount", "0, 1", "15", context=None)
    reject(f"movedOverPoints({polygon})")
    reject("movedOverToken('History target')")
    snapshot("gm")
    snapshot("ambiguous")
    reject("[h: switchToken('History actor')][r: getLastPath()]")
    snapshot("restored")

    expect("movedOverToken", "'History target'", hit, tail="[h: setCurrentMap('Grasslands')]", decode=json.loads)
    assert console_value("getCurrentMapID()")
    assert snapshot("after") == before
    return results


def zone_registration_batch(console_value, read_console_value, console_status, console, peer, stage):
    def snapshot(label):
        action = "zone-registration-" + label
        (stage / "token-fixture-action").write_text(action, encoding="utf-8")
        console_status()
        state = json.loads((stage / f"{action}.json").read_text(encoding="utf-8"))
        result[label] = state
        return state

    def reject(expression):
        write(console, expression)
        console_status()

    def agree(state):
        assert state["client"] == state["server"], state

    def same_player(state, active):
        assert state["active"] == state["playerZone"] == state["rosterZone"] == active, state
        assert state["playerLoaded"] and state["rosterLoaded"], state

    result = {}
    before = snapshot("before")
    agree(before)
    old, = before["client"]
    reject("""createMap('Unavailable', '{"map asset":"asset://00000000000000000000000000000000"}')""")
    assert snapshot("preflight-rejected") == before
    reject("copyMap('Absent map', 'Should not exist')")
    assert snapshot("lookup-rejected") == before
    (stage / "token-fixture-action").write_text("role-player", encoding="utf-8")
    console_status()
    reject("createMap('Untrusted creation')")
    reject("copyMap('Grasslands', 'Untrusted copy')")
    (stage / "token-fixture-action").write_text("role-gm", encoding="utf-8")
    console_status()
    assert snapshot("trust-rejected") == before
    (stage / "hold-registration-loaded").touch()
    write(console, "createMap('Grasslands')")
    try:
        wait_for_file(stage / "registration-loaded-held")
        for operation in ("list_maps", "get_status"):
            busy = peer.call(f"registration-held-{operation}", operation)["result"]
            assert busy["isError"] and busy["structuredContent"]["code"] == "runtime_busy", busy
        result["admissionWhileLoading"] = {"list_maps": "runtime_busy", "get_status": "runtime_busy"}
    finally:
        (stage / "release-registration-loaded").touch()
    new_id = read_console_value()
    replaced = snapshot("replaced-grasslands")
    agree(replaced)
    new, = replaced["client"]
    assert new_id != old["id"] and new_id == new["id"] and new["name"] == "Grasslands", replaced
    assert new["assets"] == old["assets"] and new["assets"] and new["gridSize"] == old["gridSize"]
    assert new["background"] == old["background"]
    same_player(replaced, new_id)
    new_events = [e["type"] for e in replaced["events"] if e["id"] == new_id]
    assert new_events.count("server-add") == 1, new_events
    assert [event for event in new_events if event != "server-add"] == [
        "client-add", "loading", "activated", "loaded"
    ], new_events
    assert [e["type"] for e in replaced["events"] if e["id"] == old["id"]] == ["removed", "removed"]
    assert replaced["wire"] == [{"type": "put", "id": new_id}, {"type": "remove", "id": old["id"]},
                                {"type": "player", "id": new_id, "loaded": False},
                                {"type": "player", "id": new_id, "loaded": True}], replaced["wire"]

    snapshot("keep-grasslands")
    source_id = console_value(
        """createMap('Inactive source', '{"display name":"Source alias","background paint":"#123456","grid":{"size":76,"units per cell":7,"x offset":3,"y offset":4}}')""")
    created = snapshot("created-inactive")
    agree(created)
    same_player(created, new_id)
    assert [row["id"] for row in created["client"]] == [new_id, source_id]
    source = created["client"][1]
    assert source["displayName"] == "Source alias" and source["gridSize"] == 76
    assert source["gridOffset"] == [3, 4] and source["units"] == 7
    assert not source["assets"] and source["background"] == "ff123456"

    seeded = snapshot("seed-copy")
    agree(seeded)
    source = seeded["client"][1]
    assert source["copiedExposure"] and len(source["drawingIds"]) == 1
    assert len(source["lights"]) == len(source["lights"][0]) == 1
    assert console_value(f"copyMap('{source_id}', 'Copied inactive')") == "Copied inactive"
    copied = snapshot("copied-inactive")
    agree(copied)
    same_player(copied, new_id)
    assert copied["client"][1] == source
    clone = copied["client"][2]
    assert clone["id"] not in [new_id, source_id]
    assert clone["name"] == "Copied inactive" and clone["displayName"] == source["displayName"]
    for field in ("gridSize", "gridOffset", "units", "assets", "background", "visible", "copiedExposure", "lights"):
        assert clone[field] == source[field], (field, clone, source)
    for field in ("tokenIds", "drawingIds", "fogKeys"):
        assert len(clone[field]) == len(source[field]) == 1 and clone[field] != source[field]
    assert clone["initiative"] == {
        "zone": clone["id"], "round": 3, "current": 0,
        "entries": [{"token": clone["tokenIds"][0], "holding": True, "state": "Ready to act"}],
    }, clone
    assert [e["type"] for e in copied["events"] if e["id"] == clone["id"]] == [
        "client-add", "server-add", "server-add"
    ], copied["events"]
    assert copied["wire"] == replaced["wire"] + [
        {"type": "put", "id": source_id}, {"type": "put", "id": clone["id"]}, {"type": "put", "id": clone["id"]}
    ], copied["wire"]

    failed = snapshot("failed-send")
    partial = failed["partialId"]
    assert partial in failed["failure"] and "inserted locally" in failed["failure"]
    assert failed["client"][:-1] == copied["client"] and failed["client"][-1]["id"] == partial
    assert failed["server"] == copied["server"]
    assert failed["events"] == copied["events"] and failed["wire"] == copied["wire"]
    same_player(failed, new_id)
    return result


def map_metadata_batch(console_value, console_status, console, stage, evidence):
    def snapshot(label):
        action = "map-metadata-" + label
        (stage / "token-fixture-action").write_text(action, encoding="utf-8")
        console_status()
        return json.loads((stage / f"{action}.json").read_text(encoding="utf-8"))

    def call(alias, arguments, expected, decode=str):
        result = decode(console_value(f"{alias}({arguments})"))
        assert result == expected, (alias, result, expected)
        results["calls"].setdefault(alias, []).append(result)

    def update_events():
        trace = stage / "map-metadata-events.jsonl"
        if not trace.exists():
            return []
        events = [json.loads(line) for line in trace.read_text(encoding="utf-8").splitlines()]
        return [event for event in events if event["event"] == "map_updated" and event["data"]["mapId"] == map_id]

    def settle(label, updates, active, event_count):
        deadline = time.monotonic() + 5
        while True:
            state = snapshot(label)
            if state == {"active": active, "client": updates, "server": updates} and len(update_events()) >= event_count:
                assert len(update_events()) == event_count, update_events()
                results[label] = state
                return
            assert time.monotonic() < deadline, (label, state, updates, update_events())
            time.sleep(0.05)

    def reject(expression, expected):
        log = evidence / "success.stderr.log"
        offset = log.stat().st_size
        write(console, expression)
        console_status()
        errors = [json.loads(line)["message"]
                  for line in log.read_bytes()[offset:].decode().splitlines()
                  if line.startswith('{"code":"native_function_failed"')]
        assert len(errors) == 1 and expected.lower() in errors[0].lower(), (expression, errors)
        return errors[0]

    (stage / "observe-map-metadata").touch()
    before = snapshot("before")
    assert before["client"] == before["server"]
    grass, target = before["client"]
    grass_id, map_id = grass["id"], target["id"]
    assert before["active"] == grass_id and target["name"] == "Console metadata map"
    quoted_id = f"'{map_id}'"
    results = {"before": before, "calls": {}}
    call("getCurrentMapID", "", grass_id)
    call("getMapVisible", quoted_id, "1")
    call("getMapDisplayName", "'Console metadata map'", "Original display")
    call("getMapName", "'Original display'", "Console metadata map")

    call("setMapName", "'Console metadata map', 'Renamed metadata map'", "Renamed metadata map")
    target |= {"name": "Renamed metadata map"}
    settle("renamed", [grass, target], grass_id, 1)
    call("getMapName", quoted_id, "Renamed metadata map")
    call("setMapDisplayName", quoted_id + ", 'Public metadata name'", "Public metadata name")
    target |= {"displayName": "Public metadata name"}
    settle("display", [grass, target], grass_id, 2)
    call("setMapDisplayName", quoted_id + ", 'Public metadata name'", "Public metadata name")
    settle("display-noop", [grass, target], grass_id, 2)
    call("getMapDisplayName", "'Renamed metadata map'", "Public metadata name")
    call("setMapVisible", f"0, {quoted_id}", "0")
    target |= {"visible": False}
    settle("hidden", [grass, target], grass_id, 3)
    call("getMapVisible", "'Renamed metadata map'", "0")
    call("getVisibleMapIDs", "'json'", [grass_id], json.loads)

    results["lookupError"] = reject("setMapName('Missing map fixture', 'Unused')", "find map")
    (stage / "token-fixture-action").write_text("role-player", encoding="utf-8")
    console_status()
    results["trustErrors"] = [
        reject(f"setMapName({quoted_id}, 'Denied')", "permission"),
        reject(f"setMapDisplayName({quoted_id}, 'Denied')", "permission"),
        reject(f"setMapVisible(1, {quoted_id})", "permission"),
        reject("setMapVision('night')", "permission"),
    ]
    (stage / "token-fixture-action").write_text("role-gm", encoding="utf-8")
    console_status()
    assert reject("setMapSelectButton(0)", "headless")
    settle("rejected", [grass, target], grass_id, 3)

    call("setCurrentMap", quoted_id, map_id)
    call("getCurrentMapID", "", map_id)
    call("getMapVisible", "", "0")
    call("setMapVisible", "1", "1")
    target |= {"visible": True}
    settle("shown", [grass, target], map_id, 4)
    call("getMapVision", "", target["vision"])
    results["invalidVision"] = reject("setMapVision('invalid')", "argument")
    for count, mode in enumerate(("night", "off", "day"), start=5):
        call("setMapVision", f"'{mode}'", "")
        target |= {"vision": mode.title()}
        settle(f"vision-{mode}", [grass, target], map_id, count)
        call("getMapVision", "", mode.title())

    call("setCurrentMap", f"'{grass_id}'", grass_id)
    settle("final", [grass, target], grass_id, 7)
    results["addressedMapEvents"] = update_events()
    return results


def drawing_batch(console_value, console_status, console, stage, evidence):
    def snapshot(label):
        action = "drawing-batch-" + label
        (stage / "token-fixture-action").write_text(action, encoding="utf-8")
        console_status()
        return json.loads((stage / f"{action}.json").read_text(encoding="utf-8"))

    def settled(label, matches):
        deadline = time.monotonic() + 5
        while True:
            state = snapshot(label)
            if matches(state):
                results[label] = state
                return state
            assert time.monotonic() < deadline, (label, state)
            time.sleep(0.05)

    def rejected(expression, expected):
        log = evidence / "success.stderr.log"
        offset = log.stat().st_size
        write(console, expression)
        console_status()
        errors = [json.loads(line)["message"]
                  for line in log.read_bytes()[offset:].decode().splitlines()
                  if line.startswith('{"code":"native_function_failed"')]
        assert len(errors) == 1 and expected.lower() in errors[0].lower(), errors
        return errors[0]

    before = snapshot("before")
    results = {"before": before, "calls": {}}
    target, peer = before["target"], before["peer"]
    map_name, map_id = before["mapName"], before["mapId"]
    named, addressed = f"'{map_name}', '{target}'", f"'{map_id}', '{target}'"

    def call(alias, arguments, expected, decode=str):
        value = decode(console_value(f"{alias}({arguments})"))
        assert value == expected, (alias, value, expected)
        results["calls"].setdefault(alias, []).append(value)

    assert before["client"] == before["server"]
    assert before["active"][0]["id"] == target
    original, other = before["client"]
    assert original["id"] == target and other["id"] == peer
    assert original["penWidth"] != other["penWidth"]
    call("findDrawings", f"'{map_name}', '*', 'json'", [target, peer], json.loads)
    call("movedOverDrawing", addressed + """, '[{"x":0,"y":25},{"x":100,"y":25}]'""",
         [{"x1": 0, "y1": 25}, {"x2": 100, "y2": 25}], json.loads)
    call("movedOverDrawing", addressed + """, '[{"x":0,"y":100},{"x":100,"y":100}]'""", [], json.loads)
    getter_checks = {
        "getDrawingLayer": ("layer", str),
        "getDrawingOpacity": ("opacity", float),
        "getPenColor": ("penColor", str),
        "getFillColor": ("fillColor", str),
        "getDrawingEraser": ("isEraser", int),
        "getPenWidth": ("penWidth", float),
        "getLineCap": ("squareCap", lambda value: bool(int(value))),
    }
    for alias, (field, decode) in getter_checks.items():
        call(alias, named, original[field], decode)
        call(alias, f"'{before['activeMap']}', '{target}'", before["active"][0][field], decode)
    call("getDrawingInfo", addressed, {key: val for key, val in original.items() if key != "squareCap"}, json.loads)
    pen = console_value(f"getDrawingProperties('{map_id}', '{peer}')")
    assert pen
    results["calls"]["getDrawingProperties"] = [pen]

    results["unknownMap"] = rejected(f"setPenWidth('Missing drawing fixture zone', '{target}', 20)", "map")
    (stage / "token-fixture-action").write_text("role-player", encoding="utf-8")
    console_status()
    results["untrustedSetter"] = rejected(f"setPenWidth({named}, 20)", "permission")
    results["untrustedMisc"] = rejected(f"refreshDrawing({named})", "permission")
    (stage / "token-fixture-action").write_text("role-gm", encoding="utf-8")
    console_status()
    assert snapshot("rejected") == before

    call("setDrawingProperties", addressed + f", getDrawingProperties('{map_id}', '{peer}')", "")
    call("getPenWidth", addressed, 7.5, float)
    copied = snapshot("copied")
    assert copied["client"][0]["penWidth"] == other["penWidth"]
    assert copied["server"] == before["server"]
    results["copied"] = copied
    call("setPenColor", named + ", '#123456'", "")
    call("setFillColor", addressed + ", '#654321'", "")
    call("setDrawingEraser", named + ", 1", "")
    call("setPenWidth", addressed + ", 9.5", "")
    call("setLineCap", named + ", 1", "")
    call("setDrawingName", addressed + ", 'Batch renamed'", "")
    local = snapshot("local")
    expected = original | {"penColor": "#123456", "fillColor": "#654321", "isEraser": 1,
                           "penWidth": 9.5, "squareCap": True, "name": "Batch renamed"}
    assert local["client"] == [expected, other], local
    assert local["server"] == before["server"]
    assert local["serverAdds"] == local["serverRemoves"] == 0
    call("findDrawings", f"'{map_id}', 'Batch renamed', 'json'", [target], json.loads)
    results["local"] = local

    call("refreshDrawing", named, "")
    server_pen = expected | {"name": original["name"]}
    refreshed = settled("refreshed", lambda state: state["server"] == [server_pen, other]
                        and state["serverAdds"] >= 1)
    assert refreshed["client"] == [expected, other], refreshed
    call("setDrawingOpacity", addressed + ", 42", "")
    expected |= {"opacity": 0.42}
    server_pen |= {"opacity": 0.42}
    opacity = settled("opacity", lambda state: state["server"] == [server_pen, other]
                      and state["client"] == [expected, other])
    assert opacity["serverAdds"] > refreshed["serverAdds"]

    call("bringDrawingToFront", named, "")
    settled("front", lambda state: state["client"] == state["server"] == [other, expected])
    call("sendDrawingToBack", addressed, "")
    settled("back", lambda state: state["client"] == state["server"] == [expected, other])
    call("setDrawingLayer", named + ", 'GM'", "GM")
    on_gm = expected | {"layer": "GM"}
    layer = settled("layer", lambda state: len(state["client"]) == len(state["server"]) == 2
                    and on_gm in state["client"] and on_gm in state["server"])
    assert other in layer["client"] and other in layer["server"]
    call("removeDrawing", addressed, "")
    removed = settled("removed", lambda state: state["client"] == state["server"] == [other])
    assert removed["serverRemoves"] > layer["serverRemoves"] and removed["active"] == before["active"]
    return results


def native_line_result(console, evidence, expression):
    log = evidence / "success.stderr.log"
    offset = log.stat().st_size
    write(console, expression)
    write(console, "get_status")
    result = []
    while line := console.stdout.readline():
        if line.startswith("{"):
            try:
                response = json.loads(line)
            except json.JSONDecodeError:
                response = None
            if isinstance(response, dict) and response.get("event") == "runtime_event":
                continue
            if isinstance(response, dict) and response.get("result", {}).get("state") == "ApplicationReady":
                break
        result.append(line.rstrip("\r\n"))
    else:
        raise AssertionError("Console closed before the native line settled")
    errors = [json.loads(line)["message"]
              for line in log.read_bytes()[offset:].decode().splitlines()
              if line.startswith('{"code":"native_function_failed",')]
    return result, errors


def drawing_presentation_batch(console_value, console_status, console, stage, evidence):
    def snapshot(label):
        action = "drawing-batch-" + label
        (stage / "token-fixture-action").write_text(action, encoding="utf-8")
        console_status()
        return json.loads((stage / f"{action}.json").read_text(encoding="utf-8"))

    def execute(expression):
        return native_line_result(console, evidence, expression)

    def value(expression):
        result, errors = execute(expression)
        assert len(result) == 1 and not errors, (expression, result, errors)
        return result[0]

    def canonical(value):
        return {row["id"]: row for row in value}

    def role(name):
        (stage / "token-fixture-action").write_text("role-" + name, encoding="utf-8")
        console_status()

    before = snapshot("before")
    assert before["client"] == before["server"]
    name, map_id = before["mapName"], before["mapId"]
    assert console_value("shape.create('Native box', 'OBJECT', 0, 'rectangle', 'x=40;y=60;w=32;h=24')") == "Native box"
    assert console_value("shape.create('Native ellipse', 'GM', 0, 'ellipse', 'x=8;y=20;w=48;h=36')") == "Native ellipse"
    assert json.loads(console_value("shape.list('json')")) == ["Native box", "Native ellipse"]

    original_status = console_value("getTextLabelStatus()")
    assert original_status in ("show", "hide")
    box_expression = f"shape.draw('Native box', '{name}')"
    ellipse_expression = f"shape.draw('Native ellipse', '{map_id}', 'foreground=#123456,width=6', ',')"
    _, missing_shape = execute(f"shape.draw('Unknown fixture shape', '{name}')")
    _, missing_map = execute("shape.draw('Native box', 'Unknown fixture map')")
    assert snapshot("rejected") == before
    box_result = execute(box_expression)
    label_result = execute("hideTextLabels()")
    assert not box_result[1] and len(box_result[0]) == 1 and not label_result[1], (
        box_result, label_result, missing_shape, missing_map)
    box_id = box_result[0][0]
    assert label_result[0] == [""] and console_value("getTextLabelStatus()") == "hide"
    role("player")
    assert value("showTextLabels()") == "" and console_value("getTextLabelStatus()") == "show"
    if original_status == "hide":
        assert value("hideTextLabels()") == ""
    assert console_value("getTextLabelStatus()") == original_status
    role("gm")
    assert len(missing_shape) == len(missing_map) == 1
    assert "Unknown fixture shape" in missing_shape[0] and "Unknown fixture map" in missing_map[0]
    ellipse_id = value(ellipse_expression)
    assert box_id and ellipse_id and box_id != ellipse_id

    deadline = time.monotonic() + 5
    while True:
        after = snapshot("published")
        client, server = canonical(after["client"]), canonical(after["server"])
        if client == server and {box_id, ellipse_id} <= server.keys():
            break
        assert time.monotonic() < deadline, after
        time.sleep(0.05)
    assert after["active"] == before["active"]
    assert after["serverAdds"] - before["serverAdds"] == 2
    assert after["serverRemoves"] == before["serverRemoves"]
    assert {k: v for k, v in server.items() if k not in (box_id, ellipse_id)} == canonical(before["server"])
    assert server[box_id]["name"] == "Native box" and server[box_id]["layer"] == "OBJECT"
    assert server[box_id]["bounds"] == {"x": 40, "y": 60, "width": 32, "height": 24}
    assert server[ellipse_id]["name"] == "Native ellipse" and server[ellipse_id]["layer"] == "GM"
    assert server[ellipse_id]["bounds"] == {"x": 8, "y": 20, "width": 48, "height": 36}
    assert server[ellipse_id]["penWidth"] == 6 and server[ellipse_id]["penColor"].lower() == "#123456"
    assert console_value(f"getDrawingLayer('{map_id}', '{ellipse_id}')") == "GM"
    return dict(before=before, after=after, rejected=[missing_shape[0], missing_map[0]],
                box=box_id, ellipse=ellipse_id, originalLabelStatus=original_status)


def token_lifecycle_batch(console_status, console, stage, evidence):
    def action(name):
        (stage / "token-fixture-action").write_text(name, encoding="utf-8")
        console_status()

    def snapshot(label):
        name = "token-lifecycle-" + label
        action(name)
        return json.loads((stage / f"{name}.json").read_text(encoding="utf-8"))

    def call(alias, arguments, error=None):
        result, errors = native_line_result(console, evidence, f"{alias}({arguments})")
        if error is not None:
            assert not result and len(errors) == 1 and error.lower() in errors[0].lower(), (alias, result, errors)
            return errors[0]
        assert len(result) == 1 and not errors, (alias, result, errors)
        return result[0]

    def json_arg(value):
        return "'" + json.dumps(value, separators=(",", ":")) + "'"

    def settled(label, added, removed=()):
        deadline = time.monotonic() + 5
        while True:
            state = snapshot(label)
            if state["client"] == state["server"] and state["serverAdds"] == added \
                    and state["serverRemoves"] == list(removed):
                return state
            assert time.monotonic() < deadline, (label, state)
            time.sleep(0.05)

    before = snapshot("before")
    assert before["client"] == before["server"]
    source_id, source_map = before["sourceId"], before["sourceMap"]
    seeds, source = before["client"]
    asset = "asset://" + before["asset"]
    create = {"name": "Lifecycle created", "tokenImage": asset, "x": 2, "y": 3}
    created = call("createToken", json_arg(create))
    bulk = json.loads(call("createTokens", json_arg([
        create | {"name": "Lifecycle bulk A", "x": 17, "y": 19, "useDistance": 1},
        create | {"name": "Lifecycle bulk B"}])))
    copied = call("copyToken", f"'{source_id}', 1, '{source_map}'")
    copies = json.loads(call("copyToken", f"'Lifecycle source token', 2, 'Lifecycle source', "
                            + json_arg({"name": "Lifecycle multi", "label": "Copied label", "x": 2, "y": 3})))
    added = [created, *bulk, copied, *copies]
    assert len(set(added)) == 6
    published = settled("published", added)
    assert published["client"][1] == source
    actual = {row["id"]: row for row in published["client"][0]}
    assert actual[seeds[0]["id"]] == seeds[0]
    assert all(actual[key]["asset"] == before["asset"] for key in added)
    assert actual[created]["point"] == actual[bulk[1]]["point"] == before["cell"]
    assert actual[bulk[0]]["point"] == [17, 19]
    assert actual[copied]["point"] == source[0]["point"] and actual[copied]["label"] == "Preserved label"
    for key in [copied, *copies]:
        assert actual[key]["property"] == "source data" and actual[key]["exposure"] != source[0]["exposure"]
    assert all(actual[key]["label"] == "Copied label" and actual[key]["point"] == before["cell"] for key in copies)

    rejected = {}
    action("role-player")
    for alias, args in [
        ("createToken", json_arg(create)), ("createTokens", json_arg([create])),
        ("copyToken", f"'{source_id}', 1, '{source_map}'"),
        ("removeToken", f"'{source_id}', '{source_map}'"),
    ]:
        rejected[alias] = call(alias, args, "permission")
    action("role-gm")
    rejected["unknown"] = call("removeToken", "'Absent fixture token', 'Lifecycle source'", "Absent fixture token")
    assert snapshot("denied") == published
    duplicate = snapshot("duplicate")
    rejected["duplicate"] = call("removeToken", f"'{source_id}', '{source_map}'", "Ambiguous or stale token identity")
    rejected["duplicateCopy"] = call("copyToken", f"'{source_id}', 1, '{source_map}'", "Ambiguous or stale token identity")
    assert snapshot("duplicate-denied") == duplicate
    assert snapshot("restored") == published

    rejected["partial"] = call("createTokens", json_arg([
        create | {"name": "Lifecycle partial"}, {"tokenImage": asset}]), "name")
    partial = snapshot("partial")
    partial_id, = (row["id"] for row in partial["client"][0] if row["name"] == "Lifecycle partial")
    added.append(partial_id)
    partial = settled("partial-settled", added)
    assert partial["client"][1] == source
    assert call("removeToken", f"'{source_id}', '{source_map}'") == f"Deleted token {source_id} (Lifecycle source token)"
    final = settled("removed", added, [source_id])
    assert final["client"][1] == [] and final["client"][0] == partial["client"][0]
    return {"before": before, "published": published, "rejections": rejected, "partial": partial,
            "final": final, "created": created, "bulk": bulk, "copied": copied, "copies": copies}


def token_movement_batch(console_status, console, stage, evidence):
    def snapshot(label):
        name = "token-movement-" + label
        (stage / "token-fixture-action").write_text(name, encoding="utf-8")
        console_status()
        return json.loads((stage / f"{name}.json").read_text(encoding="utf-8"))

    def call(expression, error=None):
        result, errors = native_line_result(console, evidence, expression)
        if error is not None:
            assert not result and len(errors) == 1 and error.lower() in errors[0].lower(), (expression, result, errors)
            return errors[0]
        assert len(result) == 1 and not errors, (expression, result, errors)
        return result[0]

    def active(actor):
        call(f"setCurrentMap('{actor['map']}')")

    def inactive(actor, expression):
        active(actor)
        return f"line [h:switchToken('{actor['id']}')][h:setCurrentMap('Grasslands')][r:{expression}]"

    before = snapshot("before")
    assert before["observerOpen"] and before["active"] == before["home"]
    assert not before["wire"] and not before["changes"]
    square, hexagonal, isometric, free = before["actors"]
    assert square["footprint"] == "Large"
    assert all(actor["mbl"] for actor in (square, hexagonal, isometric))
    assert len({tuple(actor["targets"]["cell"]) for actor in (square, hexagonal, isometric)}) == 3
    history = call(inactive(square, "getLastPath()"))
    positions = [actor["client"]["point"] for actor in before["actors"]]
    expected_wire = []
    evidence_rows = []

    def settled(actor, i, point, label):
        expected_wire.append({"zone": actor["zone"], "token": actor["id"], "property": "setXY", "point": point})
        previous = positions[i]
        positions[i] = point
        deadline = time.monotonic() + 5
        while True:
            state = snapshot(label)
            rows = state["actors"]
            if all(rows[i][model]["point"] == point for model in ("client", "server", "peer")):
                break
            assert time.monotonic() < deadline, (label, state)
            time.sleep(0.05)
        assert state["wire"] == expected_wire
        assert state["active"] == state["home"]
        for model in ("client", "server", "peer"):
            assert state["changes"].count(model) == len(expected_wire)
            assert rows[i][model]["previous"] == previous
            for j, row in enumerate(rows):
                assert row[model]["point"] == positions[j]
                assert row[model]["history"] == before["actors"][j][model]["history"]
                assert row[model]["sentinel"] == "unchanged"
        evidence_rows.append({"case": label, "state": state})
        return state

    for i, actor in enumerate((square, hexagonal, isometric)):
        assert call(inactive(actor, "moveToken(-2, 3, 0)")) == ""
        settled(actor, i, actor["targets"]["cell"], f"{actor['map']}-cell")
    assert call(inactive(square, "getLastPath()")) == history

    assert call(inactive(free, "moveToken(297, 113)")) == ""
    point = [value - offset for value, offset in zip((297, 113), free["offset"])]
    settled(free, 3, point, "gridless-pixel")

    active(square)
    current_square = snapshot("aligned-offset")["actors"][0]
    aligned = square["targets"]["aligned"]
    pixels = [value + offset for value, offset in zip(aligned, current_square["offset"])]
    assert call(f"moveToken({pixels[0]}, {pixels[1]}, 1, '{square['id']}')") == ""
    call("setCurrentMap('Grasslands')")
    position = settled(square, 0, aligned, "square-pixel-aligned")

    expression = inactive(square, "moveToken(-4, 2, 0)")
    snapshot("duplicate")
    rejected_duplicate = call(expression, "Ambiguous or stale token identity")
    restored = snapshot("restore")
    assert restored == position
    active(square)
    snapshot("role-player")
    rejected_player = call(f"moveToken(-4, 2, 0, '{square['id']}')", "permission")
    snapshot("role-gm")
    call("setCurrentMap('Grasslands')")
    assert snapshot("denied") == position

    active(square)
    rejected_invalid = call(f"moveToken('invalid', 2, 0, '{square['id']}')", "number")
    call("setCurrentMap('Grasslands')")
    assert snapshot("invalid") == position
    snapshot("inject")
    offset = position["actors"][0]["offset"]
    local_only = [aligned[0] + 17, aligned[1] + 21]
    rejected_after_local = call(inactive(square, f"moveToken({local_only[0] + offset[0]}, {local_only[1] + offset[1]}, 1)"),
                                "Fixture failed after applying position")
    failed = snapshot("failed-after-local")
    assert failed["actors"][0]["client"]["point"] == local_only
    assert failed["actors"][0]["client"]["previous"] == aligned
    assert failed["actors"][0]["server"] == position["actors"][0]["server"]
    assert failed["actors"][0]["peer"] == position["actors"][0]["peer"]
    assert failed["wire"] == expected_wire and failed["changes"] == position["changes"]
    closed = snapshot("close")
    assert not closed["observerOpen"]
    return dict(before=before, moves=evidence_rows, history=history, duplicate=rejected_duplicate,
                player=rejected_player, invalid=rejected_invalid, afterLocalFailure=rejected_after_local,
                afterFailure=failed, observerClosed=True)


def application_info_batch(console_status, console, stage, evidence):
    def action(name):
        (stage / "token-fixture-action").write_text(name, encoding="utf-8")
        console_status()

    def snapshot(label):
        name = "application-info-" + label
        action(name)
        return json.loads((stage / f"{name}.json").read_text(encoding="utf-8"))

    def value(expression, expected_error=None):
        result, errors = native_line_result(console, evidence, expression)
        if expected_error:
            assert not result and len(errors) == 1 and expected_error.lower() in errors[0].lower(), (expression, errors)
            return errors[0]
        assert len(result) == 1 and not errors, (expression, errors)
        return result[0]

    def as_json(expression):
        return json.loads(value(expression))

    def validate_map(info, model, trusted):
        assert info["name"] == model["name"] and info["display name"] == model["display"]
        assert [info["grid"][key] for key in ("size", "x offset", "y offset", "units per cell")] == model["grid"]
        private = {"id", "creation time", "width", "height", "largest Z order"}
        assert private.intersection(info) == (private if trusted else set())
        if trusted:
            assert info["id"] == model["active"]

    def validate_client(info, trusted):
        assert info["version"] == before["version"]
        assert info["isPersonalServer"] == 1 and info["isFullScreen"] == 0
        assert info["frames"] == info["dialogs"] == info["overlays"] == {}
        private = {"library tokens", "image tokens", "user defined functions", "client id"}
        assert private.intersection(info) == (private if trusted else set())
        if trusted:
            assert info["library tokens"]["Lib:ApplicationFixture"] == "2.1-fixture"
            assert info["image tokens"]["Image:ApplicationFixture"] == "unknown"

    before = snapshot("before")
    probes = {expr: native_line_result(console, evidence, expr)
              for expr in ("getInfo('map')", "getInfo('client')", "isOverlayRegistered('missing')")}
    errors = {expr: result[1] for expr, result in probes.items() if result[1]}
    assert not errors, errors
    first_map = json.loads(probes["getInfo('map')"][0][0])
    gm_client = json.loads(probes["getInfo('client')"][0][0])
    validate_map(first_map, before, True)
    assert as_json("getInfo('zone')") == first_map
    validate_client(gm_client, True)
    assert probes["isOverlayRegistered('missing')"][0] == ["0"]
    overlays = {}
    for expression, expected in (
            ("isOverlayRegistered('missing')", "0"), ("isOverlayVisible('missing')", "0"),
            ("isOverlayLocked('missing')", "0"), ("getOverlayProperties('missing')", ""),
            ("getOverlayProperties('*')", "[]"), ("isFrameVisible('missing')", "0")):
        assert value(expression) == expected
        overlays[expression] = expected
    reserved = value("getOverlayProperties('MapTool-Internal:fixture')", "reserved")
    unavailable = value("setOverlayVisible('missing',1)", "Unsupported headless interaction")

    action("role-player")
    visible_player = as_json("getInfo('map')")
    validate_map(visible_player, before, False)
    validate_client(as_json("getInfo('client')"), False)
    assert visible_player["player visible"] == 1
    action("role-gm")
    value("setCurrentMap('Hidden application fixture')")
    hidden = snapshot("hidden")
    hidden_map = as_json("getInfo('zone')")
    validate_map(hidden_map, hidden, True)
    assert hidden_map["player visible"] == 0
    invalid = value("getInfo('invalid fixture type')", "invalid fixture type")
    action("role-player")
    denied = value("getInfo('map')", "permission")
    action("role-gm")
    value("setCurrentMap('Grasslands')")
    assert snapshot("after") == before

    campaign = as_json("getInfo('campaign')")
    assert campaign["zones"]["Hidden application fixture"] == before["hidden"]
    assert isinstance(as_json("getInfo('server')"), dict)
    assert "getInfo" in as_json("getInfo('functions')")["functions"]
    debug = as_json("getInfo('debug')")
    assert {"maptool", "java", "locale", "os"} <= debug.keys()
    assert {"vendor", "home", "version"} <= debug["java"].keys()
    return {"visible": first_map, "hidden": hidden_map, "visiblePlayer": visible_player,
            "clientKeys": sorted(gm_client), "libraryTokens": gm_client["library tokens"],
            "imageTokens": gm_client["image tokens"], "overlayQueries": overlays, "reserved": reserved,
            "unavailable": unavailable, "denied": denied, "invalid": invalid, "modelsPreserved": True}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("headless", "adapter", "standalone", "java", "owner", "console", "evidence"):
        parser.add_argument(key, type=lambda value: Path(value).resolve())
    suites = parser.add_mutually_exclusive_group()
    suites.add_argument("--get-tokens", action="store_true", help="Run the existing native console acceptance case")
    suites.add_argument("--drawing-batch", action="store_true", help="Run only the drawing compatibility batch")
    suites.add_argument("--drawing-presentation", action="store_true", help="Run native shape publication and label state")
    suites.add_argument("--map-metadata", action="store_true", help="Run only the map metadata compatibility batch")
    suites.add_argument("--zone-registration", action="store_true", help="Run only native zone registration")
    suites.add_argument("--movement-history", action="store_true", help="Run only native movement-history reads")
    suites.add_argument("--token-lifecycle", action="store_true", help="Run only native token creation, copying and removal")
    suites.add_argument("--token-movement", action="store_true", help="Run only native moveToken position updates")
    suites.add_argument("--application-info", action="store_true", help="Run native application and overlay queries")
    suites.add_argument("--file-new", action="store_true", help="Run the personal GM console File New acceptance case")
    args = parser.parse_args()
    native_console = (args.get_tokens or args.drawing_batch or args.drawing_presentation or args.map_metadata
                      or args.zone_registration or args.movement_history or args.token_lifecycle or args.token_movement
                      or args.application_info or args.file_new)
    module = args.headless / "src/MapTool.Headless.Java"
    native = runpy.run_path(str(module / "Test-NativeOfflineLifecycle.py"))
    controllers = runpy.run_path(str(Path(__file__).with_name("reconnect.py")))
    receive = controllers["receive"]
    event_until = controllers["event_until"]
    assert native["digest"](args.standalone) == native["STANDALONE_SHA"]
    args.evidence.mkdir(parents=True, exist_ok=False)
    dotnet = shutil.which("dotnet")

    with tempfile.TemporaryDirectory(prefix="headless-owner-startup-") as tmp:
        root = Path(tmp)
        support = root / "support"
        for name in ("home", "tmp"):
            (support / name).mkdir(parents=True)
        monitor = support / "OfflineLifecycleMonitor.java"
        bridge = support / "StartupControlProbe.java"
        monitor.write_text(native["MONITOR"], encoding="utf-8")
        bridge.write_text(PROBE, encoding="utf-8")
        cp = os.pathsep.join(map(str, (args.adapter, args.standalone, support)))
        subprocess.run([str(args.java / "bin/javac.exe"), "-proc:none", "-encoding", "UTF-8", "-cp", cp,
                        "-d", str(support), str(module / "src/isolatedHost/java/IsolatedNetworkGuard.java"),
                        str(monitor), str(bridge)], cwd=support, env=native["isolated_env"](support, args.java),
                       timeout=30, check=True)

        for case in (("success", "services", "preparation", "disconnect", "eof") if args.file_new else
                     (("success",) if native_console else ("success", "failure", "abrupt", "cancel", "services"))):
            stage = root / case
            for name in ("home", "tmp", "logs", "data"):
                (stage / name).mkdir(parents=True)
            release = stage / "release-startup"
            env = native["isolated_env"](stage, args.java) | {"MAPTOOL_REPO": str(stage)}
            pipe = "headless-startup-" + uuid.uuid4().hex
            owner_args = [dotnet, str(args.owner), pipe, "--concurrent", "--", str(args.java / "bin/java.exe"),
                          "-Djava.awt.headless=true", "-Dmaptool.stageOne=true", "-Duser.language=en",
                          f"-Duser.home={stage / 'home'}", f"-Djava.io.tmpdir={stage / 'tmp'}",
                          f"-DMAPTOOL_DATADIR={stage / 'data'}", f"-DMAPTOOL_LOGDIR={stage / 'logs'}",
                          f"-Disolated.root={stage}", "-Disolated.mode=offline",
                          "-Djava.security.manager=net.rptools.maptool.headless.IsolatedNetworkGuard"]
            if case != "services":
                mode = "hold-roster" + (f"-{case}" if case in ("failure", "abrupt") else "")
                owner_args += [f"-Dheadless.test.blankStartup={mode}"]
            if native_console:
                owner_args += ["--add-opens=java.base/java.util=ALL-UNNAMED",
                               "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
                               "-Xlog:class+init=info:file=class-init.log"]
            owner_args += ["-cp", cp, "net.rptools.maptool.headless.StartupControlProbe", "--mode", "application"]
            if case != "services":
                owner_args += ["--startup", "blank-campaign"]

            with ExitStack() as stack:
                diagnostics = stack.enter_context((args.evidence / f"{case}.stderr.log").open("wb"))
                children = []

                def start(command, child_env):
                    child = stack.enter_context(subprocess.Popen(command, cwd=stage, env=child_env, text=True,
                        encoding="utf-8", stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=diagnostics,
                        creationflags=subprocess.CREATE_NO_WINDOW))
                    children.append(child)
                    stack.callback(lambda: child.kill() if child.poll() is None else None)
                    return child

                owner = start(owner_args, env)

                def stop_fixture():
                    release.touch()
                    for child in reversed(children):
                        if child.poll() is None:
                            child.kill()

                watchdog = threading.Timer(40, stop_fixture)
                watchdog.start()
                stack.callback(watchdog.cancel)
                # Release native work if an assertion fails, then give the owner its normal stop path.
                def release_owner():
                    release.touch()
                    if owner.poll() is None:
                        try:
                            write(owner, "shutdown")
                            owner.wait(timeout=8)
                        except (OSError, subprocess.TimeoutExpired):
                            pass
                    fixture_error = stage / "fixture-error.txt"
                    if fixture_error.exists():
                        shutil.copyfile(fixture_error, args.evidence / f"{case}-fixture-error.txt")

                stack.callback(release_owner)
                if case == "services":
                    assert receive(owner.stdout)["event"] == "owner_ready"
                    if args.file_new:
                        grant = secrets.token_hex(32)
                        write(owner, f"grant-operate {grant}")
                        assert receive(owner.stdout)["event"] == "operate_grant_ready"
                    with controllers["connect"](pipe) as client:
                        assert receive(client)["event"] == "controller_auth_required"
                        client.write((json.dumps({"operation": "attach"} | (
                            {"operateGrant": grant} if args.file_new else {})) + "\n").encode())
                        attached = receive(client)
                        assert attached["event"] == "controller_attached"
                        status = controllers["ok"](client, "status", "get_status")
                        assert status["state"] == "ApplicationReady" and "personalSessionState" not in status
                        if args.file_new:
                            assert attached["data"]["permission"] == "operate"
                            denied = controllers["request"](client, "services-new", "file_new",
                                                              expectedCampaignId=uuid.uuid4().hex.upper())
                            assert denied["error"]["code"] == "state_unavailable", denied
                    write(owner, "shutdown")
                    assert owner.wait(timeout=12) == 0
                else:
                    wait_for_file(stage / "startup-held")
                    grant = secrets.token_hex(32)
                    write(owner, f"grant-operate {grant}")
                    assert receive(owner.stdout)["event"] == "operate_grant_ready"
                    mcp = start([dotnet, str(args.console), "--mcp", "--runtime-owner", pipe, "--runtime-events"],
                                env | {"MAPTOOL_CONTROLLER_OPERATE_GRANT": grant})
                    peer = controllers["McpPeer"](mcp)
                    status = peer.ok("starting", "get_status")
                    assert status["state"] == "ApplicationStarting" and status["campaignState"] == "Creating", status
                    assert status["controllerPermission"] == "operate"
                    console_env = env
                    if native_console:
                        with controllers["connect"](pipe) as observer:
                            assert receive(observer)["event"] == "controller_auth_required"
                            observer.write(b'{"operation":"attach"}\n')
                            assert receive(observer)["data"]["permission"] == "observe"
                            denied = controllers["request"](observer, "observe-line", "execute_native_line",
                                                            mode="expression", text="setProperty('ConsoleProbe','denied')")
                            assert denied == {"id": "observe-line", "success": False,
                                              "error": {"code": "permission_denied"}}, denied
                            if args.file_new:
                                denied = controllers["request"](observer, "observe-new", "file_new",
                                                                  expectedCampaignId=uuid.uuid4().hex.upper())
                                assert denied["error"]["code"] == "permission_denied", denied
                        console_grant = secrets.token_hex(32)
                        write(owner, f"grant-operate {console_grant}")
                        assert receive(owner.stdout)["event"] == "operate_grant_ready"
                        console_env = env | {"MAPTOOL_CONTROLLER_OPERATE_GRANT": console_grant}
                    console = start([dotnet, str(args.console), "-console", pipe, "--runtime-events"], console_env)
                    attached = receive(console.stdout)["data"]
                    assert attached["permission"] == ("operate" if native_console else "observe")
                    assert attached["javaPid"] == status["javaPid"]
                    assert receive(console.stdout)["result"]["state"] == "ApplicationStarting"
                    assert receive(console.stdout)["error"] == {"code": "state_unavailable", "state": "ApplicationStarting"}
                    assert console.stdout.readline().startswith("Commands:")
                    for operation in ("get_campaign_info", "create_campaign"):
                        blocked = peer.call(f"blocked-{operation}", operation)["result"]
                        assert blocked["isError"] and blocked["structuredContent"] == {
                            "code": "state_unavailable", "state": "ApplicationStarting"}, blocked
                    denied = peer.call("owner-only", "shutdown")
                    assert "error" in denied or denied["result"]["isError"], denied
                    assert not (stage / "java-ready").exists() and not (stage / "early-java-input").exists()

                    if case == "cancel":
                        write(owner, "shutdown")
                        event_until(mcp.stdout, peer.events,
                                    lambda event: event["type"] == "application_startup"
                                    and event["data"]["campaignState"] == "Stopping")
                    release.touch()
                    if case in ("success", "preparation", "disconnect", "eof"):
                        ready = receive(owner.stdout)
                        assert ready["event"] == "owner_ready" and ready["javaPid"] == status["javaPid"]
                        event_until(mcp.stdout, peer.events, lambda event: event["type"] == "runtime_state_changed"
                                    and event["data"]["state"] == "ready")
                        status = peer.ok("ready", "get_status")
                        assert status["state"] == "ApplicationReady" and status["personalSessionState"] == "Established"
                        assert peer.ok("campaign", "get_campaign_info")["name"] == "Default"
                        grass, = peer.ok("maps", "list_maps")["maps"]
                        assert grass["name"] == "Grasslands"
                        write(console, "get_status")
                        reply = controllers["receive_reply"](console.stdout, [])
                        assert reply["result"]["state"] == "ApplicationReady"
                        if native_console:
                            def console_value(command):
                                write(console, command)
                                return read_console_value()

                            def read_console_value():
                                while line := console.stdout.readline():
                                    if '"event":"runtime_event"' not in line:
                                        return line.rstrip("\r\n")
                                raise AssertionError("Console exited without a native function result")

                            def console_status():
                                write(console, "get_status")
                                assert controllers["receive_reply"](console.stdout, [])["result"]["state"] == "ApplicationReady"

                            assert console_value("getTokens()") == "(no tokens)"
                            assert console_value("expr getTokens()") == ""
                            assert console_value("getTokens('json')") == "[]"
                            assert console_value("[h: getTokens('json')]") == ""
                            if args.file_new and case == "preparation":
                                original = peer.ok("file-new-preparation-original", "get_campaign_info")
                                texture = stage / "data/resource/Default/Textures/Grass.png"
                                assert texture.is_file()
                                texture.write_bytes(b"invalid disposable fixture texture")
                                write(console, "file_new")
                                assert "Continue? [y/N]" in read_console_value()
                                write(console, "yes")
                                denied = controllers["receive_reply"](console.stdout, [])
                                assert denied["error"]["code"] == "campaign_preparation_failed", denied
                                assert peer.ok("file-new-preparation-after", "get_campaign_info") == original
                                console_status()
                            if args.file_new and case == "disconnect":
                                original = peer.ok("file-new-disconnect-original", "get_campaign_info")
                                (stage / "file-new-disconnect").touch()
                                write(console, "file_new")
                                assert "Continue? [y/N]" in read_console_value()
                                write(console, "yes")
                                uncertain = controllers["receive_reply"](console.stdout, [])
                                assert uncertain["error"]["code"] == "campaign_replacement_uncertain", uncertain
                                current = peer.ok("file-new-disconnect-after", "get_campaign_info")
                                assert current["id"] != original["id"], current
                                (args.evidence / "file-new-disconnect.json").write_text(json.dumps({
                                    "original": original["id"], "partialCampaign": current["id"],
                                    "reported": uncertain["error"]["code"]}, indent=2), encoding="utf-8")
                            if args.file_new and case == "eof":
                                original = peer.ok("file-new-eof-original", "get_campaign_info")
                                write(console, "file_new")
                                assert "Continue? [y/N]" in read_console_value()
                                console.stdin.close()
                                console.stdin = None
                                assert "cancelled" in read_console_value()
                                assert console.wait(timeout=10) == 0
                                assert peer.ok("file-new-eof-after", "get_campaign_info") == original
                            if args.file_new and case == "success":
                                original = peer.ok("file-new-original", "get_campaign_info")
                                old_map = peer.ok("file-new-old-map", "list_maps")["maps"][0]
                                (stage / "native-lines.json").write_text("[]", encoding="utf-8")
                                (stage / "populate-get-tokens").touch()
                                console_status()
                                before_maps = peer.ok("file-new-tokens", "list_maps")["maps"]
                                assert len(before_maps) == 2 and before_maps[0]["tokenCount"] == 4
                                write(console, "file_new yes")
                                console_status()
                                assert "Usage: file_new" in (args.evidence / "success.stderr.log").read_text(encoding="utf-8")
                                write(console, "file_new")
                                prompt = read_console_value()
                                assert "Continue? [y/N]" in prompt and original["id"] in prompt, prompt
                                write(console, "n")
                                assert "cancelled" in read_console_value()
                                after_cancel = peer.ok("file-new-cancelled", "get_campaign_info")
                                assert after_cancel["id"] == original["id"] and after_cancel["mapCount"] == 2
                                assert peer.ok("file-new-old-map-still", "list_maps")["maps"][0]["id"] == old_map["id"]
                                campaigns = []
                                settled_states = []
                                for attempt in range(2):
                                    write(console, "file_new")
                                    assert "Continue? [y/N]" in read_console_value()
                                    write(console, "yes")
                                    reply = controllers["receive_reply"](console.stdout, [])
                                    assert reply["success"], reply
                                    campaign = peer.ok(f"file-new-{attempt}", "get_campaign_info")
                                    grass, = peer.ok(f"file-new-maps-{attempt}", "list_maps")["maps"]
                                    write(console, "get_current_map")
                                    active = controllers["receive_reply"](console.stdout, [])["result"]
                                    assert campaign["id"] == reply["result"]["id"] and campaign["id"] != original["id"]
                                    assert campaign["name"] == "Default" and grass["name"] == "Grasslands"
                                    assert grass["tokenCount"] == 0 and active["mapId"] == grass["id"]
                                    assert grass["id"] != old_map["id"]
                                    assert console_value("getTokens('json')") == "[]"
                                    action = f"file-new-snapshot-{attempt}"
                                    (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                    console_status()
                                    native_state = json.loads((stage / (action + ".json")).read_text(encoding="utf-8"))
                                    assert native_state["client"] == native_state["server"] == {
                                        "id": campaign["id"], "maps": [grass["id"]], "tokens": 0}
                                    assert native_state["currentMap"] == grass["id"]
                                    assert native_state["personal"] and native_state["windows"] == 0
                                    for identity in ("player", "roster"):
                                        assert native_state[identity] == {
                                            "name": "Anonymous User", "gm": True, "loaded": True, "zone": grass["id"]}
                                    campaigns.append(campaign["id"])
                                    settled_states.append(native_state)
                                assert campaigns[0] != campaigns[1]
                                write(console, "file_new")
                                assert "Continue? [y/N]" in read_console_value()
                                write(console, "")
                                assert "cancelled" in read_console_value()
                                assert peer.ok("file-new-clean-cancel", "get_campaign_info")["id"] == campaigns[1]
                                (args.evidence / "file-new.json").write_text(json.dumps({
                                    "cancelPreservedCampaign": original["id"], "replacementCampaigns": campaigns,
                                    "oldTokenCount": 4, "newTokenCount": 0, "personalSession": "Established",
                                    "settledStates": settled_states},
                                    indent=2), encoding="utf-8")
                            if args.movement_history:
                                result = movement_history_batch(console_value, console_status, console, stage)
                                (args.evidence / "movement-history.json").write_text(
                                    json.dumps(result, indent=2), encoding="utf-8")
                            if args.token_lifecycle:
                                result = token_lifecycle_batch(console_status, console, stage, args.evidence)
                                (args.evidence / "token-lifecycle.json").write_text(
                                    json.dumps(result, indent=2), encoding="utf-8")
                            if args.token_movement:
                                result = token_movement_batch(console_status, console, stage, args.evidence)
                                (args.evidence / "token-movement.json").write_text(
                                    json.dumps(result, indent=2), encoding="utf-8")
                            if args.application_info:
                                result = application_info_batch(console_status, console, stage, args.evidence)
                                (args.evidence / "application-info.json").write_text(
                                    json.dumps(result, indent=2), encoding="utf-8")
                            if args.zone_registration:
                                result = zone_registration_batch(console_value, read_console_value,
                                                                 console_status, console, peer, stage)
                                (args.evidence / "zone-registration.json").write_text(
                                    json.dumps(result, indent=2), encoding="utf-8")
                            if args.map_metadata:
                                result = map_metadata_batch(console_value, console_status, console,
                                                            stage, args.evidence)
                                (args.evidence / "map-metadata.json").write_text(
                                    json.dumps(result, indent=2), encoding="utf-8")
                            if args.drawing_batch:
                                result = drawing_batch(console_value, console_status, console, stage, args.evidence)
                                (args.evidence / "drawing-batch.json").write_text(
                                    json.dumps(result, indent=2), encoding="utf-8")
                            if args.drawing_presentation:
                                result = drawing_presentation_batch(console_value, console_status, console,
                                                                    stage, args.evidence)
                                (args.evidence / "drawing-presentation.json").write_text(
                                    json.dumps(result, indent=2), encoding="utf-8")

                        if args.get_tokens:
                            samples = [
                                ("getTokens()", "[r: getTokens()]"),
                                ("getTokens(',')", "[r: getTokens(',')]"),
                                ("getTokens('json')", "[r: getTokens('json')]"),
                                ("expr getTokens('|')", "[r: getTokens('|')]"),
                                ("[r: getTokens('|')]", "[r: getTokens('|')]"),
                                ("getTokens('json', '{\"npc\":true}')", "[r: getTokens('json', '{\"npc\":true}')]"),
                                ("getTokens('json', '{\"pc\":true}')", "[r: getTokens('json', '{\"pc\":true}')]"),
                                ("getTokens('json', '{}')", "[r: getTokens('json', '{}')]"),
                                ("[h: getTokens('json')]", "[h: getTokens('json')]"),
                                ("line Tokens: [h: n = 2][r: n + 3] / [r: max(4, n)]",
                                 "Tokens: [h: n = 2][r: n + 3] / [r: max(4, n)]"),
                            ]
                            (stage / "native-lines.json").write_text(json.dumps([line for _, line in samples]), encoding="utf-8")
                            (stage / "populate-get-tokens").touch()
                            values = [console_value(command) for command, _ in samples]
                            comparison = json.loads((stage / "native-expression.json").read_text(encoding="utf-8"))
                            assert values == comparison, (values, comparison)
                            ids = json.loads((stage / "fixture-ids.json").read_text(encoding="utf-8"))
                            token_ids = {ids["npc"], ids["pc"], ids["object"]}
                            assert set(values[0].split(",")) == token_ids
                            assert values[1] == values[0] and set(json.loads(values[2])) == token_ids
                            assert set(values[3].split("|")) == token_ids
                            assert json.loads(values[5]) == [ids["npc"]]
                            assert json.loads(values[6]) == [ids["pc"]]
                            assert set(json.loads(values[7])) == {ids["npc"], ids["pc"]}
                            assert values[8:] == ["", "Tokens: 5 / 4"]
                            chat = (stage / "native-chat").read_text(encoding="utf-8")
                            assert f"get-tokens-chat-control {values[3]}" in chat, chat
                            inventory = peer.ok("fixture-tokens", "list_tokens", mapId=grass["id"])["tokens"]
                            assert token_ids <= {token["id"] for token in inventory}

                            def fixture_state(action):
                                (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                console_status()
                                return json.loads((stage / (action + ".json")).read_text(encoding="utf-8"))

                            def property_snapshot(label):
                                return fixture_state("snapshot-" + label)

                            def check_dimensions(expected, map_name=None):
                                token = expected["tokenId"]
                                arguments = f"'{token}'"
                                if map_name is not None:
                                    arguments += f", '{map_name}'"
                                assert console_value(f"getTokenWidth({arguments})") == str(expected["width"])
                                assert console_value(f"[r: getTokenHeight({arguments})]") == str(expected["height"])

                            drawing_fixture = json.loads((stage / "drawing-baseline.json").read_text(encoding="utf-8"))
                            drawing_id = drawing_fixture["sharedId"]

                            def check_drawings(map_arg, expected):
                                results = {}
                                for function, expected_value in expected.items():
                                    value = console_value(f"{function}('{map_arg}', '{drawing_id}')")
                                    assert value == expected_value, (function, map_arg, value, expected_value)
                                    results[function] = value
                                return results

                            def parser_errors():
                                log = (args.evidence / "success.stderr.log").read_text(encoding="utf-8")
                                return [json.loads(line)["message"] for line in log.splitlines()
                                        if line.startswith('{"code":"native_function_failed"')]

                            initial = property_snapshot("initial")
                            target = ids["npc"]
                            assert initial["mapId"] == grass["id"] and initial["tokenId"] == target
                            assert initial["campaignId"] == peer.ok("property-campaign", "get_campaign_info")["id"]
                            assert initial["clientProperties"] == initial["serverProperties"] == {
                                "ConsoleProbe": "before", "KeepMe": "unrelated"}
                            assert initial["clientChanges"] == initial["serverChanges"] == 0
                            dimensions = fixture_state("dimensions-baseline")
                            assert dimensions["selectedOnGrasslands"]
                            grass_dimensions = dimensions["grasslands"]
                            destination_dimensions = dimensions["destination"]
                            assert grass_dimensions["mapId"] == grass["id"] and grass_dimensions["tokenId"] == target
                            assert destination_dimensions["mapId"] == ids["destination"]
                            assert grass_dimensions["width"] != grass_dimensions["otherMapWidth"]
                            assert destination_dimensions["width"] != destination_dimensions["height"]
                            assert grass_dimensions["width"] != destination_dimensions["width"]
                            check_dimensions(grass_dimensions)
                            drawing_results = {
                                "grasslandsActiveByName": check_drawings("Grasslands", drawing_fixture["grasslands"]),
                                "destinationInactiveById": check_drawings(ids["destination"], drawing_fixture["destination"]),
                            }
                            assert console_value("[h: setCurrentMap('Console destination')]") == ""
                            write(console, "get_current_map")
                            assert controllers["receive_reply"](console.stdout, [])["result"]["mapId"] == ids["destination"]
                            check_dimensions(grass_dimensions, "Grasslands")
                            check_dimensions(destination_dimensions)
                            drawing_results["grasslandsInactiveById"] = check_drawings(grass["id"], drawing_fixture["grasslands"])
                            drawing_results["destinationActiveByName"] = check_drawings(
                                "Console destination", drawing_fixture["destination"])
                            drawing_observed = fixture_state("drawing-observed")
                            assert drawing_observed == {"activeReads": 9, "inactiveReads": 9, "mapId": ids["destination"]}
                            assert console_value(f"setProperty('consoleprobe', 42, '{target}', 'Grasslands')") == ""
                            wait_for_file(stage / "server-property-applied")
                            assert console_value(f"getRawProperty('ConsoleProbe', '{target}', 'Grasslands')") == "42"
                            settled = property_snapshot("settled")
                            assert {key: settled[key] for key in ("campaignId", "mapId", "tokenId")} == {
                                key: initial[key] for key in ("campaignId", "mapId", "tokenId")}
                            assert settled["clientProperties"] == settled["serverProperties"]
                            assert {key.lower(): value for key, value in settled["serverProperties"].items()} == {
                                "consoleprobe": "42", "keepme": "unrelated"}
                            assert settled["clientChanges"] == settled["serverChanges"] == 1
                            assert console_value("[h: setCurrentMap('Grasslands')]") == ""
                            check_dimensions(destination_dimensions, "Console destination")

                            for scenario, expression in [
                                ("missing-token", "setProperty('ConsoleProbe', 'rejected', 'unknown fixture token')"),
                                ("invalid-arity", "setProperty('ConsoleProbe')"),
                                ("ambiguous", f"setProperty('ConsoleProbe', 'rejected', '{target}', 'Grasslands')"),
                                ("stale", f"setProperty('ConsoleProbe', 'rejected', '{target}')"),
                                ("owner-unavailable", "setProperty('ConsoleProbe', 'rejected', 'Console NPC')"),
                            ]:
                                if scenario in ("ambiguous", "stale", "owner-unavailable"):
                                    (stage / "token-fixture-action").write_text(scenario, encoding="utf-8")
                                write(console, expression)
                                console_status()
                                after = property_snapshot(scenario)
                                temporary = after.pop("temporaryProperties", None)
                                if temporary is not None:
                                    assert temporary == settled["clientProperties"], (scenario, temporary)
                                assert after == settled, (scenario, after)
                            unknown_token_id = uuid.uuid4().hex.upper()
                            for scenario, expression in [
                                ("unknown-dimension-token", f"getTokenWidth('{unknown_token_id}')"),
                                ("ambiguous", f"getTokenHeight('{target}', 'Grasslands')"),
                                ("stale", f"getTokenWidth('{target}')"),
                                ("owner-unavailable", "getTokenHeight('Console NPC')"),
                                ("retired-token", f"getTokenWidth('{target}')"),
                            ]:
                                if scenario != "unknown-dimension-token":
                                    (stage / "token-fixture-action").write_text(scenario, encoding="utf-8")
                                write(console, expression)
                                console_status()
                                after = property_snapshot("dimensions-" + scenario)
                                temporary = after.pop("temporaryProperties", None)
                                if temporary is not None:
                                    assert temporary == settled["clientProperties"], (scenario, temporary)
                                assert after == settled, (scenario, after)
                            dimensions_observed = fixture_state("dimensions-observed")
                            for name in ("grasslands", "destination"):
                                observed = dimensions_observed[name]
                                expected = dimensions[name]
                                assert observed == expected | {"activeReads": expected["activeReads"] + 2,
                                                               "inactiveReads": expected["inactiveReads"] + 2}, observed

                            assert json.loads(console_value("getInitiativeList()"))["tokens"] == []
                            assert console_value("initiativeSize()") == "0"
                            model_state = fixture_state("model-read-baseline")

                            def check_position(expected, explicit_map):
                                arguments = f"'{expected['tokenId']}'"
                                if explicit_map:
                                    arguments += f", '{expected['mapId']}'"
                                for coordinate_mode, values in ((1, expected["pixels"]), (0, expected["cells"])):
                                    for axis, value in zip(("X", "Y"), values):
                                        assert console_value(f"getToken{axis}({coordinate_mode}, {arguments})") == str(value)
                                assert console_value(f"getSize({arguments})") == expected["size"]

                            def check_initiative(expected):
                                source = expected["initiative"]
                                actual = json.loads(console_value("getInitiativeList()"))
                                assert actual == source | {"map": expected["map"]}, actual
                                assert console_value("initiativeSize()") == str(len(source["tokens"]))
                                assert console_value("getCurrentInitiative()") == str(source["current"])
                                assert console_value("getInitiativeRound()") == str(source["round"])
                                current = source["tokens"][source["current"]]["tokenId"] if source["current"] >= 0 else ""
                                assert console_value("getInitiativeToken()") == current

                            home = model_state["grasslands"]
                            other = model_state["destination"]
                            gridless = model_state["gridless"]
                            assert home["footprint"]["occupiedCells"]["count"] > 1
                            assert other["footprint"]["occupiedCells"]["count"] == 1
                            assert gridless["footprint"]["occupiedCells"]["status"] == "gridless"
                            assert gridless["footprint"]["footprintBoundsStatus"] == "available"
                            assert gridless["pixels"] != gridless["cells"]
                            assert home["cells"] != other["cells"]
                            assert home["size"] == "Large" and other["size"] == "Medium" and gridless["size"] == ""
                            assert json.loads(console_value("getTokenMap('Console NPC', 'json')")) == ["Grasslands", "Console destination"]
                            assert json.loads(console_value("getTokenMapIDs('Console NPC', 'json')")) == [home["mapId"], other["mapId"]]
                            assert console_value(f"getTokenMap('{gridless['tokenId']}')") == "Console gridless"
                            check_position(home, False)
                            check_initiative(home)
                            assert console_value("[h: setCurrentMap('Console destination')]") == ""
                            check_position(home, True)
                            check_position(other, False)
                            check_initiative(other)
                            assert console_value(f"getInitiative('{home['tokenId']}', 'Grasslands')") == "13.11, null"
                            assert console_value(f"getInitiativeHold('{home['tokenId']}', 'Grasslands')") == "1"
                            check_position(gridless, True)
                            assert console_value("[h: setCurrentMap('Console gridless')]") == ""
                            check_position(gridless, False)
                            check_position(other, True)
                            check_initiative(gridless)
                            assert console_value(f"getInitiativeHold('{other['tokenId']}', 'Console destination')") == "1"
                            assert console_value(f"getInitiativeHold('{gridless['tokenId']}')") == model_state["noInitiativeEntry"]
                            assert console_value("[h: setCurrentMap('Grasslands')]") == ""
                            assert fixture_state("model-read-observed") == model_state

                            spatial = fixture_state("spatial-filter-baseline")
                            assert spatial["crossMapError"] == "Distance tokens must belong to the same map"
                            square, gridless_filter = spatial["square"], spatial["gridless"]
                            source, axial, diagonal = square["source"], square["axial"], square["diagonal"]

                            def token_filter(**conditions):
                                return f"getTokens('json', '{json.dumps(conditions)}')"

                            def filtered(command):
                                return set(json.loads(console_value(command)))

                            def with_source(token_id, expression):
                                return f"[r,token('{token_id}'): {expression}]"

                            def at(x, y):
                                return {"x": x, "y": y}

                            range_condition = {"token": source, "metric": "ONE_ONE_ONE", "distancePerCell": False}
                            corner, axial_cell, diagonal_cell = square["corner"], square["axialCell"], square["diagonalCell"]
                            axial_offset, diagonal_offset = at(*axial_cell), at(*diagonal_cell)
                            reverse_offset = at(*(corner[i] - axial_cell[i] for i in range(2)))
                            assert filtered(token_filter(mapName=square["map"], range=range_condition | {"from": 3, "upto": 3})) == {axial}
                            assert filtered(token_filter(mapName=square["map"], area={"token": source,
                                                         "offsets": [axial_offset, diagonal_offset], "metric": "ignored"})) == {axial, diagonal}
                            assert filtered(token_filter(mapName=square["map"], area={"token": axial, "offsets": [reverse_offset]})) == {source}
                            assert console_value("[h: setCurrentMap('Range square')]") == ""
                            assert float(console_value(f"getDistance('{axial}', 0, '{source}', 'ONE_ONE_ONE')")) == 3
                            assert float(console_value(f"getDistance('{source}', 0, '{axial}', 'ONE_ONE_ONE')")) == 3
                            assert float(console_value(f"getDistance('{diagonal}', 0, '{source}')")) == square["defaultDistance"]
                            assert float(console_value(f"getDistance('{diagonal}', 0, '{source}', 'MANHATTAN')")) == 4
                            assert float(console_value(f"getDistance('{diagonal}', 0, '{source}', 'ONE_ONE_ONE')")) == 2
                            assert float(console_value(with_source(source, f"getDistance('{axial}', 0)"))) == 3
                            a, b = spatial["noGridBounds"]
                            dx = int((a[0] + a[2] / 2) - (b[0] + b[2] / 2))
                            dy = int((a[1] + a[3] / 2) - (b[1] + b[3] / 2))
                            assert math.isclose(float(console_value(f"getDistance('{diagonal}', 0, '{source}', 'NO_GRID')")),
                                                math.hypot(dx, dy) / 50)
                            xy_fallback = math.hypot(int(a[0] + a[2] / 2 - 20), int(a[1] + a[3] / 2 - 30)) / 50
                            assert math.isclose(float(console_value(f"getDistanceToXY(20, 30, 0, '{source}', 'NO_GRID', 1)")),
                                                xy_fallback)
                            assert filtered(token_filter(range=range_condition | {"from": 2, "upto": 3})) == {axial, diagonal}
                            assert filtered(token_filter(range=range_condition | {"from": 0, "upto": 0})) == set()
                            assert filtered(token_filter(range=range_condition | {"distancePerCell": True, "from": 15, "upto": 15})) == {axial}
                            assert filtered(with_source(source, token_filter(range={
                                "from": 3, "upto": 3, "distancePerCell": False, "metric": "ONE_ONE_ONE"}))) == {axial}
                            assert filtered(with_source(source, token_filter(area={"offsets": [at(*corner)]}))) == {source}

                            grid_source, grid_target = gridless_filter["source"], gridless_filter["target"]
                            assert filtered(token_filter(mapName=gridless_filter["map"], range={
                                "token": grid_source, "from": 5, "upto": 5})) == {grid_target}
                            assert filtered(token_filter(mapName=gridless_filter["map"], area={
                                "token": grid_source, "offsets": [at(31, 41)]})) == {grid_target}

                            x, y = diagonal_cell
                            measurement_results = {}
                            for metric, expected in {"ONE_ONE_ONE": 10, "ONE_TWO_ONE": 15,
                                                     "MANHATTAN": 20, "NO_DIAGONALS": 20}.items():
                                query = f"getDistanceToXY({x}, {y}, 1, '{source}', '{metric}')"
                                measurement_results[metric] = float(console_value(query))
                                assert measurement_results[metric] == expected
                            query = f"getDistanceToXY({x}, {y}, 1, '{source}')"
                            assert float(console_value(query)) == square["defaultDistance"] * 5
                            query = f"getDistanceToXY({x * 50 + 25}, {y * 50 + 25}, 1, '{source}', 'ONE_TWO_ONE', 1)"
                            assert float(console_value(query)) == 15
                            assert float(console_value(with_source(source, "getDistanceToXY(2, 1, 1)"))) == 5
                            assert float(console_value(with_source(source, "getDistanceToXY(1, 2, 1)"))) == 5
                            assert float(console_value(with_source(source, "getDistanceToXY(1, 1, 1)"))) == 0
                            measure_in_context = (f"[r,token('{source}'),code: {{"
                                                  "[h: setCurrentMap('Measurement units')]"
                                                  f"[r: getDistanceToXY({x}, {y}, 0)]}}]")
                            measurement_results["currentMapScale"] = float(console_value(measure_in_context))
                            assert measurement_results["currentMapScale"] == square["defaultDistance"] * 0.5
                            for map_name, target_x, target_y, metric, expected in [
                                    ("IsometricGrid", 2, 2, "ONE_TWO_ONE", 15),
                                    ("HexGridHorizontal", -1, -1, "IGNORED", 5),
                                    ("HexGridVertical", -1, -1, "IGNORED", 5)]:
                                assert console_value(f"[h: setCurrentMap('{map_name}')]") == ""
                                expression = f"getDistanceToXY({target_x}, {target_y}, 1, 'Measurement source', '{metric}')"
                                measurement_results[map_name] = float(console_value(expression))
                                assert measurement_results[map_name] == expected
                            assert console_value("[h: setCurrentMap('Range square')]") == ""

                            spatial_error_start = len(parser_errors())
                            for expression in [
                                token_filter(range={"upto": 3}),
                                token_filter(area={"offsets": [axial_offset]}),
                                token_filter(range={"token": "missing range token", "upto": 3}),
                                token_filter(mapName=gridless_filter["map"], area={"token": source, "offsets": [axial_offset]}),
                                with_source(source, token_filter(mapName=gridless_filter["map"], area={"offsets": [axial_offset]})),
                                f"getDistance('{diagonal}', 0, '{source}', 'invalid-metric')",
                                f"getDistanceToXY(2049, 0, 1, '{source}')",
                            ]:
                                write(console, expression)
                                console_status()
                            assert console_value("[h: setCurrentMap('Range gridless')]") == ""
                            assert float(console_value(f"getDistance('{grid_target}', 1, '{grid_source}')")) == 5
                            assert float(console_value(f"getDistanceToXY(55, 70, 1, '{grid_source}', 'NO_GRID', 1)")) == 5
                            assert console_value("[h: setCurrentMap('Grasslands')]") == ""
                            for scenario, expression in [
                                ("ambiguous", token_filter(range={"token": target, "upto": 20})),
                                ("stale", token_filter(area={"token": target, "offsets": [at(0, 0)]})),
                            ]:
                                (stage / "token-fixture-action").write_text(scenario, encoding="utf-8")
                                write(console, expression)
                                console_status()
                                after = property_snapshot("spatial-" + scenario)
                                assert after.pop("temporaryProperties") == settled["clientProperties"]
                                assert after == settled
                            spatial_errors = parser_errors()[spatial_error_start:]
                            assert len(spatial_errors) == 9, spatial_errors
                            for message, fragment in zip(spatial_errors, [
                                    "no impersonated token", "no impersonated token", "missing range token",
                                    source, "Spatial filter source must belong to the filter map", "Invalid metric type",
                                    "Headless getDistanceToXY search WORK_LIMIT (cell_coordinate)", "Ambiguous or stale token identity",
                                    "Ambiguous or stale token identity"]):
                                assert fragment in message, (fragment, message)
                            assert console_value("[h: macro.catchAssert = 1][h: assert(0, 'hidden-console-message', 0)]") == ""
                            assert "hidden-console-message" in (stage / "hidden-message").read_text(encoding="utf-8")
                            assert console_value("[h: abort(0)][r: 99]") == ""
                            assert console_value("[h: return(0, 17)][r: 99]") == ""
                            write(console, "[h: assert(0, 'uncaught-console-assert', 0)]")
                            console_status()
                            write(console, """getTokens('json', '{invalid')""")
                            console_status()
                            write(console, "getTokens(',', '{}', 'extra')")
                            console_status()
                            (stage / "check-line-context").touch()
                            assert console_value("expr 6 * 7") == "42"
                            assert (stage / "native-context-clean").exists()
                            missing_map_id = uuid.uuid4().hex.upper()
                            missing_drawing_id = uuid.uuid4().hex.upper()
                            wrong_map_drawing = drawing_fixture["grasslandsOnlyId"]
                            invalid_drawings = [
                                (f"getDrawingLayer('{drawing_id}')", ("getDrawingLayer", "2 parameters")),
                                (f"getDrawingLayer('', '{drawing_id}')", ('Can not find map ""',)),
                                (f"getDrawingInfo('missing fixture map', '{drawing_id}')", ("Can not find map", "missing fixture map")),
                                (f"getDrawingInfo('{missing_map_id}', '{drawing_id}')", ("Can not find map", missing_map_id)),
                                (f"getDrawingInfo('grasslands', '{drawing_id}')", ('Can not find map "grasslands"',)),
                                ("getPenColor('Grasslands', 'not a drawing id')", ("not a drawing id", "must be a GUID")),
                                # The pinned English bundle returns the key for a missing drawing.
                                (f"getPenWidth('Grasslands', '{missing_drawing_id}')", ("macro.function.drawingFunction.unknownDrawing",)),
                                (f"getFillColor('Console destination', '{wrong_map_drawing}')", ("macro.function.drawingFunction.unknownDrawing",)),
                            ]
                            drawing_error_start = len(parser_errors())
                            for expression, _ in invalid_drawings:
                                write(console, expression)
                                console_status()
                            drawing_errors = parser_errors()[drawing_error_start:]
                            assert len(drawing_errors) == len(invalid_drawings), drawing_errors
                            for error, (expression, fragments) in zip(drawing_errors, invalid_drawings):
                                assert all(fragment in error for fragment in fragments), (expression, error)
                            (stage / "clear-get-tokens-map").touch()
                            write(console, "[h: getTokens('json')]")
                            console_status()
                            assert console_value(f"getLineCap('Console destination', '{drawing_id}')") == (
                                drawing_fixture["destination"]["getLineCap"])
                            observed_errors = parser_errors()
                            errors = (observed_errors[:spatial_error_start]
                                      + observed_errors[spatial_error_start + len(spatial_errors):drawing_error_start]
                                      + observed_errors[drawing_error_start + len(drawing_errors):])
                            assert len(errors) == 14, errors
                            assert "unknown fixture token" in errors[0] and "setProperty" in errors[1], errors
                            assert errors[2:5] == ["Ambiguous or stale token identity", "Ambiguous or stale token identity",
                                                   "Token has no owning campaign map"], errors
                            assert unknown_token_id in errors[5] and "unknown" in errors[5], errors
                            assert errors[6:10] == ["Ambiguous or stale token identity", "Ambiguous or stale token identity",
                                                     "Token has no owning campaign map", "Token has no owning campaign map"], errors
                            assert errors[10] == "uncaught-console-assert" and errors[-1] == "No current map", errors
                            assert console_value("[h: setCurrentMap('Console destination')]") == ""
                            before_updates = fixture_state("shared-update-before")
                            assert before_updates["activeMap"] == ids["destination"]
                            assert before_updates["ownerMap"] == grass["id"] and before_updates["tokenId"] == target
                            assert before_updates["senderChanges"] == 1  # setProperty took the shared native sender.
                            for expression, value in [
                                (f"setSpeechName('shared voice', '{target}', 'Grasslands')", "shared voice"),
                                (f"setGMName('shared GM name', '{target}', 'Grasslands')", "shared GM name"),
                                (f"setState('Dead', 1, '{target}', 'Grasslands')", "1"),
                            ]:
                                (stage / "server-property-applied").unlink(missing_ok=True)
                                assert console_value(expression) == value
                                wait_for_file(stage / "server-property-applied")
                            after_updates = fixture_state("shared-update-after")
                            for side in ("client", "server"):
                                assert after_updates[side] == before_updates[side] | {
                                    "speechName": "shared voice", "gmName": "shared GM name", "dead": True}
                                assert after_updates[f"{side}Changes"] == before_updates[f"{side}Changes"] + 3
                                assert after_updates[f"{side}PanelChanges"] == before_updates[f"{side}PanelChanges"] + 1
                            assert after_updates["senderChanges"] == before_updates["senderChanges"] + 3
                            assert after_updates["activeMap"] == ids["destination"]

                            def condition(action):
                                (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                console_status()
                                wait_for_file(stage / f"{action}-settled")

                            def reject_update(expression, message):
                                start = len(parser_errors())
                                write(console, expression)
                                console_status()
                                rejected = parser_errors()[start:]
                                assert len(rejected) == 1 and message in rejected[0], rejected

                            condition("role-player")
                            reject_update(f"setGMName('denied', '{target}', 'Grasslands')", "permission")
                            condition("role-gm")
                            reject_update(f"setHasSight(1, '{target}', 'Grasslands')", "Headless sight support")
                            condition("light-attached")
                            before_light = fixture_state("shared-update-lit-before")
                            reject_update(f"setTokenFacing(90, '{target}', 'Grasslands')", "lighting invalidation")
                            assert fixture_state("shared-update-lit-denied") == before_light
                            condition("light-removed")
                            assert fixture_state("shared-update-after-denials") == after_updates

                            assert console_value("[h: setCurrentMap('IsometricGrid')]") == ""
                            size_before = fixture_state("token-size-before")
                            assert size_before["activeGrid"] == "IsometricGrid" and size_before["ownerGrid"] == "SquareGrid"
                            assert size_before["client"]["footprint"] == "Large"
                            size_results = {}
                            for step, expression, output, name, snapped, cells in [
                                ("named", f"setSize('hUgE', '{target}', 'Grasslands')", "Huge", "Huge", True, 9),
                                ("free", f"setSize('free', '{target}', 'Grasslands')", "", "Huge", False, 9),
                                ("native", f"setSize('native', '{target}', 'Grasslands')", "", "Huge", False, 9),
                                ("reset", f"resetSize('{target}', 'Grasslands')", "", size_before["client"]["default"], True, 1),
                            ]:
                                (stage / "server-property-applied").unlink(missing_ok=True)
                                assert console_value(expression) == output
                                wait_for_file(stage / "server-property-applied")
                                result = fixture_state(f"token-size-{step}")
                                assert result["activeGrid"] == "IsometricGrid"
                                actual = result["client"]
                                assert {key: value for key, value in actual.items() if key != "unrelated"} == {
                                    key: value for key, value in result["server"].items() if key != "unrelated"}
                                assert (actual["footprint"], actual["snapped"], actual["occupiedCells"]) == (name, snapped, cells), actual
                                assert actual["mapId"] == grass["id"] and actual["tokenId"] == target
                                for side in ("client", "server"):
                                    assert result[side]["unrelated"] == size_before[side]["unrelated"]
                                for counter in ("clientChanges", "serverChanges", "senderChanges"):
                                    assert result[counter] == size_before[counter] + len(size_results) + 1
                                size_results[step] = result
                            size_after = size_results["reset"]
                            reject_update(f"setSize('not a footprint', '{target}', 'Grasslands')", "not a footprint")
                            reject_update("resetSize('unknown fixture token')", "unknown fixture token")
                            reject_update("setSize('Huge', 'unknown fixture token')", "unknown fixture token")
                            condition("role-player")
                            reject_update(f"setSize('Huge', '{target}', 'Grasslands')", "permission")
                            reject_update(f"resetSize('{target}', 'Grasslands')", "permission")
                            condition("role-gm")
                            for action, token_args, fragment in [
                                ("ambiguous", f"'{target}', 'Grasslands'", "Ambiguous or stale token identity"),
                                ("stale", f"'{target}'", "Ambiguous or stale token identity"),
                                ("owner-unavailable", "'Console NPC'", "Token has no owning campaign map"),
                            ]:
                                for label, expression in [
                                    ("set", f"setSize('Huge', {token_args})"),
                                    ("reset", f"resetSize({token_args})"),
                                ]:
                                    (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                    reject_update(expression, fragment)
                                    after_denial = property_snapshot(f"size-{action}-{label}")
                                    assert after_denial["clientChanges"] == after_denial["serverChanges"] == size_after["clientChanges"]
                            assert console_value("[h: setCurrentMap('IsometricGrid')]") == ""
                            assert fixture_state("token-size-after-denials") == size_after

                            order_before = fixture_state("draw-order-before")
                            assert order_before["activeMap"] != grass["id"]
                            assert max(entry["z"] for entry in order_before["activeOrder"]) != 120
                            for side in ("client", "server"):
                                assert (order_before[side]["first"], order_before[side]["last"]) == (-120, 120)
                            order_results = {}
                            for step, expression, value in [
                                ("front", f"bringToFront('{target}', 'Grasslands')", 121),
                                ("back", f"sendToBack('{target}', 'Grasslands')", -121),
                                ("explicit", f"setTokenDrawOrder(17, '{target}', 'Grasslands')", 17),
                            ]:
                                (stage / "server-property-applied").unlink(missing_ok=True)
                                assert console_value(expression) == str(value)
                                wait_for_file(stage / "server-property-applied")
                                result = fixture_state(f"draw-order-{step}")
                                assert result["activeMap"] == order_before["activeMap"]
                                assert result["activeOrder"] == order_before["activeOrder"]
                                for side in ("client", "server"):
                                    state = result[side]
                                    assert (state["mapId"], state["tokenId"], state["z"]) == (grass["id"], target, value)
                                    assert state["unrelated"] == order_before[side]["unrelated"]
                                    assert state["peers"] == order_before[side]["peers"]
                                    expected_order = [entry if entry["id"] != target else {"id": target, "z": value}
                                                      for entry in order_before[side]["order"]]
                                    assert state["order"] == sorted(expected_order, key=lambda entry: entry["z"])
                                    assert result[f"{side}Changes"] == order_before[f"{side}Changes"] + len(order_results) + 1
                                assert result["senderChanges"] == order_before["senderChanges"] + len(order_results) + 1
                                order_results[step] = result
                            order_after = order_results["explicit"]

                            def order_commands(token_args):
                                return [("front", f"bringToFront({token_args})"),
                                        ("back", f"sendToBack({token_args})"),
                                        ("explicit", f"setTokenDrawOrder(17, {token_args})")]

                            reject_update(f"setTokenDrawOrder('not an integer', '{target}', 'Grasslands')", "not an integer")
                            for _, expression in order_commands("'unknown fixture token'"):
                                reject_update(expression, "unknown fixture token")
                            condition("role-player")
                            for _, expression in order_commands(f"'{target}', 'Grasslands'"):
                                reject_update(expression, "permission")
                            condition("role-gm")
                            for action, token_args, fragment in [
                                ("ambiguous", f"'{target}', 'Grasslands'", "Ambiguous or stale token identity"),
                                ("stale", f"'{target}'", "Ambiguous or stale token identity"),
                                ("owner-unavailable", "'Console NPC'", "Token has no owning campaign map"),
                            ]:
                                for label, expression in order_commands(token_args):
                                    (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                    reject_update(expression, fragment)
                                    after_denial = property_snapshot(f"order-{action}-{label}")
                                    assert after_denial["clientChanges"] == after_denial["serverChanges"] == order_after["clientChanges"]
                            assert console_value("[h: setCurrentMap('IsometricGrid')]") == ""
                            assert fixture_state("draw-order-after-denials") == order_after

                            bar_before = fixture_state("token-bar-before")
                            assert bar_before["activeMap"] == order_before["activeMap"]
                            assert bar_before["client"]["kind"] == bar_before["server"]["kind"] == "absent"

                            def bar_commands(token_args):
                                return [("value", f"setBar('Health', 0.375, {token_args})"),
                                        ("visible", f"setBarVisible('Health', 1, {token_args})")]

                            bar_value, bar_visible = (command for _, command in bar_commands(f"'{target}', 'Grasslands'"))
                            bar_results = {}
                            for step, expression, output, kind, stored in [
                                ("value", bar_value, "0.375", "number", 0.375),
                                ("non-numeric", f"setBar('Health', 'nonnumeric', '{target}', 'Grasslands')", "0", "number", 0),
                                ("visible", bar_visible, "1", "boolean", True),
                                ("hidden", f"setBarVisible('Health', 0, '{target}', 'Grasslands')", "0", "absent", ""),
                            ]:
                                (stage / "server-property-applied").unlink(missing_ok=True)
                                assert console_value(expression) == output
                                wait_for_file(stage / "server-property-applied")
                                result = fixture_state(f"token-bar-{step}")
                                assert result["activeMap"] == bar_before["activeMap"]
                                for side in ("client", "server"):
                                    assert result[side] == bar_before[side] | {"kind": kind, "value": stored}
                                    assert result[f"{side}Changes"] == bar_before[f"{side}Changes"] + len(bar_results) + 1
                                assert result["senderChanges"] == bar_before["senderChanges"] + len(bar_results) + 1
                                assert console_value(f"isBarVisible('Health', '{target}', 'Grasslands')") == (
                                    "0" if kind == "absent" else "1")
                                bar_results[step] = result
                            bar_after = bar_results["hidden"]

                            reject_update(f"setBar('no such bar', 1, '{target}', 'Grasslands')", "no such bar")
                            reject_update(f"setBarVisible('no such bar', 1, '{target}', 'Grasslands')", "no such bar")
                            for _, expression in bar_commands("'unknown fixture token'"):
                                reject_update(expression, "unknown fixture token")
                            condition("role-player")
                            for _, expression in bar_commands(f"'{target}', 'Grasslands'"):
                                reject_update(expression, "permission")
                            condition("role-gm")
                            for action, token_args, fragment in [
                                ("ambiguous", f"'{target}', 'Grasslands'", "Ambiguous or stale token identity"),
                                ("stale", f"'{target}'", "Ambiguous or stale token identity"),
                                ("owner-unavailable", "'Console NPC'", "Token has no owning campaign map"),
                            ]:
                                for label, expression in bar_commands(token_args):
                                    (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                    reject_update(expression, fragment)
                                    after_denial = property_snapshot(f"bar-{action}-{label}")
                                    assert after_denial["clientChanges"] == after_denial["serverChanges"] == bar_after["clientChanges"]
                            assert console_value("[h: setCurrentMap('IsometricGrid')]") == ""
                            assert fixture_state("token-bar-after-denials") == bar_after

                            # Retain a numeric bar as a control outside the campaign state catalog.
                            (stage / "server-property-applied").unlink(missing_ok=True)
                            assert console_value(f"setBar('Health', 0.625, '{target}', 'Grasslands')") == "0.625"
                            wait_for_file(stage / "server-property-applied")
                            bulk_before = fixture_state("bulk-state-before")
                            assert bulk_before["activeMap"] != grass["id"]
                            definitions = bulk_before["client"]["definitions"]
                            assert "Dead" in definitions and "Health" not in definitions
                            assert definitions == bulk_before["server"]["definitions"]
                            assert bulk_before["client"]["bar"] == bulk_before["server"]["bar"] == 0.625

                            def bulk_commands(value, token_args):
                                return [("direct", f"setAllStates({value}, {token_args})"),
                                        ("alias", f"setState('ALL', {value}, {token_args})")]

                            token_arguments = f"'{target}', 'Grasslands'"
                            bulk_results = {}
                            for value, direction, index in [(1, "enable", 0), (0, "clear", 1),
                                                            (1, "enable", 1), (0, "clear", 0)]:
                                label, expression = bulk_commands(value, token_arguments)[index]
                                (stage / "server-property-applied").unlink(missing_ok=True)
                                assert console_value(expression) == str(value)
                                wait_for_file(stage / "server-property-applied")
                                result = fixture_state(f"bulk-state-{direction}-{label}")
                                assert result["activeMap"] == bulk_before["activeMap"]
                                expected_states = dict.fromkeys(definitions, True) if value else {}
                                for side in ("client", "server"):
                                    assert result[side] == bulk_before[side] | {"states": expected_states}
                                    assert result[side]["mapId"] == grass["id"] and result[side]["tokenId"] == target
                                    assert result[f"{side}Changes"] == bulk_before[f"{side}Changes"] + len(bulk_results) + 1
                                assert result["senderChanges"] == bulk_before["senderChanges"] + len(bulk_results) + 1
                                bulk_results[f"{direction}-{label}"] = result
                            bulk_after = bulk_results["clear-direct"]
                            reject_update(f"setState('not a defined state', 1, {token_arguments})", "not a defined state")
                            for _, expression in bulk_commands(1, "'unknown fixture token'"):
                                reject_update(expression, "unknown fixture token")
                            condition("role-player")
                            for _, expression in bulk_commands(1, token_arguments):
                                reject_update(expression, "permission")
                            condition("role-gm")
                            for action, token_args, fragment in [
                                ("ambiguous", token_arguments, "Ambiguous or stale token identity"),
                                ("stale", f"'{target}'", "Ambiguous or stale token identity"),
                                ("owner-unavailable", "'Console NPC'", "Token has no owning campaign map"),
                            ]:
                                for label, expression in bulk_commands(1, token_args):
                                    (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                    reject_update(expression, fragment)
                                    after_denial = property_snapshot(f"bulk-{action}-{label}")
                                    assert after_denial["clientChanges"] == after_denial["serverChanges"] == bulk_after["clientChanges"]
                            assert console_value("[h: setCurrentMap('IsometricGrid')]") == ""
                            assert fixture_state("bulk-state-after-denials") == bulk_after

                            flip_before = fixture_state("token-flip-before")
                            assert flip_before["activeMap"] != grass["id"]
                            assert all(not flip_before[side][axis] for side in ("client", "server")
                                       for axis in ("x", "y", "iso"))

                            def flip_commands(token_args):
                                return [(axis, f"flipToken{suffix}({token_args})")
                                        for axis, suffix in [("x", "X"), ("y", "Y"), ("iso", "Iso")]]

                            flip_results = {}
                            flags = dict.fromkeys(("x", "y", "iso"), False)
                            for phase, enabled in [("on", True), ("off", False)]:
                                for axis, expression in flip_commands(token_arguments):
                                    (stage / "server-property-applied").unlink(missing_ok=True)
                                    assert console_value(expression) == ("1" if enabled else "0")
                                    wait_for_file(stage / "server-property-applied")
                                    flags[axis] = enabled
                                    result = fixture_state(f"token-flip-{axis}-{phase}")
                                    assert result["activeMap"] == flip_before["activeMap"]
                                    for side in ("client", "server"):
                                        assert result[side] == flip_before[side] | flags
                                        assert result[side]["mapId"] == grass["id"] and result[side]["tokenId"] == target
                                        assert result[f"{side}Changes"] == flip_before[f"{side}Changes"] + len(flip_results) + 1
                                    assert result["senderChanges"] == flip_before["senderChanges"] + len(flip_results) + 1
                                    flip_results[f"{axis}-{phase}"] = result
                            flip_after = flip_results["iso-off"]

                            for _, expression in flip_commands("'unknown fixture token'"):
                                reject_update(expression, "unknown fixture token")
                            condition("role-player")
                            for _, expression in flip_commands(token_arguments):
                                reject_update(expression, "permission")
                            condition("role-gm")
                            for action, token_args, fragment in [
                                ("ambiguous", token_arguments, "Ambiguous or stale token identity"),
                                ("stale", f"'{target}'", "Ambiguous or stale token identity"),
                                ("owner-unavailable", "'Console NPC'", "Token has no owning campaign map"),
                            ]:
                                for axis, expression in flip_commands(token_args):
                                    (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                    reject_update(expression, fragment)
                                    after_denial = property_snapshot(f"flip-{action}-{axis}")
                                    assert after_denial["clientChanges"] == after_denial["serverChanges"] == flip_after["clientChanges"]
                            assert console_value("[h: setCurrentMap('IsometricGrid')]") == ""
                            assert fixture_state("token-flip-after-denials") == flip_after

                            assert console_value("[h: setCurrentMap('Console destination')]") == ""
                            dimensions_before = fixture_state("dimension-write-before")
                            assert dimensions_before["activeMap"] == ids["destination"]
                            for axis in ("width", "height"):
                                assert dimensions_before["client"][axis] != dimensions_before["other" + axis.capitalize()]
                            assert dimensions_before["client"]["snapped"]

                            def dimension_commands(token_args):
                                return [("width", f"setTokenWidth(60, {token_args})"),
                                        ("height", f"setTokenHeight(54, {token_args})")]

                            dimension_results = {}
                            previous = dimensions_before
                            for phase, axis, magnitude in [("snapped", "width", 60), ("free", "height", 36),
                                                           ("snapped", "height", 54), ("free", "width", 90)]:
                                if phase == "snapped" and not previous["client"]["snapped"]:
                                    (stage / "server-property-applied").unlink(missing_ok=True)
                                    assert console_value(f"resetSize({token_arguments})") == ""
                                    wait_for_file(stage / "server-property-applied")
                                    previous = fixture_state("dimension-write-resnapped")
                                label = f"{phase}-{axis}"
                                (stage / "server-property-applied").unlink(missing_ok=True)
                                value = console_value(f"setToken{axis.capitalize()}({magnitude}, {token_arguments})")
                                assert float(value) == magnitude, value
                                wait_for_file(stage / "server-property-applied")
                                result = fixture_state(f"dimension-write-{label}")
                                assert result["activeMap"] == dimensions_before["activeMap"]
                                assert result["activeReads"] == previous["activeReads"]
                                assert result["inactiveReads"] == previous["inactiveReads"] + 1
                                for side in ("client", "server"):
                                    old = previous[side]
                                    width = magnitude if axis == "width" else old["width"]
                                    height = magnitude if axis == "height" else old["height"]
                                    assert result[side] == old | {"width": width, "height": height, "snapped": False,
                                                                  "scaleX": width / old["imageWidth"],
                                                                  "scaleY": height / old["imageHeight"]}
                                    assert result[side]["mapId"] == grass["id"] and result[side]["tokenId"] == target
                                    assert result[f"{side}Changes"] == previous[f"{side}Changes"] + 1
                                assert result["senderChanges"] == previous["senderChanges"] + 1
                                dimension_results[label] = result
                                previous = result
                            dimensions_after = previous

                            for name in ("setTokenWidth", "setTokenHeight"):
                                reject_update(f"{name}('bad dimension', {token_arguments})", "bad dimension")
                            for _, expression in dimension_commands("'unknown fixture token'"):
                                reject_update(expression, "unknown fixture token")
                            condition("role-player")
                            for _, expression in dimension_commands(token_arguments):
                                reject_update(expression, "permission")
                            condition("role-gm")
                            for action, token_args, fragment in [
                                ("ambiguous", token_arguments, "Ambiguous or stale token identity"),
                                ("stale", f"'{target}'", "Ambiguous or stale token identity"),
                                ("owner-unavailable", "'Console NPC'", "Token has no owning campaign map"),
                            ]:
                                for axis, expression in dimension_commands(token_args):
                                    (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                    reject_update(expression, fragment)
                                    after_denial = property_snapshot(f"resize-{action}-{axis}")
                                    assert after_denial["clientChanges"] == after_denial["serverChanges"] == dimensions_after["clientChanges"]
                            assert console_value("[h: setCurrentMap('Console destination')]") == ""
                            assert fixture_state("dimension-write-after-denials") == dimensions_after

                            def property_schema_commands(token_args):
                                return [("type", f"setPropertyType('Console Compatibility', {token_args})"),
                                        ("reset", f"resetProperty('CONSOLEPROBE', {token_args})")]

                            schema_before = fixture_state("property-schema-before")
                            assert schema_before["activeMap"] == ids["destination"]
                            assert schema_before["client"]["raw"] == schema_before["server"]["raw"] == "42"
                            schema_results = {}
                            schema_commands = dict(property_schema_commands(token_arguments))
                            for key, expression, type_name, raw, fallback in [
                                ("type", schema_commands["type"], "Console Compatibility", "42", "17"),
                                ("reset", schema_commands["reset"], "Console Compatibility", "", "17"),
                                ("unlisted", f"setPropertyType('Unlisted Fixture Type', {token_arguments})",
                                 "Unlisted Fixture Type", "", ""),
                                ("restore", schema_commands["type"], "Console Compatibility", "", "17"),
                            ]:
                                (stage / "server-property-applied").unlink(missing_ok=True)
                                assert console_value(expression) == ""
                                wait_for_file(stage / "server-property-applied")
                                result = fixture_state(f"property-schema-{key}")
                                assert result["activeMap"] == schema_before["activeMap"]
                                for side in ("client", "server"):
                                    assert result[side] == schema_before[side] | {
                                        "type": type_name, "raw": raw, "fallback": fallback,
                                        "overridePresent": bool(raw)}
                                    assert result[side]["mapId"] == grass["id"] and result[side]["tokenId"] == target
                                    assert result[f"{side}Changes"] == schema_before[f"{side}Changes"] + len(schema_results) + 1
                                assert result["senderChanges"] == schema_before["senderChanges"] + len(schema_results) + 1
                                assert console_value(f"getPropertyType({token_arguments})") == type_name
                                assert console_value(f"getRawProperty('ConsoleProbe', {token_arguments})") == raw
                                if raw or fallback:
                                    assert console_value(f"getProperty('ConsoleProbe', {token_arguments})") == (raw or fallback)
                                schema_results[key] = result
                            schema_after = schema_results["restore"]

                            for _, expression in property_schema_commands("'unknown fixture token'"):
                                reject_update(expression, "unknown fixture token")
                            condition("role-player")
                            for _, expression in property_schema_commands(token_arguments):
                                reject_update(expression, "permission")
                            condition("role-gm")
                            for action, token_args, fragment in [
                                ("ambiguous", token_arguments, "Ambiguous or stale token identity"),
                                ("stale", f"'{target}'", "Ambiguous or stale token identity"),
                                ("owner-unavailable", "'Console NPC'", "Token has no owning campaign map"),
                            ]:
                                for label, expression in property_schema_commands(token_args):
                                    (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                    reject_update(expression, fragment)
                                    denial = property_snapshot(f"property-{action}-{label}")
                                    assert denial["clientChanges"] == denial["serverChanges"] == schema_after["clientChanges"]
                            assert console_value("[h: setCurrentMap('Console destination')]") == ""
                            assert fixture_state("property-schema-after-denials") == schema_after

                            def layout_commands(token_args):
                                return [("shape", f"setTokenShape(' top down ', {token_args})"),
                                        ("layout", f"setTokenLayoutProps(1.25, -7, 9, {token_args})"),
                                        ("snap", f"setTokenSnapToGrid(1, {token_args})")]

                            layout_before = fixture_state("token-layout-before")
                            assert layout_before["activeMap"] == ids["destination"]
                            layout_results = {}
                            layout = dict(layout_commands(token_arguments))
                            expected_changes = {}
                            for label, expression, message, changed in [
                                ("shape", layout["shape"], "TOP_DOWN", {"shape": "TOP_DOWN"}),
                                ("layout", layout["layout"], "", {"scale": 1.25, "anchorX": -7, "anchorY": 9}),
                                ("partial", f"setTokenLayoutProps('', '', -11, {token_arguments})", "", {"anchorY": -11}),
                                ("unsnap", f"setTokenSnapToGrid(0, {token_arguments})", "0", {"snapToGrid": False}),
                                ("snap", layout["snap"], "1", {"snapToGrid": True}),
                            ]:
                                (stage / "server-property-applied").unlink(missing_ok=True)
                                assert console_value(expression) == message
                                wait_for_file(stage / "server-property-applied")
                                result = fixture_state(f"token-layout-{label}")
                                expected_changes.update(changed)
                                assert result["activeMap"] == layout_before["activeMap"]
                                for side in ("client", "server"):
                                    assert result[side] == layout_before[side] | expected_changes
                                    assert result[side]["mapId"] == grass["id"] and result[side]["tokenId"] == target
                                    assert result[f"{side}Changes"] == layout_before[f"{side}Changes"] + len(layout_results) + 1
                                assert result["senderChanges"] == layout_before["senderChanges"] + len(layout_results) + 1
                                layout_results[label] = result
                            assert console_value(f"getTokenShape({token_arguments})") == "TOP_DOWN"
                            assert json.loads(console_value(f"getTokenLayoutProps('json', {token_arguments})")) == {
                                "scale": 1.25, "xOffset": -7, "yOffset": -11}
                            layout_after = layout_results["snap"]

                            reject_update(f"setTokenShape('invalid shape', {token_arguments})", "INVALID_SHAPE")
                            reject_update(f"setTokenLayoutProps(1, 'bad anchor', 0, {token_arguments})", "bad anchor")
                            for _, expression in layout_commands("'unknown fixture token'"):
                                reject_update(expression, "unknown fixture token")
                            condition("role-player")
                            for _, expression in layout_commands(token_arguments):
                                reject_update(expression, "permission")
                            condition("role-gm")
                            for action, token_args, fragment in [
                                ("ambiguous", token_arguments, "Ambiguous or stale token identity"),
                                ("stale", f"'{target}'", "Ambiguous or stale token identity"),
                                ("owner-unavailable", "'Console NPC'", "Token has no owning campaign map"),
                            ]:
                                for label, expression in layout_commands(token_args):
                                    (stage / "token-fixture-action").write_text(action, encoding="utf-8")
                                    reject_update(expression, fragment)
                                    denial = property_snapshot(f"layout-{action}-{label}")
                                    assert denial["clientChanges"] == denial["serverChanges"] == layout_after["clientChanges"]
                            assert console_value("[h: setCurrentMap('Console destination')]") == ""
                            assert fixture_state("token-layout-after-denials") == layout_after
                            schema_before_disconnect = fixture_state("property-schema-before-disconnect")
                            dimensions_before_disconnect = fixture_state("dimension-write-before-disconnect")
                            flip_before_disconnect = fixture_state("token-flip-before-disconnect")
                            bulk_before_disconnect = fixture_state("bulk-state-before-disconnect")
                            bar_before_disconnect = fixture_state("token-bar-before-disconnect")
                            order_before_disconnect = fixture_state("draw-order-before-disconnect")
                            size_before_disconnect = fixture_state("token-size-before-disconnect")
                            (stage / "token-fixture-action").write_text("disconnect", encoding="utf-8")
                            disconnected = [f"setSpeechName('disconnected', '{target}', 'Grasslands')",
                                            f"setSize('Huge', '{target}', 'Grasslands')",
                                            f"resetSize('{target}', 'Grasslands')"]
                            disconnected.extend(expression for _, expression in order_commands(f"'{target}', 'Grasslands'"))
                            disconnected.extend(expression for _, expression in bar_commands(f"'{target}', 'Grasslands'"))
                            disconnected.extend(expression for _, expression in bulk_commands(1, token_arguments))
                            disconnected.extend(expression for _, expression in flip_commands(token_arguments))
                            disconnected.extend(expression for _, expression in dimension_commands(token_arguments))
                            disconnected.extend(expression for _, expression in property_schema_commands(token_arguments))
                            disconnected.extend(expression for _, expression in layout_commands(token_arguments))
                            for expression in disconnected:
                                error_log = args.evidence / "success.stderr.log"
                                before = error_log.read_text(encoding="utf-8").count('{"code":"native_request_rejected"}')
                                write(console, expression)
                                console_status()
                                assert error_log.read_text(encoding="utf-8").count('{"code":"native_request_rejected"}') == before + 1
                            assert fixture_state("token-size-retired") == size_before_disconnect
                            assert fixture_state("draw-order-retired") == order_before_disconnect
                            assert fixture_state("token-bar-retired") == bar_before_disconnect
                            assert fixture_state("bulk-state-retired") == bulk_before_disconnect
                            assert fixture_state("token-flip-retired") == flip_before_disconnect
                            assert fixture_state("dimension-write-retired") == dimensions_before_disconnect
                            assert fixture_state("property-schema-retired") == schema_before_disconnect
                            assert fixture_state("token-layout-retired") == layout_after
                            (args.evidence / "native-get-tokens.json").write_text(json.dumps(
                                dict(console=values, nativeChatExpression=comparison, nativeChat=chat,
                                     fixtureIds=ids, nativeErrors=errors, contextClean=True,
                                     hiddenMapChange=True, hiddenLocalMessage=True,
                                     propertyBefore=initial, propertyAfter=settled,
                                     retiredSessionRejected=True, tokenDimensions=dimensions_observed,
                                     dimensionErrors=errors[5:10], drawings=drawing_results,
                                     drawingErrors=drawing_errors, drawingModelReads=drawing_observed,
                                     explicitDrawingWithoutCurrentMap=True, nativeModelReads=model_state,
                                     nativeSpatialFilters=spatial, spatialFilterErrors=spatial_errors,
                                     coordinateMeasurement=measurement_results,
                                     sharedTokenUpdates={"before": before_updates, "after": after_updates},
                                     sharedTokenSizing=size_results, sharedDrawOrder=order_results,
                                     sharedTokenBars=bar_results, sharedBulkStates=bulk_results,
                                     sharedTokenFlips=flip_results,
                                     sharedDimensionWrites=dimension_results,
                                     sharedPropertySchema=schema_results, sharedTokenLayout=layout_results), indent=2), encoding="utf-8")
                        assert sum(event["type"] == "runtime_state_changed" and event["data"]["state"] == "ready"
                                   for event in peer.events) == 1
                        if case != "eof":
                            write(console, "detach")
                            assert console.wait(timeout=10) == 0
                        if args.file_new and case == "success":
                            fresh_grant = secrets.token_hex(32)
                            write(owner, f"grant-operate {fresh_grant}")
                            assert receive(owner.stdout)["event"] == "operate_grant_ready"
                            with controllers["connect"](pipe) as direct:
                                assert receive(direct)["event"] == "controller_auth_required"
                                direct.write((json.dumps({"operation": "attach", "operateGrant": fresh_grant}) + "\n").encode())
                                assert receive(direct)["data"]["permission"] == "operate"
                                for label, parameters, code in (
                                        ("stale", {"expectedCampaignId": original["id"]}, "state_unavailable"),
                                        ("missing-id", {}, "invalid_request")):
                                    denied = controllers["request"](direct, label, "file_new", **parameters)
                                    assert denied["error"]["code"] == code, denied
                                assert controllers["ok"](direct, "after-rejections", "get_campaign_info")["id"] == campaigns[1]
                        mcp.stdin.close()
                        mcp.stdin = None
                        # Drain outstanding notifications so stdout backpressure cannot delay MCP's EOF handling.
                        mcp.communicate(timeout=10)
                        assert mcp.returncode == 0
                        write(owner, "shutdown")
                    else:
                        expected = {"failure": "personal_roster_failed", "abrupt": "unexpected_jvm_exit",
                                    "cancel": "startup_cancelled"}[case]
                        failed = event_until(mcp.stdout, peer.events,
                                             lambda event: event["data"].get("state") == "ApplicationFailed")
                        assert failed["data"]["failureCode"] == expected, failed
                    assert owner.wait(timeout=12) == (1 if case in ("failure", "abrupt") else 0)
                    assert (stage / "java-ready").exists() == (case in ("success", "preparation", "disconnect", "eof"))
                    assert not (stage / "early-java-input").exists()
                    assert not owner.stdout.read(), "Unexpected owner_ready"

            lines = (args.evidence / f"{case}.stderr.log").read_text(encoding="utf-8").splitlines()
            records = [json.loads(line) for line in lines if line.startswith('{"component":"maptool_lifecycle"')]
            exited, = (record for record in records if record["event"] == "java_process_exited")
            assert exited["details"]["exitCode"] == {"failure": 1, "abrupt": 17}.get(case, 0), exited
            cleanup, = (record["details"] for record in records if record["event"] == "adapter_cleanup_complete")
            if case == "abrupt":
                assert cleanup["outcome"] == "unexpected_child_exit", cleanup
            else:
                assert (stage / "native-cleanup").exists(), case
                if case in ("success", "services", "preparation", "disconnect", "eof"):
                    assert cleanup["outcome"] == "graceful_shutdown", cleanup
            if args.movement_history:
                parser_failures = [json.loads(line)["message"] for line in lines
                                   if line.startswith('{"code":"native_function_failed",')]
                assert any("Absent history target" in message for message in parser_failures), parser_failures
                assert any("Ambiguous or stale token identity" in message for message in parser_failures), parser_failures
                assert any("impersonat" in message.lower() for message in parser_failures), parser_failures
                assert any("getLastPath" in message and "must be a number" in message
                           for message in parser_failures), parser_failures
                for alias in ("movedOverPoints", "movedOverToken"):
                    assert any("permission" in message and alias in message for message in parser_failures), parser_failures
            if args.zone_registration:
                assert any("Active map asset is unavailable locally" in line for line in lines), lines
                assert any("Absent map" in line and "native_function_failed" in line for line in lines), lines
                for alias in ("createMap", "copyMap"):
                    assert any("permission" in line and alias in line and "native_function_failed" in line
                               for line in lines), alias
            if native_console:
                trace = (stage / "class-init.log").read_text(encoding="utf-8")
                if args.get_tokens:
                    assert "Initializing 'net/rptools/maptool/client/functions/TokenPropertyFunctions'" in trace
                if args.movement_history:
                    assert "Initializing 'net/rptools/maptool/client/functions/TokenMoveFunctions'" in trace
                    assert "Initializing 'net/rptools/maptool/client/walker/astar/AStarSquareEuclideanWalker'" not in trace
                if args.map_metadata:
                    assert "Initializing 'net/rptools/maptool/client/functions/MapFunctions'" in trace
                if args.drawing_batch:
                    assert "Initializing 'net/rptools/maptool/client/functions/DrawingSetterFunctions'" in trace
                    assert "Initializing 'net/rptools/maptool/client/functions/DrawingMiscFunctions'" in trace
                if not args.file_new:
                    assert "Initializing 'net/rptools/maptool/client/functions/DrawingGetterFunctions'" in trace
                assert "Initializing 'net/rptools/maptool/client/ui/zone/renderer/ZoneRenderer'" not in trace
                assert "Initializing 'net/rptools/maptool/client/ui/MapToolFrame'" not in trace
                shutil.copyfile(stage / "class-init.log", args.evidence / "class-init.log")
            print(f"PASS owner startup {case}", flush=True)
    assert not root.exists()


if __name__ == "__main__":
    main()
