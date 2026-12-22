// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Message;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** Pure DTO comparison shared only by isolated host and offline constructor diagnostics. */
public final class HostCopyFields {
    private static final int MAX_FIELD_PATHS = 512;
    private static final int MAX_DEPTH = 64;

    private HostCopyFields() {}

    public static Map<String, Long> differences(CampaignDto before, CampaignDto after) {
        var fields = new TreeMap<String, Long>();
        compareMessage(normalize(before), normalize(after), "campaign", fields, 0);
        return java.util.Collections.unmodifiableMap(fields);
    }

    public static boolean tokenOrderingOnly(CampaignDto before, CampaignDto after) {
        if (!normalize(before).equals(normalize(after))) return false;
        for (int index = 0; index < before.getZonesCount(); index++) {
            var oldOrder = before.getZones(index).getTokensList().stream().map(TokenDto::getId).toList();
            var newOrder = after.getZones(index).getTokensList().stream().map(TokenDto::getId).toList();
            if (!oldOrder.equals(newOrder)) return true;
        }
        return false;
    }

    public static CampaignDto normalize(CampaignDto input) {
        require(!input.getId().isBlank());
        var zoneIds = new HashSet<String>();
        var output = input.toBuilder().clearZones();
        for (var zone : input.getZonesList()) {
            require(!zone.getId().isBlank() && zoneIds.add(zone.getId()));
            var tokenIds = new HashSet<String>();
            for (var token : zone.getTokensList()) {
                require(!token.getId().isBlank() && tokenIds.add(token.getId()));
            }
            // Native Zone.tokenMap is a HashMap. Keep zone ordering and every other
            // repeated field (including macro-button, label and initiative ordering).
            var tokens = zone.getTokensList().stream().sorted(Comparator.comparing(TokenDto::getId)).toList();
            output.addZones(zone.toBuilder().clearTokens().addAllTokens(tokens));
        }
        return output.build();
    }

    public static List<String> zoneIds(CampaignDto campaign) {
        return campaign.getZonesList().stream().map(ZoneDto::getId).toList();
    }

    public static Map<String, Set<String>> tokenIds(CampaignDto campaign) {
        var result = new HashMap<String, Set<String>>();
        for (var zone : campaign.getZonesList()) {
            var ids = new HashSet<String>();
            for (var token : zone.getTokensList()) ids.add(token.getId());
            result.put(zone.getId(), ids);
        }
        return result;
    }

    private static void compareMessage(Message before, Message after, String path,
                                       Map<String, Long> differences, int depth) {
        require(depth <= MAX_DEPTH && before.getDescriptorForType().equals(after.getDescriptorForType()));
        if (before.equals(after)) return;
        for (var field : before.getDescriptorForType().getFields()) {
            String child = path + "." + field.getName();
            if (field.isMapField()) {
                compareMap(field, before, after, child, differences, depth);
            } else if (field.isRepeated()) {
                int beforeCount = before.getRepeatedFieldCount(field);
                int afterCount = after.getRepeatedFieldCount(field);
                if (beforeCount != afterCount) add(differences, child + ".length", Math.abs(beforeCount - afterCount));
                for (int index = 0; index < Math.min(beforeCount, afterCount); index++) {
                    compareValue(field, before.getRepeatedField(field, index), after.getRepeatedField(field, index),
                            child + "[]", differences, depth);
                }
            } else if (field.hasPresence() && before.hasField(field) != after.hasField(field)) {
                add(differences, child + ".presence", 1);
            } else if (!field.hasPresence() || before.hasField(field)) {
                compareValue(field, before.getField(field), after.getField(field), child, differences, depth);
            }
        }
        if (!before.getUnknownFields().equals(after.getUnknownFields())) add(differences, path + ".unknown_fields", 1);
    }

    private static void compareMap(FieldDescriptor field, Message before, Message after, String path,
                                   Map<String, Long> differences, int depth) {
        var key = field.getMessageType().findFieldByNumber(1);
        var value = field.getMessageType().findFieldByNumber(2);
        var beforeEntries = entries(field, key, before);
        var afterEntries = entries(field, key, after);
        var keys = new HashSet<>(beforeEntries.keySet());
        keys.addAll(afterEntries.keySet());
        for (Object item : keys) {
            if (!beforeEntries.containsKey(item) || !afterEntries.containsKey(item)) {
                add(differences, path + ".keys", 1);
            } else {
                var oldEntry = beforeEntries.get(item);
                var newEntry = afterEntries.get(item);
                compareValue(value, oldEntry.getField(value), newEntry.getField(value), path + "{}.value", differences, depth);
                if (!oldEntry.getUnknownFields().equals(newEntry.getUnknownFields())) {
                    add(differences, path + "{}.unknown_fields", 1);
                }
            }
        }
    }

    private static Map<Object, Message> entries(FieldDescriptor field, FieldDescriptor key, Message message) {
        var output = new HashMap<Object, Message>();
        for (int index = 0; index < message.getRepeatedFieldCount(field); index++) {
            var entry = (Message) message.getRepeatedField(field, index);
            require(output.put(entry.getField(key), entry) == null);
        }
        return output;
    }

    private static void compareValue(FieldDescriptor field, Object before, Object after, String path,
                                     Map<String, Long> differences, int depth) {
        if (field.getJavaType() == FieldDescriptor.JavaType.MESSAGE) {
            compareMessage((Message) before, (Message) after, path, differences, depth + 1);
        } else if (!Objects.equals(before, after)) {
            add(differences, path, 1);
        }
    }

    private static void add(Map<String, Long> differences, String path, int count) {
        require(path.length() <= 512);
        differences.merge(path, (long) count, Math::addExact);
        require(differences.size() <= MAX_FIELD_PATHS);
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Host-copy field diagnostic rejected");
    }
}
