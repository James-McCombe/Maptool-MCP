// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

/** Supervised callback fixture writer or separately launched read-only observer. */
public final class IsolatedGameplayClient {
    private IsolatedGameplayClient() {}

    public static void main(String[] args) {
        IsolatedEncounterClient.run(args, true);
    }
}
