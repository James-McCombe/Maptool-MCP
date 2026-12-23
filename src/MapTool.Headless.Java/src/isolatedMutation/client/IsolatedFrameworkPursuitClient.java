// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

/** Supervised synthetic framework pursuit writer or separately launched passive observer. */
public final class IsolatedFrameworkPursuitClient {
    private IsolatedFrameworkPursuitClient() {}

    public static void main(String[] args) {
        IsolatedEncounterClient.runFrameworkPursuit(args);
    }
}
