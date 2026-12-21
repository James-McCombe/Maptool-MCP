// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.*;
import net.rptools.maptool.client.ui.htmlframe.HTMLContent;
import net.rptools.maptool.model.library.LibraryManager;
import net.rptools.maptool.model.library.addon.AddOnLibrary;
import net.rptools.parser.ParserException;

/** Observations of native presentation requests within an authorized callback. */
public final class NativePresentation {
    private NativePresentation() {}

    record Observation(String kind, Map<String, Object> details, boolean blocksReadiness) {}

    private static final ThreadLocal<Scope> active = new ThreadLocal<>();

    public static final class Scope implements AutoCloseable {
        private final AddOnLibrary library;
        private final List<Observation> observations;
        private final String phase;

        Scope(AddOnLibrary library, List<Observation> observations, String phase) {
            if (active.get() != null) throw new IllegalStateException("Nested presentation scope");
            this.library = library;
            this.observations = observations;
            this.phase = phase;
            active.set(this);
        }

        @Override public void close() { active.remove(); }
    }

    private static void record(String kind, Map<String, Object> details, boolean blocksReadiness) {
        var scope = active.get();
        if (scope != null) {
            var context = new LinkedHashMap<>(details);
            context.put("phase", scope.phase);
            context.put("sequence", scope.observations.size() + 1);
            context.put("generation", StageOne.campaignGeneration());
            context.put("selection", NativeAdapter.selection.state());
            scope.observations.add(new Observation(kind, Map.copyOf(context), blocksReadiness));
        } else NativeAdapter.event("presentation", new Observation(kind, Map.copyOf(details), blocksReadiness));
    }

    public static void message(String title, int type, List<String> messages) {
        record("message", Map.of("title", title, "type", type, "messages", messages),
                type == javax.swing.JOptionPane.ERROR_MESSAGE);
    }

    public static ParserException unsupported(String operation, List<?> arguments) {
        record("unsupported", Map.of("operation", operation, "arguments", List.copyOf(arguments)), true);
        return new ParserException("Unsupported headless interaction: " + operation);
    }

    public static void html(String name, String kind, boolean html5, String properties,
                            String title, HTMLContent content) throws ParserException {
        var scope = active.get();
        if (scope == null) throw unsupported("HTML presentation outside controlled callback", List.of(name));
        var details = new LinkedHashMap<String, Object>();
        details.put("name", name);
        details.put("kind", kind);
        details.put("html5", html5);
        details.put("properties", properties == null ? "" : properties);
        details.put("title", title);
        String html = content.getHtmlString();
        if (content.isUrl()) {
            var url = content.getUrl();
            details.put("url", url.toExternalForm());
            try {
                // Resolve only the authorized, prepared add-on's own resources.
                if (new LibraryManager().getLibrary(url).join().orElse(null) != scope.library)
                    throw unsupported("HTML resource outside authorized library", List.of(url.toExternalForm()));
                html = scope.library.readAsString(url).join();
            } catch (java.io.IOException | java.util.concurrent.CompletionException error) {
                throw new ParserException(error);
            }
        }
        if (html == null) throw unsupported("Non-text HTML content", List.of(name));
        details.put("html", html);
        var document = org.jsoup.Jsoup.parse(html);
        // A captured static request is complete as presentation evidence only.
        // Forms, links and scripts can require later native callbacks or a browser.
        boolean pending = !document.select("form, script, [onclick], [onchange], [onload], a[href], meta[http-equiv]").isEmpty();
        details.put("pendingInteraction", pending);
        record("html", details, pending);
    }
}
