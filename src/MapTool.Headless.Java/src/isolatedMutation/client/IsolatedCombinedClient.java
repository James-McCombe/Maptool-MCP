// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

/** Combined ordinary initialization and persistent pursuit, or a fresh passive observer. */
public final class IsolatedCombinedClient {
    private IsolatedCombinedClient() {}

    public static void main(String[] args) {
        IsolatedEncounterClient.runCombined(args);
    }
}
