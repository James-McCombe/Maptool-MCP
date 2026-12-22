// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Bounded sequence history with independent, scope-specific cursors. Owned by the native EDT. */
final class NativeHistory {
    private static final Pattern CURSOR = Pattern.compile(
            "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}):(0|[1-9][0-9]*)");

    private final UUID scope = UUID.randomUUID();
    private final int capacity;
    private final Deque<Map<String, Object>> events = new ArrayDeque<>();
    private long sequence;

    NativeHistory(int capacity) {
        this.capacity = capacity;
    }

    private String cursor(long sequence) {
        return scope + ":" + sequence;
    }

    String tip() {
        return cursor(sequence);
    }

    void append(Map<String, Object> fields) {
        fields.put("sequence", ++sequence);
        fields.put("observedAt", Instant.now().toString());
        if (events.size() == capacity) events.removeFirst();
        events.addLast(Map.copyOf(fields));
    }

    record Page(String nextCursor, boolean hasMore, String gapReason, List<Map<String, Object>> events) {}

    Page read(String after, int limit, Predicate<Map<String, Object>> filter) {
        long oldest = sequence - events.size() + 1;
        long first = oldest;
        String gapReason = "none";
        if (after != null) {
            if (after.length() > 200) throw new IllegalArgumentException("Invalid activity cursor");
            var matcher = CURSOR.matcher(after);
            if (!matcher.matches()) throw new IllegalArgumentException("Invalid activity cursor");
            long previous = Long.parseLong(matcher.group(2));
            if (!scope.equals(UUID.fromString(matcher.group(1))))
                return new Page(tip(), false, "cursor_reset", List.of());
            if (previous > sequence) throw new IllegalArgumentException("Future activity cursor");
            if (previous < oldest - 1) gapReason = "history_expired";
            first = Math.max(oldest, previous + 1);
        }

        var relevant = events.stream().skip(first - oldest).filter(filter).toList();
        if (after == null) {
            int start = Math.max(0, relevant.size() - limit);
            if (oldest > 1 || start > 0) gapReason = "initial_truncated";
            return new Page(tip(), false, gapReason, relevant.subList(start, relevant.size()));
        }
        var page = relevant.subList(0, Math.min(limit, relevant.size()));
        boolean hasMore = relevant.size() > page.size();
        long last = hasMore ? (Long) page.getLast().get("sequence") : sequence;
        return new Page(cursor(last), hasMore, gapReason, page);
    }
}
