// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import java.util.*;
import java.util.regex.Pattern;
import net.rptools.maptool.model.*;
import net.rptools.maptool.server.proto.MacroButtonPropertiesDto;

/** Inventory of synchronized native macro buttons, with client-local context. */
final class NativeMacros {
    private static final Pattern CALL = Pattern.compile("(?<![\\w.])([A-Za-z_][\\w]*(?:\\.[A-Za-z_][\\w]*)*+)\\s*\\(");
    private static final Pattern LOCATION = Pattern.compile("(?i)@(?:campaign|gm|global|token|this|lib:[\\w.-]+)\\b|lib://[\\w.-]+");

    static Object inspect(Campaign campaign, Map<String, Object> context, JsonObject parameters) {
        String category = NativeAdapter.requireString(parameters, "category");
        String id = NativeAdapter.requireString(parameters, "id");
        int index = index(parameters);
        Token token = null;
        String mapId = "", tokenId = "", tokenName = "";
        MacroButtonProperties macro;
        if (category.equals("campaign") || category.equals("gm")) {
            if (parameters.has("mapId") || parameters.has("tokenId"))
                throw new IllegalArgumentException("Unexpected token context");
            var buttons = category.equals("campaign") ? campaign.getMacroButtonPropertiesArray()
                    : campaign.getGmMacroButtonPropertiesArray();
            var matches = buttons.stream().filter(b -> b.getIndex() == index
                    && b.getMacroUUID().equals(id)).toList();
            if (matches.size() != 1) throw new IllegalArgumentException("Missing or ambiguous macro");
            macro = matches.getFirst();
        } else if (category.equals("token") || category.equals("library")) {
            mapId = NativeAdapter.requireString(parameters, "mapId");
            tokenId = NativeAdapter.requireString(parameters, "tokenId");
            var zone = campaign.getZone(GUID.valueOf(mapId));
            if (zone == null) throw new IllegalArgumentException("Unknown map");
            token = zone.getToken(GUID.valueOf(tokenId));
            if (token == null || category.equals("library") != isLibrary(token.getName()))
                throw new IllegalArgumentException("Unknown token or category");
            tokenName = Objects.toString(token.getName(), "");
            macro = findTokenMacro(token, index, id);
        } else throw new IllegalArgumentException("Unknown category");

        var dto = macro.toDto();
        boolean currentMap = token != null && mapId.equals(context.get("mapId"));
        boolean selected = currentMap && ((List<?>) context.get("tokenIds")).contains(tokenId);
        var identity = summary(category, mapId, tokenId, tokenName, selected, index, macro);
        var requirements = new LinkedHashMap<String, Object>();
        requirements.put("ownerOnCurrentMap", currentMap);
        requirements.put("ownerSelected", selected);
        requirements.put("buttonContext", dto.getApplyToTokens() ? "selected tokens on current map"
                : token == null ? "no associated token" : "associated token on current map");
        requirements.put("applyToSelectedTokens", dto.getApplyToTokens());
        requirements.put("autoExecute", dto.getAutoExecute());
        requirements.put("qualifiedLocation", category.equals("library") ? "@" + tokenName : "@" + category);
        requirements.put("resolverTokenRequiredForAtToken", true);
        requirements.put("selectionRequiredByApplyFlag", dto.getApplyToTokens());
        requirements.put("selectedTokenCount", ((List<?>) context.get("tokenIds")).size());
        requirements.put("actualInvocationContext", "not established");
        requirements.put("argumentContract", "unknown");
        if (token != null) {
            requirements.put("tokenOwners", token.getOwners().stream().sorted().toList());
            requirements.put("ownedByAll", token.isOwnedByAll());
        }
        return Map.of("identity", identity, "definition", definition(dto), "context", context,
                "requirements", requirements, "sourceHints", sourceHints(dto.getCommand()));
    }

    private static int index(JsonObject parameters) {
        var value = parameters.get("index");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Invalid index");
        return value.getAsBigDecimal().intValueExact();
    }

    private static MacroButtonProperties findTokenMacro(Token token, int index, String id) {
        var macro = token.getMacroPropertiesMap(false).get(index);
        if (macro == null || !macro.getMacroUUID().equals(id))
            throw new IllegalArgumentException("Unknown macro identity");
        return macro;
    }

    private static Object definition(MacroButtonPropertiesDto dto) {
        try {
            return JsonParser.parseString(JsonFormat.printer().alwaysPrintFieldsWithNoPresence().print(dto));
        } catch (InvalidProtocolBufferException error) {
            throw new IllegalStateException("Native definition unavailable");
        }
    }

    static List<Map<String, Object>> listToken(Token token) {
        return token.getMacroPropertiesMap(false).entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> buttonSummary(entry.getKey(), entry.getValue().toDto())).toList();
    }

    static Map<String, Object> inspectToken(Token token, JsonObject parameters) {
        int index = index(parameters);
        String id = NativeAdapter.requireString(parameters, "id");
        boolean includeSource = false;
        if (parameters.has("includeSource")) {
            var value = parameters.get("includeSource");
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
                throw new IllegalArgumentException("Invalid includeSource");
            includeSource = value.getAsBoolean();
        }
        var macro = findTokenMacro(token, index, id);
        var dto = macro.toDto();
        var result = new LinkedHashMap<String, Object>();
        result.put("identity", buttonSummary(index, dto));
        result.put("sourceHints", sourceHints(dto.getCommand()));
        result.put("advertisedLibraries", NativeAddOns.advertisedIdentities());
        if (includeSource) result.put("definition", definition(dto));
        return result;
    }

    private static boolean isLibrary(String name) {
        return name != null && name.length() > 4 && name.regionMatches(true, 0, "Lib:", 0, 4);
    }

    static Object sourceHints(String command) {
        var calls = CALL.matcher(command).results().map(m -> m.group(1)).distinct().sorted().toList();
        var locations = LOCATION.matcher(command).results().map(m -> m.group()).distinct().sorted().toList();
        return Map.of("analysis", "lexical candidates", "callNames", calls, "locations", locations,
                "mentionsMacroArgs", command.toLowerCase(Locale.ROOT).contains("macro.args"),
                "dependenciesResolved", false);
    }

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
                    boolean library = isLibrary(name);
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
        var result = new LinkedHashMap<String, Object>();
        result.put("category", category);
        result.put("mapId", mapId);
        result.put("tokenId", tokenId);
        result.put("tokenName", tokenName);
        result.put("selected", selected);
        result.putAll(buttonSummary(index, macro.toDto()));
        return result;
    }

    private static Map<String, Object> buttonSummary(int index, MacroButtonPropertiesDto dto) {
        var result = new LinkedHashMap<String, Object>();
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
