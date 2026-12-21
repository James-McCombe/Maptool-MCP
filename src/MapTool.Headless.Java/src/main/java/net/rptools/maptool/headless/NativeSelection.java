// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.util.*;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.ui.zone.SelectionModel;
import net.rptools.maptool.model.*;

/** Client-local map context, serialized with native campaign events on the EDT. */
final class NativeSelection {
    private Campaign campaign;
    private boolean reconciling;
    private Zone current;
    private final Map<Zone, SelectionModel> models = new IdentityHashMap<>();

    NativeSelection() {
        new net.rptools.maptool.events.MapToolEventBus().getMainEventBus().register(this);
    }

    @com.google.common.eventbus.Subscribe
    public void selectionChanged(SelectionModel.SelectionChanged event) {
        if (!reconciling && event.zone() == current) notifyChange();
    }

    private SelectionModel model() {
        if (current == null) throw new IllegalArgumentException("No current map");
        return models.computeIfAbsent(current, SelectionModel::new);
    }

    Zone currentZone() { return current; }

    void switchTo(Zone zone) {
        if (zone == null || campaign == null || campaign.getZone(zone.getId()) != zone)
            throw new IllegalArgumentException("Unknown map");
        if (current != zone) {
            current = zone;
            notifyChange();
        }
    }

    SelectionModel selectionFor(Zone zone) {
        if (zone == null || campaign == null || campaign.getZone(zone.getId()) != zone)
            throw new IllegalArgumentException("No current map");
        return models.computeIfAbsent(zone, SelectionModel::new);
    }

    Map<String, Object> state() {
        return Map.of("mapId", current == null ? "" : current.getId().toString(),
                "tokenIds", current == null ? List.of() : model().getSelectedTokenIds().stream()
                        .map(GUID::toString).sorted().toList());
    }

    boolean hasCurrentMap(MapToolClient client) {
        return campaign == client.getCampaign() && current != null
                && campaign.getZone(current.getId()) == current;
    }

    private void notifyChange() {
        NativeAdapter.event("selection_changed", state());
    }

    void reconcile(MapToolClient client) {
        var next = client.getCampaign();
        var before = state();
        if (campaign != next) {
            campaign = next;
            models.clear();
            current = null;
            if (next.getLandingMapId() != null) current = next.getZone(next.getLandingMapId());
            if (current == null) current = next.getZones().stream().findFirst().orElse(null);
        } else {
            var old = current;
            models.entrySet().removeIf(e -> next.getZone(e.getKey().getId()) != e.getKey());
            if (old != null) current = next.getZone(old.getId());
            reconciling = true;
            try {
                for (var entry : models.entrySet()) {
                    var zone = entry.getKey();
                    var model = entry.getValue();
                    var missing = model.getSelectedTokenIds().stream()
                            .filter(id -> zone.getToken(id) == null).toList();
                    if (!missing.isEmpty()) model.removeTokensFromSelection(missing);
                }
            } finally {
                reconciling = false;
            }
        }
        if (!before.equals(state())) notifyChange();
    }

    private Zone resolve(JsonObject parameters) {
        var id = parameters.get("mapId").getAsJsonPrimitive();
        if (!id.isString()) throw new IllegalArgumentException("Invalid map");
        return campaign.getZones().stream().filter(z -> z.getId().toString().equals(id.getAsString()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown map"));
    }

    Object execute(MapToolClient client, String operation, JsonObject parameters) {
        reconcile(client);
        switch (operation) {
            case "get_current_map", "get_selected_tokens" -> { return state(); }
            case "set_current_map" -> {
                switchTo(resolve(parameters));
            }
            case "select_tokens" -> {
                var zone = resolve(parameters);
                if (zone != current) throw new IllegalArgumentException("Map is not current");
                var ids = new ArrayList<GUID>();
                for (var value : parameters.getAsJsonArray("tokenIds")) {
                    if (!value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Invalid token");
                    var id = GUID.valueOf(value.getAsString());
                    if (zone.getToken(id) == null) throw new IllegalArgumentException("Unknown token");
                    ids.add(id);
                }
                model().replaceSelection(ids);
            }
            case "clear_selection" -> {
                model().replaceSelection(List.of());
            }
            default -> throw new IllegalArgumentException("Unknown selection operation");
        }
        return state();
    }
}
