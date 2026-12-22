// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.prefs.Preferences;

/** Exercise startup policy without opening a listener, dialing or loading MapTool. */
@SuppressWarnings("removal")
public final class IsolationTests {
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        IsolatedNetworkGuard.requireMode(mode);
        var guard = System.getSecurityManager();
        deny(() -> IsolatedNetworkGuard.requireMode("unrecognized"));
        deny(() -> guard.checkConnect("127.0.0.1", 51234));
        deny(() -> guard.checkConnect("example.invalid", -1));
        deny(() -> guard.checkAccept("192.0.2.1", 12345));
        deny(() -> guard.checkListen(51234));
        deny(() -> guard.checkExec("cmd.exe"));
        deny(() -> guard.checkPermission(new RuntimePermission("setSecurityManager")));
        deny(() -> guard.checkWrite("../outside"));
        deny(() -> guard.checkWrite("test.CMPGN"));
        deny(() -> guard.checkWrite("<<ALL FILES>>"));
        deny(() -> guard.checkDelete("../outside"));
        deny(() -> guard.checkListen(0));
        if ("host".equals(mode)) {
            guard.checkAccept("127.0.0.1", 12345);
        } else {
            deny(() -> guard.checkAccept("127.0.0.1", 12345));
        }
        Path file = Files.createTempFile(Path.of("."), "guard", ".tmp");
        Files.delete(file);
        if (!IsolatedPreferencesFactory.isActive()) throw new AssertionError("Preferences not isolated");
        var user = Preferences.userRoot().node("fixture");
        if (user.get("key", null) != null) throw new AssertionError("Persisted user preference");
        user.put("key", "value");
        user.flush();
        if (Preferences.systemRoot().nodeExists("fixture") || !"value".equals(user.get("key", null))) {
            throw new AssertionError("Incorrect preference isolation");
        }
        user.removeNode();
        if (Preferences.userRoot().nodeExists("fixture")) throw new AssertionError("Removed node retained");
        System.out.println("PASS isolation " + mode);
    }

    private static void deny(Runnable operation) {
        try {
            operation.run();
        } catch (SecurityException expected) {
            return;
        }
        throw new AssertionError("Unexpected access");
    }
}
