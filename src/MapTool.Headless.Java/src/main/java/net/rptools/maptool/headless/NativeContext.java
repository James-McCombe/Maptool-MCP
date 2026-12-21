// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.List;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.ui.zone.SelectionModel;
import net.rptools.maptool.client.ui.zone.renderer.ZoneRenderer;
import net.rptools.maptool.model.*;

/** Native model access shared by adapted interpreter call sites and desktop renderers. */
public final class NativeContext {
    private NativeContext() {}

    public static boolean headless() { return Boolean.getBoolean("maptool.stageOne"); }

    public static Zone currentZone() {
        if (headless()) return NativeAdapter.selection.currentZone();
        var renderer = MapTool.getFrame().getCurrentZoneRenderer();
        return renderer == null ? null : renderer.getZone();
    }

    public static List<Zone> zones() {
        if (headless()) return MapTool.getCampaign().getZones();
        return MapTool.getFrame().getZoneRenderers().stream().map(ZoneRenderer::getZone).toList();
    }

    public static Zone zoneByName(String name) {
        if (headless()) return zones().stream().filter(z -> name.equals(z.getName())).findFirst().orElse(null);
        var renderer = MapTool.getFrame().getZoneRenderer(name);
        return renderer == null ? null : renderer.getZone();
    }

    public static Zone zoneById(GUID id) {
        if (headless()) return MapTool.getCampaign().getZone(id);
        var renderer = MapTool.getFrame().getZoneRenderer(id);
        return renderer == null ? null : renderer.getZone();
    }

    public static void switchMap(Zone zone) {
        if (headless()) NativeAdapter.selection.switchTo(zone);
        else MapTool.getFrame().setCurrentZoneRenderer(MapTool.getFrame().getZoneRenderer(zone));
    }

    public static SelectionModel selection(Zone zone) {
        if (headless()) return NativeAdapter.selection.selectionFor(zone);
        return MapTool.getFrame().getZoneRenderer(zone).getSelectionModel();
    }

    public static List<Token> selected(Zone zone) {
        if (zone == null) return List.of();
        if (!headless()) return MapTool.getFrame().getZoneRenderer(zone).getSelectedTokensList();
        return selection(zone).getSelectedTokenIds().stream().map(zone::getToken)
                .filter(java.util.Objects::nonNull).toList();
    }

    public static Token tokenById(GUID id) {
        if (id == null) return null;
        var current = currentZone();
        var token = current == null ? null : current.getToken(id);
        if (token != null) return token;
        for (var zone : zones()) {
            token = zone.getToken(id);
            if (token != null) return token;
        }
        return null;
    }
}
