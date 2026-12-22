// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.*;
import net.rptools.maptool.model.Token;

/** Compact observations of raw stored property changes, without evaluating defaults or expressions. */
final class NativePropertyChanges {
    private static final int MAX_NAMES = 512;
    private static final int MAX_NAME_LENGTH = 256;
    private static final int MAX_CHANGED = 32;
    private static final int MAX_VALUE_LENGTH = 512;
    private static final int ORDINARY_COMPARISON_LENGTH = 4096;
    private static final int MAX_COMPARISON_WORK = MAX_NAMES * ORDINARY_COMPARISON_LENGTH;
    private static final int MAX_RETAINED_LENGTH = 4096;

    private final List<PropertyPair> changes = new ArrayList<>();
    private boolean incomplete;
    private int remaining = MAX_RETAINED_LENGTH;
    private int comparisonWork = MAX_COMPARISON_WORK;
    private int reservedComparisonWork;

    static NativePropertyChanges unchanged() {
        return new NativePropertyChanges();
    }

    private static NativePropertyChanges unknown() {
        var result = unchanged();
        result.incomplete = true;
        return result;
    }

    private record RawSide(boolean present, Object value) {}
    private record PropertyPair(String name, RawSide previous, RawSide current) {
        int ordinaryWork() {
            if (previous.value != current.value && previous.value instanceof String oldText
                    && current.value instanceof String newText && oldText.length() == newText.length()
                    && oldText.length() <= ORDINARY_COMPARISON_LENGTH)
                return oldText.length();
            return 0;
        }
    }
    private static final RawSide ABSENT = new RawSide(false, null);

    // The native public key-set accessor copies the names. Cap our processing
    // immediately after this unavoidable native copy; do not copy values.
    static NativePropertyChanges compare(Token before, Token after) {
        try {
            var oldNames = before.getPropertyNamesRaw();
            if (oldNames.size() > MAX_NAMES) return unknown();
            var newNames = after.getPropertyNamesRaw();
            if (newNames.size() > MAX_NAMES) return unknown();
            var result = unchanged();
            var names = new TreeSet<String>();
            for (String name : oldNames) result.addName(names, name);
            for (String name : newNames) result.addName(names, name);
            // Keep at most the bounded union of names and references to raw values.
            // Reserve only actual ordinary string comparison lengths before any long
            // comparison, so even late small fields retain their full allowance.
            var pairs = new ArrayList<PropertyPair>(names.size());
            for (String name : names) {
                var previous = oldNames.contains(name) ? new RawSide(true, before.getProperty(name)) : ABSENT;
                var current = newNames.contains(name) ? new RawSide(true, after.getProperty(name)) : ABSENT;
                var pair = new PropertyPair(name, previous, current);
                pairs.add(pair);
                result.reservedComparisonWork += pair.ordinaryWork();
            }
            for (var pair : pairs) {
                result.reservedComparisonWork -= pair.ordinaryWork();
                result.compare(pair);
            }
            return result;
        } catch (RuntimeException error) {
            // Failure to observe reliably must not interrupt application of native events.
            return unknown();
        }
    }

    private void addName(Set<String> names, String name) {
        if (name == null || name.length() > MAX_NAME_LENGTH || name.isBlank()) incomplete = true;
        else names.add(name);
    }

    /** Transient capture for a setter that mutates the existing token instance in place. */
    record Single(String name, RawSide side, boolean known) {
        static Single capture(Token token, String requestedName) {
            if (requestedName.length() > MAX_NAME_LENGTH || requestedName.isBlank())
                return new Single(null, ABSENT, false);
            try {
                var names = token.getPropertyNamesRaw();
                if (names.size() > MAX_NAMES) return new Single(null, ABSENT, false);
                // CaseInsensitiveHashMap normalizes using String.toLowerCase().
                String normalizedName = requestedName.toLowerCase();
                for (String name : names) {
                    if (name == null || name.length() > MAX_NAME_LENGTH)
                        return new Single(null, ABSENT, false);
                    if (name.toLowerCase().equals(normalizedName))
                        return new Single(name, new RawSide(true, token.getProperty(name)), true);
                }
                return new Single(null, ABSENT, true);
            } catch (RuntimeException error) {
                return new Single(null, ABSENT, false);
            }
        }

        NativePropertyChanges compare(Single current) {
            if (!known || !current.known) return unknown();
            var result = unchanged();
            if (Objects.equals(name, current.name)) {
                if (name != null) result.compare(new PropertyPair(name, side, current.side));
            } else {
                // A native case-insensitive put can change the stored spelling.
                var names = new TreeSet<String>();
                if (name != null) names.add(name);
                if (current.name != null) names.add(current.name);
                for (String key : names)
                    result.compare(new PropertyPair(key, key.equals(name) ? side : ABSENT,
                            key.equals(current.name) ? current.side : ABSENT));
            }
            return result;
        }
    }

    private void compare(PropertyPair pair) {
        var name = pair.name;
        var previous = pair.previous;
        var current = pair.current;
        if (previous.present == current.present) {
            if (!previous.present) return;
            if (previous.value == current.value) return;
            if (previous.value instanceof String oldText && current.value instanceof String newText) {
                if (oldText.length() == newText.length()) {
                    int length = oldText.length();
                    if (length > comparisonWork - reservedComparisonWork) {
                        incomplete = true;
                        return;
                    }
                    comparisonWork -= length;
                    if (oldText.equals(newText)) return;
                }
            } else if (previous.value != null && current.value != null) {
                // Native wire values are strings; unknown non-string values are not evaluated.
                incomplete = true;
                return;
            }
        }

        if (changes.size() == MAX_CHANGED || name.length() > remaining) {
            incomplete = true;
            return;
        }
        remaining -= name.length();
        changes.add(pair);
    }

    private Map<String, Object> retain(RawSide side) {
        if (!side.present) return Map.of("state", "absent");
        if (side.value == null) return Map.of("state", "null");
        if (side.value instanceof String text && text.length() <= MAX_VALUE_LENGTH && text.length() <= remaining) {
            remaining -= text.length();
            return Map.of("state", "value", "value", text);
        }
        return Map.of("state", "omitted");
    }

    void addTo(Map<String, Object> fields) {
        fields.put("propertyComparison", incomplete ? "incomplete" : changes.isEmpty() ? "unchanged" : "changed");
        fields.put("changedProperties", changes.stream().map(PropertyPair::name).toList());
        // Internal detail stays in bounded history. NativeActivity projects only requested names.
        // Reserve the budget for names first, then retain bounded value sides.
        // RawSide references are transient and never reach the observation history.
        fields.put("propertyChanges", changes.stream().map(change -> Map.of(
                "name", change.name(), "previous", retain(change.previous()), "current", retain(change.current()))).toList());
    }
}
