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
    private static final int MAX_COMPARISON_LENGTH = 4096;
    private static final int MAX_RETAINED_LENGTH = 4096;

    private final List<Change> changes = new ArrayList<>();
    private boolean incomplete;
    private int remaining = MAX_RETAINED_LENGTH;

    static NativePropertyChanges unchanged() {
        return new NativePropertyChanges();
    }

    private static NativePropertyChanges unknown() {
        var result = new NativePropertyChanges();
        result.incomplete = true;
        return result;
    }

    private record RawSide(boolean present, Object value) {}
    private record Change(String name, RawSide previous, RawSide current) {}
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
            for (String name : names) {
                var previous = oldNames.contains(name) ? new RawSide(true, before.getProperty(name)) : ABSENT;
                var current = newNames.contains(name) ? new RawSide(true, after.getProperty(name)) : ABSENT;
                result.compare(name, previous, current);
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
                if (name != null) result.compare(name, side, current.side);
            } else {
                // A native case-insensitive put can change the stored spelling.
                var names = new TreeSet<String>();
                if (name != null) names.add(name);
                if (current.name != null) names.add(current.name);
                for (String key : names)
                    result.compare(key, key.equals(name) ? side : ABSENT,
                            key.equals(current.name) ? current.side : ABSENT);
            }
            return result;
        }
    }

    private void compare(String name, RawSide previous, RawSide current) {
        if (previous.present == current.present) {
            if (!previous.present) return;
            if (previous.value == current.value) return;
            if (previous.value instanceof String oldText && current.value instanceof String newText) {
                if (oldText.length() == newText.length()) {
                    if (oldText.length() > MAX_COMPARISON_LENGTH) {
                        incomplete = true;
                        return;
                    }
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
        changes.add(new Change(name, previous, current));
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
        fields.put("changedProperties", changes.stream().map(Change::name).toList());
        // Internal detail stays in bounded history. NativeActivity projects only requested names.
        // Reserve the budget for names first, then retain bounded value sides.
        // RawSide references are transient and never reach the observation history.
        fields.put("propertyChanges", changes.stream().map(change -> Map.of(
                "name", change.name(), "previous", retain(change.previous()), "current", retain(change.current()))).toList());
    }
}
