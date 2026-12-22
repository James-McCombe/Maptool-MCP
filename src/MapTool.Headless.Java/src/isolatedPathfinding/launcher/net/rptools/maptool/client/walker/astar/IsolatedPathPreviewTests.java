// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.client.walker.astar;

import net.rptools.maptool.headless.IsolatedNetworkGuard;
import net.rptools.maptool.headless.IsolatedPreferencesFactory;

/** Enforces the standalone synthetic fixture JVM's isolation before running the shared cases. */
public final class IsolatedPathPreviewTests {
    private IsolatedPathPreviewTests() {}

    public static void main(String[] args) throws Exception {
        IsolatedNetworkGuard.requireMode("offline");
        if (!IsolatedPreferencesFactory.isActive()) {
            throw new IllegalStateException("Preferences are not isolated");
        }
        PathPreviewTests.main(args);
    }
}
