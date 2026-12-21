// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.*;
import net.rptools.maptool.client.ui.htmlframe.HTMLContent;
import net.rptools.maptool.model.TextMessage;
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

    public static void chat(TextMessage message) {
        record("chat", Map.of("channel", message.getChannel(),
                "source", Objects.toString(message.getSource(), ""),
                "target", Objects.toString(message.getTarget(), ""),
                "message", Objects.toString(message.getMessage(), "")), false);
    }

    public static ParserException unsupported(String operation, List<?> arguments) {
        record("unsupported", Map.of("operation", operation, "arguments", List.copyOf(arguments)), true);
        return new ParserException("Unsupported headless interaction: " + operation);
    }

    public static void html(String name, String kind, boolean html5, String properties,
                            String title, boolean input, HTMLContent content) throws ParserException {
        var scope = active.get();
        if (scope == null) throw unsupported("HTML presentation outside controlled callback", List.of(name));
        var details = new LinkedHashMap<String, Object>();
        details.put("name", name);
        details.put("kind", kind);
        details.put("html5", html5);
        details.put("properties", properties == null ? "" : properties);
        details.put("title", title);
        details.put("input", input);
        String html = content.getHtmlString();
        if (content.isUrl()) {
            var url = content.getUrl();
            details.put("url", url.toExternalForm());
            String baseUri = url.toExternalForm().replaceFirst("\\?.*", "");
            details.put("baseUri", baseUri.substring(0, baseUri.lastIndexOf('/') + 1));
            try {
                // Resolve only the authorized, prepared add-on's own resources.
                if (!"lib".equalsIgnoreCase(url.getProtocol())
                        || !scope.library.getNamespace().join().equalsIgnoreCase(url.getHost()))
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
        boolean pending = input || !document.select("form, script, a[href], meta[http-equiv]").isEmpty()
                || document.getAllElements().stream().anyMatch(element -> element.attributes().asList().stream()
                        .anyMatch(attribute -> attribute.getKey().toLowerCase(Locale.ROOT).startsWith("on")));
        details.put("pendingInteraction", pending);
        record("html", details, pending);
    }
}
