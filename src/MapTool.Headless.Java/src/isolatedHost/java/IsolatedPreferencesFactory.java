package net.rptools.maptool.headless;

import java.util.HashMap;
import java.util.Map;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.Preferences;
import java.util.prefs.PreferencesFactory;

/** In-memory Java Preferences roots for one disposable integration-test JVM. */
public final class IsolatedPreferencesFactory implements PreferencesFactory {
    private final Preferences userRoot = new Node(null, "");
    private final Preferences systemRoot = new Node(null, "");

    public static boolean isActive() {
        return IsolatedPreferencesFactory.class.getName().equals(
                System.getProperty("java.util.prefs.PreferencesFactory"))
                && Preferences.userRoot() instanceof Node
                && Preferences.systemRoot() instanceof Node
                && Preferences.userRoot() != Preferences.systemRoot();
    }

    @Override
    public Preferences userRoot() {
        return userRoot;
    }

    @Override
    public Preferences systemRoot() {
        return systemRoot;
    }

    private static final class Node extends AbstractPreferences {
        private final Map<String, String> values = new HashMap<>();
        private final Map<String, Node> children = new HashMap<>();

        Node(Node parent, String name) {
            super(parent, name);
        }

        @Override
        protected void putSpi(String key, String value) {
            values.put(key, value);
        }

        @Override
        protected String getSpi(String key) {
            return values.get(key);
        }

        @Override
        protected void removeSpi(String key) {
            values.remove(key);
        }

        @Override
        protected void removeNodeSpi() {
            Node parent = (Node) parent();
            synchronized (parent.lock) {
                parent.children.remove(name());
            }
        }

        @Override
        protected String[] keysSpi() {
            return values.keySet().toArray(String[]::new);
        }

        @Override
        protected String[] childrenNamesSpi() {
            return children.keySet().toArray(String[]::new);
        }

        @Override
        protected AbstractPreferences childSpi(String name) {
            Node child = children.get(name);
            if (child == null) {
                child = new Node(this, name);
                child.newNode = true;
                children.put(name, child);
            }
            return child;
        }

        @Override
        protected void syncSpi() {
            // No persistent backing store.
        }

        @Override
        protected void flushSpi() {
            // No persistent backing store.
        }
    }
}
