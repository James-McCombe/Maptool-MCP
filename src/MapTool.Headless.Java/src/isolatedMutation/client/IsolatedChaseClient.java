// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

/** Supervised pursuit fixture writer or separately launched read-only observer. */
public final class IsolatedChaseClient {
    private IsolatedChaseClient() {}

    public static void main(String[] args) {
        IsolatedEncounterClient.runChase(args);
    }
}
