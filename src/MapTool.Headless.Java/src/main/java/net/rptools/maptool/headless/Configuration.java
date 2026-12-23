// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.Map;

record Configuration(String host, int port, String username, int timeoutSeconds,
                     int observationSeconds, String mutationScope) {
    Configuration(String host, int port, String username, int timeoutSeconds, int observationSeconds) {
        this(host, port, username, timeoutSeconds, observationSeconds, null);
    }

    static Configuration load(String[] args, Map<String, String> env) {
        String host = env.get("MAPTOOL_HOST");
        String port = env.get("MAPTOOL_PORT");
        String username = env.get("MAPTOOL_USERNAME");
        int timeout = 60;
        int observation = 30;
        String mutationScope = null;
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 == args.length) {
                throw new IllegalArgumentException("Missing option value");
            }
            String value = args[i + 1];
            switch (args[i]) {
                case "--host" -> host = value;
                case "--port" -> port = value;
                case "--username" -> username = value;
                case "--timeout" -> timeout = positive(value, 600);
                case "--observe" -> observation = positive(value, 600);
                case "--mutation-control" -> {
                    if (mutationScope != null) throw new IllegalArgumentException("Duplicate mutation scope");
                    mutationScope = value;
                }
                default -> throw new IllegalArgumentException("Unknown option");
            }
        }
        if (host == null || host.isBlank() || username == null || username.isBlank()
                || port == null) {
            throw new IllegalArgumentException("Host, port and distinct username are required");
        }
        if (env.getOrDefault("MAPTOOL_GM_PASSWORD", "").isEmpty()) {
            throw new IllegalArgumentException("MAPTOOL_GM_PASSWORD is required");
        }
        return new Configuration(host, positive(port, 65535), username, timeout, observation, mutationScope);
    }

    void requireMutationMode() {
        if (mutationScope != null && (!"127.0.0.1".equals(host)
                || !Boolean.getBoolean("maptool.mcpObserver")
                || !mutationScope.matches("[0-9A-F]{32}:[0-9A-F]{32}")))
            throw new IllegalArgumentException("Invalid mutation control scope");
    }

    private static int positive(String value, int maximum) {
        try {
            int result = Integer.parseInt(value);
            if (result > 0 && result <= maximum) {
                return result;
            }
        } catch (NumberFormatException ignored) {
            // Do not echo configuration values.
        }
        throw new IllegalArgumentException("Invalid numeric option");
    }
}
