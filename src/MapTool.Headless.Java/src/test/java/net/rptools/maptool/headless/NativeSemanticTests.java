// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.Window;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.maptool.client.functions.FindTokenFunctions;
import net.rptools.maptool.client.script.javascript.api.JSAPITokens;
import net.rptools.maptool.model.*;

import static net.rptools.maptool.headless.NativeRegistrationTests.check;

/** Synthetic registration callbacks exercise the real interpreters and native model. */
public final class NativeSemanticTests {
    public static void main(String[] args) {
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(45_000); } catch (InterruptedException ignored) { return; }
            System.err.println("UNCERTAIN semantic fixture exceeded shutdown deadline");
            Runtime.getRuntime().halt(2);
        });
        int exit = 1;
        try {
            run(args[0]);
            exit = 0;
        } catch (Throwable error) {
            error.printStackTrace();
        } finally {
            System.exit(exit);
        }
    }

    private static void run(String scenario) throws Exception {
        var client = NativeRegistrationTests.startFixture("false-flag");
        var first = new Token();
        first.setName("Fixture first");
        first.addOwner(client.getPlayer().getName());
        var second = new Token();
        second.setName("Fixture second");
        second.setOwnedByAll(false);
        var remote = new Token();
        remote.setName("Fixture remote");
        remote.setOwnedByAll(false);
        var ownedButton = new MacroButtonProperties(91);
        ownedButton.setLabel("Owned fixture");
        ownedButton.setCommand("fixture token command");
        ownedButton.setAllowPlayerEdits(false);
        ownedButton.setTokenId(first);
        first.saveMacro(ownedButton);
        var other = new Zone();
        other.setName("Fixture other");
        other.setGrid(new SquareGrid());
        var original = new MacroButtonProperties(17);
        original.setLabel("Existing");
        original.setCommand("[h: macro.return = macro.args]");
        original.setAllowPlayerEdits(false);
        var untrusted = new MacroButtonProperties(23);
        untrusted.setLabel("Untrusted");
        untrusted.setAllowPlayerEdits(true);
        untrusted.setCommand(scenario.equals("untrusted-selection")
                ? "[h:selectTokens('Fixture second')]"
                : "[h:removeMacro(17,'campaign')]");
        EventQueue.invokeAndWait(() -> {
            var current = NativeContext.currentZone();
            current.putToken(first);
            current.putToken(second);
            other.putToken(remote);
            client.getCampaign().putZone(other);
            NativeAdapter.selection.reconcile(client);
            NativeContext.selection(current).replaceSelection(List.of(first.getId()));
            client.getCampaign().setMacroButtonPropertiesArray(new ArrayList<>(List.of(original, untrusted)));
        });

        String js = """
                const tokens = MapTool.tokens;
                if (tokens.getSelected().getId() !== '%s') throw new Error('initial JS selection');
                if (tokens.getMapTokens().length !== 2) throw new Error('JS current map');
                if (tokens.getMapTokens('Fixture other').length !== 1) throw new Error('JS named map');
                if (tokens.getTokenByID('%s').getId() !== '%s') throw new Error('JS all maps');
                if (tokens.getTokenByName('Fixture remote').isOnCurrentMap()) throw new Error('JS remote context');
                if (tokens.getMapTokenByID('%s') !== null) throw new Error('JS map-only lookup');
                if (tokens.getMapTokenByID('%s').getId() !== '%s') throw new Error('JS map lookup');
                if (tokens.getTokenByName('absent') !== null) throw new Error('JS missing token');
                MTScript.registerMacro('fixture.selectioncount', () => tokens.getSelectedTokens().length);
                """.formatted(first.getId(), remote.getId(), remote.getId(), remote.getId(), first.getId(), first.getId());
        String mts = switch (scenario) {
            case "semantic" -> """
                    [h:assert(getCurrentMapName() == 'Fixture map', 'current map', 0)]
                    [h:assert(currentToken() == '', 'empty resolver context', 0)]
                    [h:assert(findToken('Fixture remote') == '', 'current map only', 0)]
                    [h:assert(findToken('Fixture remote', 'Fixture other') == '%s', 'named map', 0)]
                    [h:assert(findToken('Fixture remote', '%s') == '%s', 'map id', 0)]
                    [h:assert(getSelected() == '%s', 'initial selection', 0)]
                    [h:selectTokens('Fixture second', 1)]
                    [h:assert(js.fixture.selectioncount() == 2, 'shared JS selection', 0)]
                    [h:deselectTokens('Fixture first')]
                    [h:assert(getSelected() == '%s', 'shared MTScript selection', 0)]
                    [h:setCurrentMap('Fixture other')]
                    [h:assert(getSelected() == '', 'other map selection', 0)]
                    [h:selectTokens('Fixture remote')]
                    [h:setCurrentMap('Fixture map')]
                    [h:assert(getSelected() == '%s', 'restored selection', 0)]
                    [h,token('Fixture first'): assert(currentToken() == '%s', 'resolver token', 0)]
                    [h:switchToken('Fixture first')]
                    [h:assert(currentToken() == '%s', 'switched resolver token', 0)]
                    [h:assert(getImpersonated() == '', 'no desktop impersonation', 0)]
                    [h:assert(getMacroCommand(91) == 'fixture token command', 'token owner and macro index', 0)]
                    [h:assert(input('') == 1, 'native empty input', 0)]
                    [h,macro('Existing@campaign'): 'fixture argument']
                    [h:assert(macro.return == 'fixture argument', 'native macro argument', 0)]
                    [h:i = createMacro(json.set('{}','label','Created','command','old'), 'campaign')]
                    [h:assert(i > 23, 'native allocated index', 0)]
                    [h:setMacroProps(i, json.set('{}','group','Fixture group'), 'json', 'campaign')]
                    [h:setMacroCommand(i, 'new', 'campaign')]
                    [h:assert(getMacroCommand(i, 'campaign') == 'new', 'native command update', 0)]
                    [h:j = createMacro(json.set('{}','label','GM temporary','command','old'), 'gm')]
                    [h:removeMacro(j, 'gm')]
                    [h:k = createMacro(json.set('{}','label','GM retained','command','new'), 'gm')]
                    [h:assert(k > j, 'native index not reused', 0)]
                    """.formatted(remote.getId(), other.getId(), remote.getId(), first.getId(), second.getId(), second.getId(), first.getId(), first.getId());
            case "untrusted-selection", "untrusted-macro" -> "[h,macro('Untrusted@campaign'): '']";
            case "presentation" -> "[dialog5('Fixture dialog','title=Fixture title'): {<p>dialog</p>}]"
                    + "[overlay('Fixture overlay',''): {<p>overlay</p>}]"
                    + "[h:html.dialog5('Fixture URL','lib://Fixture.Registration/fixture.html')]"
                    + "[h:broadcast('fixture local message','self')]";
            case "external-html" -> "[h:html.dialog5('Fixture URL','lib://unapproved.namespace/fixture.html')]";
            case "outbound-chat" -> "[h:broadcast('fixture rejected message')]";
            case "pending-form" -> "[dialog5('Fixture form','input=1'): {<form action=\"macro://fixture\"><input name=\"value\"></form>}]";
            case "input" -> "[h:input('amount|1|Amount|TEXT')]";
            case "undefined" -> "[h:result = fixtureUndefinedVariable]";
            case "unsupported-ui" -> "[h:runJsFunction('Fixture','dialog','fixture','')]";
            case "parser-error" -> "[h:assert(0, 'fixture parser failure', 0)]";
            default -> throw new IllegalArgumentException(scenario);
        };
        var parameters = NativeRegistrationTests.prepare(NativeRegistrationTests.archive(Map.of(
                "library/public/init.js", js, "library/mtscript/public/init.mts", mts,
                "library/public/fixture.html", "<p>scoped HTML</p>")));
        var initialization = new AtomicReference<NativeExecution.Initialization>();
        EventQueue.invokeAndWait(() -> {
            var identity = NativeAddOns.resolve(NativeRegistrationTests.NAMESPACE, parameters.get("assetKey").getAsString());
            initialization.set(NativeExecution.initialize(NativeExecution.authorize(client, parameters, Set.of(identity))));
        });
        var result = initialization.get();
        boolean success = scenario.equals("semantic") || scenario.equals("presentation");
        Throwable failure = null;
        try { result.completion().get(25, TimeUnit.SECONDS); }
        catch (ExecutionException error) { failure = error.getCause(); }
        if (success && failure != null) throw new AssertionError("Fixture failed in " + result.phase(), failure);
        check(success == (failure == null), "actual interpreter outcome");
        check(result.state() == (success ? NativeExecution.State.READY : NativeExecution.State.FAILED), "execution readiness");
        check(result.nativeFinished(), "native callback settled");
        if (scenario.equals("outbound-chat")) {
            check(client.attempts().size() == 1 && client.attempts().getFirst().operation().equals("message"), "outbound chat rejected before transmission");
        } else check(client.attempts().isEmpty(), "no outbound fixture command");
        EventQueue.invokeAndWait(() -> {
            var campaign = client.getCampaign();
            var list = campaign.getMacroButtonPropertiesArray();
            check(list.stream().anyMatch(m -> m == original && m.getIndex() == 17), "original macro retained");
            check(list.stream().anyMatch(m -> m == untrusted && m.getIndex() == 23), "untrusted macro retained");
            if (scenario.equals("semantic")) {
                var created = list.stream().filter(m -> m.getLabel().equals("Created")).findFirst().orElseThrow();
                check(created.getCommand().equals("new") && created.getGroup().equals("Fixture group"), "local campaign macro changes");
                check(campaign.getGmMacroButtonPropertiesArray().size() == 1, "GM list removal and replacement");
                check(NativeContext.selected(NativeContext.currentZone()).equals(List.of(second)), "local selection retained");
                var current = NativeContext.currentZone();
                check(FindTokenFunctions.findToken(remote.getId().toString()) == remote, "native all-map resolver");
                check(first.getMacro(91, false) == ownedButton && ownedButton.getToken() == first, "native token macro object retained");
                // Outside the trusted add-on JS callback, the same JS accessors enforce token ownership.
                var untrustedTokens = new JSAPITokens();
                check(untrustedTokens.getMapTokens().size() == 1, "untrusted JS map ownership filter");
                check(untrustedTokens.getMapTokenByID(first.getId().toString()).getId().equals(first.getId().toString()), "owned JS token lookup");
                check(untrustedTokens.getMapTokenByID(second.getId().toString()) == null, "unowned JS token inaccessible");
                check(untrustedTokens.getTokenByID(remote.getId().toString()) == null, "unowned JS cross-map token inaccessible");
                var ownership = new MacroButtonProperties(91);
                ownership.setTokenId(remote);
                check(ownership.getToken() == remote, "native macro owner across maps");
                campaign.removeZone(current.getId());
                NativeAdapter.selection.reconcile(client);
                check(NativeContext.currentZone() == null && NativeContext.selected(null).isEmpty(), "missing map selection");
                check(FindTokenFunctions.findToken(first.getId().toString(), null) == null, "missing current map lookup");
                check(untrustedTokens.getMapTokens().isEmpty() && untrustedTokens.getSelected() == null, "missing JS map context");
            } else if (scenario.equals("presentation")) {
                check(result.presentation().size() == 4, "three HTML and one local chat observation");
                check(result.presentation().stream().noneMatch(NativePresentation.Observation::blocksReadiness), "static presentation capture");
                check(result.presentation().getFirst().details().get("title").equals("Fixture title"), "native title");
                check(result.presentation().getFirst().details().get("html").toString().contains("<p>dialog</p>"), "original dialog HTML");
                check(result.presentation().get(1).details().get("kind").equals("OVERLAY"), "overlay capture");
                check(result.presentation().get(2).details().get("html").equals("<p>scoped HTML</p>"), "scoped URL content");
                check(result.presentation().get(2).details().get("baseUri").toString().equalsIgnoreCase("lib://Fixture.Registration/"), "native URL base");
                check(result.presentation().getLast().kind().equals("chat") && result.presentation().getLast().details().get("message").equals("fixture local message"), "local chat capture");
            } else {
                check(list.size() == 2 && NativeContext.selected(NativeContext.currentZone()).equals(List.of(first)), "failed interaction preserves fixture state");
                check(result.presentation().stream().anyMatch(o -> o.kind().equals("failure")), "structured callback failure");
                if (Set.of("input", "undefined", "unsupported-ui", "external-html").contains(scenario))
                    check(result.presentation().stream().anyMatch(o -> o.kind().equals("unsupported")), "explicit unsupported interaction");
                if (scenario.equals("pending-form"))
                    check(result.presentation().stream().anyMatch(o -> o.kind().equals("html") && o.blocksReadiness()), "pending form captured");
            }
            check(Window.getWindows().length == 0, "no windows");
            NativeLibraryAssets.close();
        });
        client.close();
        System.out.println("PASS headless semantic adapter " + scenario);
    }
}
