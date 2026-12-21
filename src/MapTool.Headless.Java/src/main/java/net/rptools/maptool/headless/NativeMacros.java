// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.util.*;
import net.rptools.maptool.model.*;

/** Inventory of synchronized native macro buttons, with client-local context. */
final class NativeMacros {
    static Object list(Campaign campaign, Map<String, Object> context, JsonObject parameters) {
        String scope = parameters.has("scope") && parameters.get("scope").isJsonPrimitive()
                && parameters.get("scope").getAsJsonPrimitive().isString()
                ? parameters.get("scope").getAsString() : "";
        if (!Set.of("all", "context", "campaign", "gm", "token", "library").contains(scope))
            throw new IllegalArgumentException("Unknown macro scope");
        var macros = new ArrayList<Map<String, Object>>();
        if (Set.of("all", "context", "campaign").contains(scope)) {
            for (var macro : campaign.getMacroButtonPropertiesArray())
                macros.add(summary("campaign", "", "", "", false, macro.getIndex(), macro));
        }
        if (Set.of("all", "context", "gm").contains(scope)) {
            for (var macro : campaign.getGmMacroButtonPropertiesArray())
                macros.add(summary("gm", "", "", "", false, macro.getIndex(), macro));
        }
        if (Set.of("all", "context", "token", "library").contains(scope)) {
            for (var zone : campaign.getZones()) {
                String mapId = zone.getId().toString();
                for (var token : zone.getAllTokens()) {
                    String tokenId = token.getId().toString();
                    boolean selected = mapId.equals(context.get("mapId"))
                            && ((List<?>) context.get("tokenIds")).contains(tokenId);
                    String name = token.getName();
                    boolean library = name != null && name.length() > 4
                            && name.regionMatches(true, 0, "Lib:", 0, 4);
                    if (scope.equals("library") && !library
                            || scope.equals("context") && !selected && !library) continue;
                    for (var entry : token.getMacroPropertiesMap(false).entrySet()) {
                        macros.add(summary(library ? "library" : "token", mapId, tokenId,
                                Objects.toString(name, ""), selected, entry.getKey(), entry.getValue()));
                    }
                }
            }
        }
        return Map.of("scope", scope, "context", context, "macros", macros,
                "coverage", Map.of("campaign", "synchronized", "gm", "synchronized",
                        "token", "synchronized", "library", "library-token candidates",
                        "global", "unavailable", "addOn", "unavailable", "builtIn", "unavailable",
                        "dynamicFunctions", "unavailable", "executionContext", "not established"));
    }

    private static Map<String, Object> summary(String category, String mapId, String tokenId,
            String tokenName, boolean selected, int index, MacroButtonProperties macro) {
        var dto = macro.toDto();
        var result = new LinkedHashMap<String, Object>();
        result.put("category", category);
        result.put("mapId", mapId);
        result.put("tokenId", tokenId);
        result.put("tokenName", tokenName);
        result.put("selected", selected);
        result.put("index", index);
        result.put("buttonIndex", dto.getIndex());
        result.put("id", dto.getMacroId());
        result.put("label", dto.getLabel());
        result.put("group", dto.getGroup());
        result.put("sortBy", dto.getSortby());
        result.put("autoExecute", dto.getAutoExecute());
        result.put("applyToTokens", dto.getApplyToTokens());
        result.put("allowPlayerEdits", dto.getAllowPlayerEdits());
        result.put("includeLabel", dto.getIncludeLabel());
        return result;
    }
}
