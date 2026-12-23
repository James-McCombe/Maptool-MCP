# Milestone 7.2b — Headless execution runtime and native interactions

This document preserves the original source and application-bytecode investigation
and its subsequent implementation checkpoints.
This extends [Phase A and the native context investigation](PROTOCOL.md#native-headless-execution-context-investigation)
and applies the [approved architecture](ARCHITECTURE.md#native-client-functionality-preservation).

## Current disposition

The original [6C.3D](#connected-pf2e-ordinary-initialization-6c3d) outcome
remains uncertain. The [Drann Quays work](#drann-quays-pursuit-readiness)
used separate authorization, fixture checks and instrumentation. A single
isolated ordinary initialization passed through fresh passive verification.
The stock host still cannot qualify for a framework pursuit.
The [2H.8 synthetic trials](NATIVE-MUTATION-ASSESSMENT.md#synthetic-framework-compatibility-mvp-2h8)
exercise a generated initializer and a separate local gameplay library.
The [2H.9 combined trial](NATIVE-MUTATION-ASSESSMENT.md#combined-synthetic-initialization-and-pursuit-mvp-2h9)
uses the registered function from one generated initializer for movement
and initiative callbacks on the same writer. This evidence is confined to
the synthetic fixture. The earlier PF2E outcome remains unresolved.
The ordinary adapter remains passive and has no general initialization
or macro execution IPC. The [accepted read-only MCP checkpoint](../BACKLOG.md#current-checkpoint)
uses the persistent C#/Java architecture independently of this investigation.

| Scope | Disposition |
| --- | --- |
| Display-free startup, single connection and lifecycle | [Stage 1](#stage-1-native-gm-runtime), [7.2d](#milestone-72d--persistent-native-adapter) |
| Ordered native event processing and reconciliation | [7.2e](#milestone-72e--native-campaign-event-synchronization) |
| Local native per-map selection | [7.2f](#milestone-72f---native-map-and-selection-context) |
| Macro inventory, definitions, add-on discovery and script inspection | [Protocol reference](PROTOCOL.md#native-macro-enumeration-ipc-72g1) |
| Passive native services and game data | [Increment 1](#implemented-passive-services-increment-1), [Increment 2](#implemented-passive-game-data-increment-2) |
| Verified preparation and scoped resources | [Increment 3](#implemented-preparation-boundary-increment-3) |
| Trusted synthetic registration and actual completion | [Increment 4](#implemented-controlled-registration-boundary-increment-4) |
| Semantic context and presentation capture | [Increment 5](#implemented-semantic-and-presentation-adapters-increment-5) |
| Controlled synthetic datastore write completion | [H1](#implemented-synthetic-datastore-completion-h1) |
| Controlled ordinary-init preflight, peer dispatch evidence and external supervision | [Increment 6A](#implemented-controlled-scenarios-increment-6a) |
| Offline connected-client startup, fixed ordinary probe and model comparison | [Increment 6B.1](#offline-connected-client-harness-increment-6b1) |
| Restricted live probe entry points and fixed archive export, offline validation only | [Increment 6B.2A](#restricted-live-probe-launcher-increment-6b2a) |
| Isolated hosting and socket-free PF2E rehearsal | [Increment 6C.2](#isolated-native-host-and-rehearsal-boundary-6c2) |
| Isolated PF2E host admission and guarded passive observer | [Increment 6C.3A–B](#isolated-pf2e-passive-observer-6c3ab) |
| Offline ordinary initialization and effect checks | [Increment 6C.3C](#offline-pf2e-ordinary-initialization-6c3c) |
| Historical isolated connected ordinary initialization, uncertain outcome | [Increment 6C.3D](#connected-pf2e-ordinary-initialization-6c3d) |
| Instrumented ordinary initialization, offline callbacks and remaining stock-host limits | [Drann Quays](#drann-quays-pursuit-readiness) |

The owner accepted 6B.2B–C and the read-only 6C.1 PF2E inspection.
The [6C.2 assignment](#isolated-native-host-and-rehearsal-boundary-6c2)
limited ordinary initialization to isolated fixtures. The single approved
6C.3D attempt ended with an uncertain outcome before fresh passive verification.
That authorization is spent. Connected PF2E gameplay and peer execution
remain outside the isolated ordinary initialization test.
The earlier R1-R5 review requirements concern the synthetic registration
implementation and are distinct from the legacy C# Milestone 6.4 F1-F9
reliability audit. See the [validation history](../CHANGELOG.md).

## Recommendation

Historical recommendation from the original 7.2b investigation, superseded
as a mode description by the accepted persistent native adapter.

Start with a separate, adapted native Java client process with its own GM
connection, isolated application preferences and native campaign state.
Keep the existing C# client for discovery, observation and established
operations. The native executor must resolve its own authoritative native
objects, establish selection and invoke its own interpreter. Its existing
server-command machinery should transmit resulting operations to the unmodified
server. The precise eventual C#/Java service contract remains an owner
decision.

Source inspection identifies a plausible boundary for static HTML interaction:
the parser already produces HTML before any renderer consumes it, and the
existing form handlers eventually call the native macro-link dispatcher.
An adapter can extract the native presentation and submission processing from
the Swing/JavaFX containers. The stock startup and executor are substantially
coupled to those containers. At this point display-free startup was unproven.
[Stage 1](#stage-1-native-gm-runtime) subsequently demonstrated it. Complete
framework initialization and dynamic HTML interactions remain unproven.

## A. Native runtime lifecycle

The pinned 1.18.9 implementation has these initialization stages.

| Stage | Native implementation and required adaptation |
| --- | --- |
| Process initialization | Loading MapTool initializes static parser, client ID, and a personal server/client via DirectConnection; main starts JavaFX, splash, preferences and Swing event queue. MapTool.initialize calls AppSetup.install, LibraryManager.init, asset transfer setup, creates MapToolFrame, installs an initial campaign, registers PlayerZoneListener and ZoneLoadedListener and replaces the pre-init personal server. A dedicated startup path must account for these side effects. |
| Remote connection | MapTool.connect creates MapToolClient with LocalPlayer and Connection. ClientHandshake negotiates version, identity and password/public-key challenge; ConnectionSuccessfulMsg assigns server policy and role. The normal success path updates toolbar/asset widgets and imports remote game data. Remove presentation coupling from those transitions while retaining authenticated identity and policy. Public-key enrollment has its own dialog path. |
| Campaign | MapToolServer sends SetCampaignMsg after connection; ClientMessageHandler schedules Campaign.fromDto and MapTool.setCampaign on the event queue. Campaign installation sets the client campaign, builds renderers, chooses a map and posts zone/token events. Authentication alone is insufficient readiness. |
| Framework | LibraryManager initializes library-token tracking and add-on slash commands. ClientHandshake requests assets by advertised hash, then AddOnLibraryImporter imports and LibraryManager.reregisterAddOnLibrary registers each. AddOnLibrary.initialize registers stat sheets, initializes library data, recreates its named JSScriptEngine context, invokes first-init when needed and onInit. The MTScript event path schedules work onto the EDT when called off it and returns an already-completed future in that branch, so registration completion alone cannot establish that onInit finished. Library-token callbacks and add-on event subscriptions must be preserved. |
| Interpreter | MapTool owns a static MapToolLineParser; MapToolExpressionParser provides the standard function registry and caching parser; MacroManager provides slash-command dispatch. MapToolVariableResolver supplies token, variables and prompts. JavaScript UDFs use JSScriptEngine (Graal JS), JSAPIMTScript and JSMacro; they need the native context and API bindings, library data and trust policy. |
| Ongoing operation | ClientMessageHandler applies incoming events through the EDT; native events drive map and token callbacks, initiative, library changes and chat. On disconnect the native client performs campaign/connection cleanup and UI transitions. Adapt cleanup and lifecycle notifications for the standalone process. |

The smallest plausible runtime includes native connection/handshake, client and
server commands, campaign/zone/token models, event bus and serialized dispatch,
map context and SelectionModel, interpreter and macro context, trust/ownership
checks, preferences and localization, library/asset/data services, native
JavaScript contexts, chat and interaction services. Dependencies vary by
macro. A small initial supported macro subset can bound the adaptation.

Reusable model and service code includes protobuf conversion, password
challenge, campaign data, GUIDs, parser/argument processing, event bus,
selection model and much of library loading. Their existing call sites may
still depend on MapTool's static facade. Swing's event queue and some
lightweight components can exist without top-level windows, but the stock
MapToolFrame derives from JFrame, ZoneRenderer initializes drag/drop, input
uses Toolkit.getScreenSize and JDialog, and HTML5 uses JFXPanel/WebView.
Suppressing setVisible does not establish strict Java headless operation.
The application JAR contains Java 21 class files (major 65). The shell
originally selected Java 11. The [native launcher](../src/MapTool.Headless.Java/README.md#windows-prerequisites)
uses an explicit Java 21 JDK.

Preserve native EDT ordering initially, or demonstrate equivalent serialized
dispatch before replacing it. JavaFX has a separate application thread.
Preferences, caches, client ID, local macros, add-on data, application home
and keystore need instance isolation. Framework initialization itself can
execute arbitrary campaign scripts and cause effects; treat live connection
to an existing framework campaign as potentially active.

### Integration alternatives

| Approach | Complexity, compatibility and maintenance |
| --- | --- |
| A. Embed JVM in C# application | Same Java context/UI extraction work plus JVM hosting, lifetime, native libraries, threading and managed/native interop. MapTool's singleton facade constrains independent contexts. One process failure could take out existing state observation. No established embedding facility in this project. |
| B. Adapted separate Java client | Reuses native protocol, events, model and interpreter within their intended JVM. Process-level isolation fits static singleton state and separates credentials/preferences/lifecycle from the human GM. Requires targeted upstream adaptation at frame, renderer, interaction and error boundaries, plus a small coordinated request/result interface. C# and Java connections must use distinct identities while both exist; each maintains its own synchronized state. |
| C. Dedicated stock cooperating GUI client | Can prove interpreter, selection and framework behavior quickly with an independent desktop session. Retains most native compatibility, but still needs graphics, a cooperating entry point and local observation of completion; remote links have label/context/acknowledgement limitations. Useful as an experimental control where explicitly authorized. |
| D. Headless parser-only or server extension | Parser-only omits required client state and framework services. Server extension moves execution into a runtime that currently routes messages and owns shared campaign state, and would require server modification. Both entail substantial compatibility work. |

B is the recommended deployment candidate because the stock client is already
the execution participant and relies heavily on process-global native state.
C can help isolate an interpreter problem from a display-removal problem during
development. The cross-process contract should expose authorized operations and
interaction results, with version compatibility and bounded lifecycle, rather
than unrestricted evaluation. No production transport selection is made.

## B. Native selection and execution context

SelectionModel belongs to a ZoneRenderer per zone. A HashSet of GUIDs holds
unique selections; replacement/add/removal validate token existence and
visibility/ownership; GM ownership follows AppUtil.playerOwns. A local event
updates subscribers, including HTML callbacks. No generic selection protocol
message exists. Native map change publishes player map readiness, independently
of another client's selection. Native selection functions route through the
current renderer; getSelected and JSAPITokens.getSelectedTokens read the same
set. The resolver's token and the command panel's impersonation are separate
state. A bare model can be created without a GUI, but the stock functions
require that same model through their renderer context.

For each invocation, serialize preparation and dispatch on the executor,
verify authenticated GM and ready campaign, resolve map by GUID, switch through
native lifecycle, replace selection with requested token GUIDs, verify exact
membership, resolve the scoped macro object, set native context/impersonation
under normal policy, and invoke. Preserve applyToTokens and common-button
multi-selection semantics, including multiple calls if native button requires
them. Hash-set iteration order is unspecified. Selection events can trigger
callbacks, and state may change after verification. No server-side atomic
precondition exists. Apply the same context checks to submitted interactions
while preserving the original link's explicit or late-bound target semantics.

## C. Local macro execution

The GUI path is MacroButton.mouseReleased -> MacroButtonProperties.executeMacro
-> executeCommand -> CommandPanel.commitCommand -> MacroManager.executeMacro.
The Java button methods accept a token GUID or a collection of native tokens;
they handle autoExecute, label output, slash command splitting, temporary
impersonation, context trust and native index. Direct invocation of the actual
button object removes the need to resolve its label, but requires replacing
command-panel/renderer dependencies. A non-auto-execute button populates
command input and requires a distinct explicit commit. A native token macro
can be resolved from its owning token's macro map and scoped index/UUID and
verified against its current definition; campaign/GM macros resolve in their
respective collections. The DTO does not supply an owning-token field.
Discovery identity must include source, map/token as applicable, index and
definition verification. Preserve native trust distinctions for editable
buttons and libraries and the authenticated player's ownership.

MapToolLineParser.runMacro directly accepts a resolver, native token,
qualified macro name and argument string. That path resolves token,
campaign, GM, global and library labels and creates a native macro context.
runMacroBlock evaluates the selected native body, with lower-level context
requirements. These calls differ in semantics from button dispatch. Prefer
native button dispatch for discovered buttons and native qualified dispatch
for callback/library macros. The existing peer ExecLinkMsg and ExecFunctionMsg
remain client-executed, server-forwarded operations without acknowledgements,
atomic context preparation or exact button identity.

## D. Native form interaction

### D1–D2. Capture and discovery

MapToolLineParser evaluates dialog/frame/dialog5/frame5 roll branches into an
expressionBuilder, passes the resulting string to HTMLContent.htmlFromString
and calls HTMLFrameFactory.show(name, kind, isHTML5, properties, content).
MacroDialogFunctions also supports html.dialog5/html.frame5 with external
content/URL. HTMLContent supports HTML strings, URL, asset and document
representations, fetchString and native URL/base/bridge processing. Capture
the original evaluated HTML before normalization or injection, plus the
resolved content and base URI when applicable. Native HTML parsing already
uses jsoup in HTMLContent. A document inspection adapter can reuse that
parser for static metadata.

HTMLFrameFactory parses native options (name, title, input, temporary, width,
height, value, tab title and others) and hands off to HTMLDialog or HTMLFrame.
Legacy panels use HTMLPane and Swing HTMLDocument; HTML5 uses HTMLJFXPanel and
HTMLWebViewManager/WebEngine. Containers have local named registries and
callback maps, and update/close operations affect them. The raw HTML is
available at the handoff; the live form values and dynamically modified DOM
are held in the renderer, not in a universal campaign or protocol object.
Use the native name/kind and an adapter-generated instance/revision ID to
distinguish forms, replacement and stale responses.

| Requested metadata | Source and limits |
| --- | --- |
| Identifier, title | Native container name/kind, title option or HTML title; individual HTML form id/name may be absent or duplicated. |
| Fields and defaults | Static input/select/textarea/button attributes, hidden values, checked/selected state, option values and text. Preserve field order, submit controls and duplicate names; runtime values may differ. |
| Required/validation | Expose only explicit attributes and visible constraints, e.g. required/min/max/pattern; legacy Swing and HTML5 enforce different behavior. Script and macro validation may be opaque. |
| Action and callbacks | Form action, method, per-button formaction, macro links, link/meta callbacks (onChangeSelection, onChangeImpersonated, onChangeToken) and original scripts. Preserve native frame value, base URI and raw original content. |

Rendered HTML outside these containers (for example chat) may also contain
macro links/forms and uses other views. Capturing the parser's final text
alone would miss dialog branches and URL content. Static discovery establishes
no guarantee that a script will leave the declared controls unchanged.

### D3. Submission

Legacy HTMLPaneFormView inherits SubmitFormView from the Swing path.
SubmitFormView.submitData receives native encoded name/value data, finds
the enclosing form, reads action/method (default get), separates existing
link data using MacroLinkFunction.LINK_DATA_PATTERN, and combines the data.
Method json converts form data to JSON; otherwise the legacy encoded
name/value string is retained. Existing object link arguments can receive
a form member (JSON or decoded string by method). Existing nonobject data
or an existing form member suppresses new form data. The handler sends
HTMLActionEvent.FormActionEvent via HTMLPane.doSubmit, or directly calls
MacroLinkFunction.runMacroLink(action + data) when no HTMLPane is present.

HTMLWebViewManager.getDataAndSubmit uses the live WebEngine DOM, recognizes
the form or clicked submit control and its formaction, skips unchecked
radio/checkbox and other unclicked submit controls, includes named controls
and the clicked submitter, supports multiple select as JSON array, converts
numbers and JSON-valued strings using native methods. Its private
getEncodedCombinedData combines JSON link arguments with the form object
under the same existing-form rule, then URL-encodes UTF-8. A duplicate name
can replace a prior JSON member; do not assume generic browser serialization.
It calls JSObject.checkValidity unless validation is bypassed, returns on
failure, and ignores javascript: actions in this native submission branch.
It schedules doSubmit on the Swing EDT.

Both renderers eventually produce FormActionEvent. HTMLDialog closes on
submission when input=true, then dispatches action + data;
HTMLFrame and HTMLOverlayManager dispatch the same link. The dialog is
nonmodal (constructor super(parent,name,false)); input=1 means close on
submit. It does not suspend the original interpreter stack. The callback is
a new macro call with its own resolver. Native macroLinkText generates the
action with macro destination, audience, target and optional encoded
arguments; runMacroLink parses and resolves targets against the current
zone (explicit GUID/name, selected or impersonated). A link using selected
or impersonated is late-bound at click time. Hidden fields may carry
additional explicit token IDs. Capture and retain the original link and
approved context, detect stale/deleted targets or changed definition before
submitting, and preserve the original dispatch semantics.

The native processing boundary is therefore feasible for a restricted static
form: extract/reuse the existing encoding/combination and container callback
logic, then use native runMacroLink. Both combination helpers are private
and renderer-bound today. An adaptation is necessary to share those helpers
without constructing the renderer. Do not simply concatenate arbitrary AI
strings or invent a new argument schema. HTML5 checkValidity, event handlers,
dynamic DOM and JavaScript callbacks would still be absent without a live
browser. Unsupported dynamic forms should remain pending/unsupported,
rather than silently bypass native validation. Native callback parser errors
are reported locally, and framework code may reopen or replace the form or
emit an error message; no universal validation-result contract exists.

### D4. Synchronous input()

InputFunction.childEvaluate splits evaluated specifier strings on ##, parses
native VarSpec and InputType options (name, value, prompt, type, option map,
valueList) before creating InputPanel. Types include TEXT, LIST, CHECK, RADIO,
LABEL, PROPS and TAB. These metadata are accessible at this source boundary,
but VarSpec and panel processing are internal; no public input DTO is exposed.
The current path creates Swing controls, sizes against screen dimensions,
creates JOptionPane/JDialog and blocks for the response. Cancel/close returns
BigDecimal.ZERO without assigning values. Success reads the controls, converts
list/radio index or string, checkbox 0/1, property strings/JSON and optional
subvariables, tab aggregate values, trims values and sets them on the same
resolver, then returns BigDecimal.ONE. Empty input returns success.

Extract the native spec parsing and assignments into reusable logic, with an
interaction service delivering values to the suspended interpreter using native
semantics. Do not restart the macro after input or discard its variables.
Blocking the EDT while awaiting an API answer could prevent campaign events or
callbacks from processing; native modal dialogs run a nested event loop. A
future design must explicitly test scheduling, cancellation, connection loss,
timeouts and context changes, including nested or sequential input. No proof
of safe asynchronous continuation exists yet.

### D5. Dynamic JavaScript

Graal JS used by js.evalURI and framework UDFs is distinct from JavaFX WebView
JavaScript. HTMLWebViewManager loads content, injects the Java bridge and
attaches listeners; its JavaBridge exposes panel name, kind, user data and
logging. DOM, event handlers, browser validity, asynchronous callbacks,
lib:// resource loading, and dialog execution APIs depend on renderer and
thread coordination. MapTool documentation describes separate HTML5
JavaScript and MTScript environments, asynchronous requests and the risk of
crossing JavaFX/Swing threads. Static HTML capture can include scripts and
declared metadata while leaving runtime requirements unresolved. No evidence
establishes that Graal alone supplies these WebEngine APIs or DOM.
Dynamic HTML requires an actual compatible native WebView execution environment
or a future supported adaptation, with no browser emulation.

### D6. Proposed interaction lifecycle

1. Authorized native execution prepares and verifies map, selection, token
   context and macro identity on the executor.
2. The native parser requests an interaction. Capture native content/spec and
   register a pending interaction with its origin/context and revision.
3. Expose explicit metadata, original content, available actions and any
   unsupported dynamic requirements to the consumer.
4. An authorized response refers to the pending interaction and submit
   control. Check revision, current context and allowed values, preserving
   hidden native values and native validation limitations.
5. Invoke the native form encoding and callback dispatch, or satisfy the
   original input() resolver continuation. Observe further interactions,
   local completion/error and campaign changes.
6. Maintain the executor context until the interaction is resolved or
   explicitly cancelled; reconcile state and report uncertain outcomes.
   Do not retry uncertain execution automatically.

An interaction can outlive the generating macro; one execution can create
multiple forms or callbacks. Ownership, trust and approval extend to those
subsequent actions. An AI consumer receives fields/options and permitted
actions; game-system processing remains in the framework.

### D7. PF2E MTLib compatibility evidence

Read local PF2e_MT_Framework library version 0.16.0, namespace ca.pz2e.
Exact installed campaign add-on content was not checked.

| Example | Confirmed dependencies |
| --- | --- |
| Attack | public/script/Token/add_action_to_token.js creates buttons invoking js.ca.pz2e.personal_action(action ID, currentToken()). Action/personal_action.js can prompt for configuration via input(); core_action.js uses synchronous input for force-use and conditional action choices, then calls attack_action.js. Attack reads acting token, linked weapon/item, effects, theme data, and uses MTScript roll evaluation and native chat. Therefore selection alone cannot substitute for correct resolver token and native registered JS functions. |
| Change HP | Token/add_common_macros.js invokes js.ca.pz2e.change_hp(currentToken()). Health/change_hp.js builds HTML in its Graal JS function, reads theme and token HP, then uses MTScript.evalMacro to open dialog5 with input=1. HTML includes hidden tokenID, hpChangeVal default 0, damage type/special selects, ignoreResImm checkbox, hpChangeType radio with lethal default, current/max/temp HP defaults, and Submit/Cancel controls. Action is Change_HP_Form_To_JS@Lib:ca.pz2e/self/impersonated; the callback reads tokenID and passes macro.args back to the same JS function. This form has statically generated controls; browser-side scripts are not needed to generate these particular fields. Framework validation and subsequent side effects remain native. |
| Multiple selection | mtscript/public/Condition_Set_Basic.mts calls getSelected; Effect/add_persistent_damage.js uses MapTool.tokens.getSelectedTokens. Helper/macro_panels.js generates group operations reading selected IDs. |
| Initialization/local state | mtscript/public/onInit.mts defines MTScript UDFs and loads JS with js.evalURI; script functions register via MTScript.registerMacro. events.json declares initialization, movement, initiative and mouse-over callbacks. Local data and registered functions are part of runtime readiness. |

These representative paths show that a static HTML proof alone cannot establish
attack compatibility. Synchronous input and Graal UDF registration are
necessary subsequent validation targets. No PF2E macros were executed.

## E. Observation and results

| Evidence | Meaning |
| --- | --- |
| Request local write completed | Delivery/execution unknown. Native ExecLinkMsg/ExecFunctionMsg provide no correlated acknowledgement. |
| Local dispatch begins | Executor accepted context and starts a native entry point. A future request ID can correlate local observations. |
| Local interpreter returns | Stronger evidence than remote transmission; runMacro returns output and can throw ParserException, but higher-level MacroManager and runMacroLink catch abort/assertion/parser/JS errors and may return void. Capture the actual exception/return paths before they are swallowed. Return may indicate an interactive form has been opened, not that its callback has completed. |
| Form opened/submitted | Observe native HTMLFrameFactory and InputFunction plus FormActionEvent/continuation; correlate instance and revision. Submission dispatch may fail or produce another interaction. |
| Local chat/error | MapTool.addLocalMessage/addErrorMessage and ChatMessageAdded provide executor-local evidence; server-directed chat is visible to recipients. Silent abort, output suppression and local errors require separate observation. |
| Campaign events | Observe native token/property/initiative updates on both sessions; refresh using the existing C# mechanisms when needed. Changes may originate from other clients or framework events. |
| Disconnect/process death | Unknown outcome after dispatch, possibly partial campaign changes. Reconcile authoritative state; never silently retry. |

Distinguish invocation accepted, start, parser segment completion, pending
interaction, callback completion, explicit failure/cancel and uncertain
outcome. Local interpreter evidence can establish completion of an identified
call under the controlled runtime, but async callbacks, swallowed framework
exceptions and concurrent server events limit claims of overall framework
success or causal attribution. Preserve native output audience and existing
human authority over any campaign mutation; neither local success nor an
observed state delta implies every intended effect occurred.

## F. Proposed minimum proof of concept

After owner approval, use a disposable isolated test server/campaign and
a compatible Java runtime. Split the demonstration into independently gated
experiments.

1. Start the adapted Java runtime without a graphical frame or display
   dependency, isolated preferences and explicit shutdown. Prove native
   parser initialization and native event dispatch using a harmless local
   expression and synthetic model. Record any services that still require
   graphics.
2. Establish a distinct GM connection, verify server-assigned role, campaign
   map/token availability, library readiness and native map/selection
   readback. Compare with the existing C# observation session. Demonstrate
   that a separate human GM's selection stays unchanged.
3. Execute an explicitly approved harmless native button or dedicated
   uniquely scoped test macro. Verify exact selected token context, native
   interpreter entry and completion. Use a test macro that opens a simple
   static legacy HTML form with a text field and native macroLinkText action.
4. Capture original HTML and native options before rendering. Return field
   name/default/action to the caller, accept a test value, use the extracted
   existing native submission path and verify the callback receives the
   expected macro.args and token context. Callback sends a recognizable
   GM-directed marker visible to authorized connected observers.
5. Verify map/selection isolation, no unrelated campaign mutation, callback
   result, authoritative observations, cleanup and disconnect. Include
   cancellation/stale-response checks and a deliberate harmless parser error.
   Then independently test input() and a static dialog5 form; defer dynamic
   WebView behavior until a compatible runtime is established.

A first proof should use a synthetic macro and static form to isolate native
context and callback adaptation. The demonstration requires owner approval
for any campaign setup or test macro creation and for live mutation or
restoration. There is no authorization for combat or destructive macros.
The 7.2b investigation makes no production change.

## Source evidence

Pinned commit 0016acbddd8958a588caa0c8faaee862420251e9, MapTool 1.18.9.
Source references below are relative to the pinned
[Java source root](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool).
Method names above identify the relevant implementation.

- client/MapTool.java, MapToolClient.java, ClientMessageHandler.java,
  MapToolLineParser.java, MapToolExpressionParser.java, MapToolVariableResolver.java,
  server/ClientHandshake.java, server/MapToolServer.java
- client/ui/zone/SelectionModel.java, ZoneRenderer.java,
  client/functions/TokenSelectionFunctions.java, MapFunctions.java,
  FindTokenFunctions.java, model/MacroButtonProperties.java,
  client/ui/commandpanel/CommandPanel.java, client/macro/MacroManager.java
- model/library/LibraryManager.java, addon/AddOnLibrary.java,
  addon/AddOnLibraryImporter.java, client/script/javascript/JSScriptEngine.java,
  api/JSAPIMTScript.java, api/JSAPITokens.java
- client/ui/htmlframe/HTMLFrameFactory.java, HTMLContent.java, HTMLDialog.java,
  HTMLFrame.java, HTMLPane.java, HTMLPaneFormView.java, HTMLWebViewManager.java,
  HTMLPanelContainer.java, client/swing/SubmitFormView.java,
  client/functions/MacroDialogFunctions.java, MacroLinkFunction.java,
  InputFunction.java
- [Native protocol schemas and provenance](../third_party/maptool/1.18.9/provenance.md).
- RPTools documentation for [dialogs and frames](https://wiki.rptools.info/index.php/Introduction_to_Dialogs_and_Frames),
  [HTML5 JavaScript functions](https://wiki.rptools.info/index.php/HTML5_-_JavaScript_functions),
  [asynchronous JavaScript requests](https://wiki.rptools.info/index.php/Asynchronous_Javascript_Requests),
  and [MTScript JavaScript APIs](https://wiki.rptools.info/index.php/js:MTScript).
- Local PF2e_MT_Framework source, version 0.16.0, paths in D7.
  [Framework repository](https://github.com/ColdAnkles/PF2e_MT_Framework).

The supplied JAR hash matched provenance
23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9.
All seven JAR-embedded protobuf schemas matched vendored files byte for byte.
Bytecode inspection corroborated parser-to-HTMLFactory dispatch, the legacy
and HTML5 form encoding paths, the callback dispatch, and the modal input
dialog. No JVM client startup, live server connection, macro execution,
form submission or GUI observation was performed.


## Stage 1 native GM runtime

Historical Stage 1 validation. Later default runtime changes are recorded
under 7.2d-f and Increments 1-5.

The implementation in [MapTool.Headless.Java](../src/MapTool.Headless.Java)
uses the exact application JAR with SHA-256
`23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9`
and the installed 1.18.9 dependency JARs. Java 21 is required. The JDK used
for the proof was Microsoft OpenJDK 21.0.13.1. The C# client was untouched.

### Reuse and initialization

The manifest advertises `LaunchInstructions` and pinned revision
`0016acbddd8958a588caa0c8faaee862420251e9`. The installed launcher uses the
same main class. It calls `MapTool.main`, whose supported flags cover
debugging, version, window placement, macro listing and loading a campaign.
The startup path unconditionally initializes JavaFX, shows a splash and
constructs `MapToolFrame`; its error path can create a JFrame and dialog.
The source establishes that stock startup provides no display-free entry
point. A direct adapter using the native campaign model additionally
encountered a HeadlessException because Campaign eagerly constructs
ExportDialog. The normal native handshake and message handler require
frame widgets, renderer installation and framework callbacks.

The adapter therefore uses a small pinned source patch, applied only in the
ignored build directory and compiled against the original JAR. The original Stage 1
overlay contained seven native classes, with regular application paths preserved.
The subsequent Increment 5 patch touches 34 upstream files.

- `AppPreferences`: uses a dedicated headless preference node.
- `MapTool`: skips the default personal server, retains the native parser
  initialization and installs the independent remote client in its facade.
- `Campaign`: avoids eager screenshot export dialog construction.
- `ClientHandshake`: uses native password challenge, key store, wire
  messages and server role/policy, then skips toolbar, game data and add-on
  imports in Stage 1. Public key enrollment and non-GM authorization fail.
- `MapToolConnection`: preserves native authentication and transport,
  routes failure to process status and guards unopened socket state.
- `MapToolClient`: uses native connection state, roster, server commands,
  timed heartbeat and shutdown, avoiding GUI reconnect/personal server
  transitions and shutting down its heartbeat executor.
- `ClientMessageHandler`: preserves native EDT dispatch and
  `Campaign.fromDto` conversion; installs the campaign in the native
  client without rendering or running campaign-load callbacks.

At Stage 1 all other native runtime classes came directly from the existing JAR
and bundled dependencies, including `ConnectionFactory`,
`SocketConnection`, `LocalPlayer`, `ServerCommandClientImpl`,
`MapToolLineParser`, `MapToolExpressionParser`, `Zone` and `Token`.
There is no separate Java campaign cache. The separate process uses a
fresh data directory for its client ID, keys and logs. Password input is
the existing `MAPTOOL_GM_PASSWORD` environment variable. Host, port and
distinct username are explicit arguments or environment values.

The runtime creates the native remote connection and player, initializes
the MapTool facade, starts native authentication and requests no campaign
changes. The server's normal initial roster and SetCampaignMsg are received;
the native EDT installs the campaign. Readiness requires the authenticated
GM role confirmed in the server roster, a connected transport, received
campaign and zero AWT windows.
Native heartbeat scheduling and a bounded observation interval follow.
STOP on standard input, process shutdown, failure or the observation
deadline ends the session through native close. The entry point exits the
one-session JVM after closing the transport and cancelling heartbeats.

### Validation and limits

The read-only proof observed the same campaign name and identity, one map
and all five token IDs as the C# authoritative snapshot. The landing-map
candidate matched the available map. The Java process reported GM from the native
handshake and server roster. Strict Java headless mode reported zero AWT
windows and Windows reported a zero main-window handle. Two native
heartbeat submissions and two native outbound frame completion callbacks
occurred during the final 45-second observation. The TCP connection was
observed established and subsequently in TIME_WAIT after process exit. Heartbeats
are keepalives. MapTool's server discards them without an acknowledgement.
The native receiver may log Socket closed during normal disconnect.

The original proof omitted framework registration, asset loading, game
data, renderer-backed map context, SelectionModel and macro execution.
Campaign-changing events outside initial synchronization terminated that
proof. It verified campaign identity and tokens at initial snapshot time.
No GUI owner observation of the live session was performed. The retained
`StageOne` entry point now shares passive startup and event handling with
`NativeAdapter` and reports `GAME_DATA` separately from GM readiness.
Neither entry point executes incoming peer macros.

The original Stage 2 recommendation called for non-rendering map lifecycle,
serialized event handling and isolated selection readback while guarding
script callbacks. The following 7.2d–f checkpoints record the implementation.


## Milestone 7.2d — Persistent native adapter

Historical implementation checkpoint before incremental native event synchronization.

The C# console launches the compiled Java adapter directly with a dedicated
data directory, inherited password environment variable, and redirected
standard streams. The adapter uses the same native startup and seven-class
overlay demonstrated in Stage 1. It waits for the native GM role, roster,
campaign and zero-window verification before emitting readiness. It keeps
the native session open while the parent queries it. EOF, shutdown, or
failure triggers native close and process termination. The parent bounds
shutdown and terminates its child if graceful cleanup fails.

Native campaign objects remain in the Java process. Queries execute on the
native EDT to serialize access with campaign installation. Initial campaign and replacement campaign,
connection, readiness, heartbeat, chat and failure events are structured.
The Stage 1 unsupported-event guard remains active: incremental map and
token updates require further native adaptation, and the adapter terminates
on unsupported state-changing events. Peer macro execution and script
callbacks remain disabled. A heartbeat event reports native submission,
with no server acknowledgement implied.

The previous bounded Stage 1 entry point remains available for isolated
testing. The console defaults to Java ownership. Its explicit
--legacy-protocol mode preserves standalone C# operations for reference
and regression testing; it launches no Java process.

### Live observation

The C# console launched a distinct GM identity against the development
server. It received connection, campaign and ready events,
then successfully requested status, runtime information, campaign metadata,
one map and all five token summaries in the development campaign.
Two native heartbeat submissions were observed during the 45-second
observation interval. TCP inspection confirmed a single established client
connection owned by the Java child, with no connection owned by C#.
Status remained connected after the interval. A shutdown request returned
success, the native disconnected event reported transportAlive=false,
and the console exited with code zero. Both process IDs were absent
afterward and the client TCP socket was in TIME_WAIT. No campaign mutation,
macro execution or owner GUI verification was performed. Chat and campaign
replacement events are implemented but were not observed live.
### Automated validation

Java focused tests passed configuration, native initialization, campaign
dispatch and query readback, absence of AWT windows, closed status,
cancellation and native authentication rejection. Five focused C# tests
passed serialization and out-of-order correlation, sequential requests,
asynchronous events, graceful shutdown, startup failure, unexpected exit,
malformed output and cancellation. The complete C# Release regression
suite passed 402 tests, with zero failures or skips. The Release build
reported zero warnings and errors. The pinned MapTool JAR SHA-256 remains
23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9.

## Milestone 7.2e — Native campaign event synchronization

Historical implementation checkpoint before local native selection and passive runtime initialization.

Source inspection of pinned 1.18.9 confirmed the following native paths.
All supported headless model operations and IPC state queries run on the
EDT. Receive order matters for replacements, deletions and subsequent
partial updates.

| Native message(s) | Native processing and headless behavior |
| --- | --- |
| SetCampaignMsg | ClientMessageHandler calls MapTool.setCampaign; headless uses MapToolClient.setCampaign(Campaign.fromDto). Complete campaign replacement. Server installs roster before sending initial campaign. |
| PutZoneMsg, RemoveZoneMsg | Campaign.putZone/removeZone update the GUID-indexed model. PutZone completely replaces an existing map, including tokens and initiative. No renderer is created. |
| RenameZoneMsg, ChangeZoneDisplayNameMsg, SetZoneVisibilityMsg, SetZoneGridSizeMsg, SetZoneHasFowMsg, SetVisionTypeMsg, SetBoardMsg | Native Zone setters modify existing map state. Rename and display alias are distinct. |
| EnforceZoneMsg, EnforceZoneViewMsg, RestoreZoneViewMsg | GUI renderer navigation and view state. Enforced map is reported as a view request; player map changes use UpdatePlayerStatusMsg and native Player fields. At 7.2e independent local selection was deferred; implemented in 7.2f without a renderer. |
| SetCampaignNameMsg, SetCampaignLandingMapMsg, UpdateCampaignMsg, UpdateCampaignMacrosMsg, UpdateGmMacrosMsg | Native campaign metadata, CampaignProperties replacement and macro definition arrays. No macro execution. |
| PutTokenMsg, EditTokenMsg | Token.fromDto followed by Zone.putToken/editToken. Complete token replacement; native ordered token list is updated by GUID. Edit also posts TokenEdited. |
| RemoveTokenMsg, RemoveTokensMsg | Zone.removeToken/removeTokens remove GUIDs from both map and ordered list. Repeated removal is harmless. |
| UpdateTokenPropertyMsg | Token.updateProperty applies the specified native Update to the existing token and posts model changes; preserves unrelated fields. GUI light flushing is bypassed in strict headless mode. |
| StartTokenMoveMsg, UpdateTokenMoveMsg, StopTokenMoveMsg, ToggleTokenMoveWaypointMsg | Native renderer movement-selection preview, not committed positions. Updates may be coalesced by the native movement queue. Committed motion is observed from token DTO or position property updates. |
| SetTokenLocationMsg | Native handler is restricted to a player named Table and involves screen-coordinate conversion and outbound mutation. Other identities ignore it. |
| UpdateInitiativeMsg, UpdateTokenInitiativeMsg | InitiativeList.fromDto / Zone.setInitiativeList replace the list; TokenInitiative.update changes an indexed occurrence without transmitting. Native index mismatch falls back to a unique token occurrence. Ambiguous occurrences trigger map reconciliation. |
| MessageMsg | TextMessageDto provides source, channel, optional target and raw message. Headless emits inert JSON; no chat macro transformation is executed. |
| PlayerConnectedMsg, PlayerDisconnectedMsg, UpdatePlayerStatusMsg | Native client roster add/remove and Player map GUID/loaded fields. The graphical handler updates status synchronously on the receiver; headless queues it for consistent roster order. |
| HeartbeatMsg, live typing, pointers, notification/view commands | No durable campaign-model mutations. Native periodic heartbeat still sends on the single connection. |
| SetFowMsg, ExposeFowMsg, HideFowMsg, ClearExposedAreaMsg, UpdateExposedAreaMetaMsg, UpdateMaskTopologyMsg | Native Zone fog/meta and topology model methods. Renderer-only flushes are omitted. |
| PutLabelMsg, RemoveLabelMsg, DrawMsg, UpdateDrawingMsg, UndoDrawMsg, ClearAllDrawingsMsg, SetWallTopologyMsg, UpdateWallDataMsg | Native Zone label, drawable and wall model methods. |
| SetServerPolicyMsg | ServerPolicy.fromDto, MapToolClient.setServerPolicy. |
| ExecLinkMsg, ExecFunctionMsg | Native ExecFunction.isMessageForMe determines targeting. Non-targeted requests are ignored; targeted requests invalidate the session without execution. |
| BootPlayerMsg, transport failure | Self boot or unexpected disconnect invalidates the session. Boot directed at another player is ignored. |

Native model sources:
[Campaign](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Campaign.java),
[Zone](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Zone.java),
[Token](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java),
[InitiativeList](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/InitiativeList.java).
Server sources:
[MapToolServer](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/MapToolServer.java),
[ServerMessageHandler](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java),
[ServerCommandClientImpl](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ServerCommandClientImpl.java).

The server registers clients before initial campaign transmission and forwards
many messages while posting their model update to its EDT. Native messages do
not carry a campaign revision. Headless serializes processing of the initial
snapshot and subsequent events, including those received before IPC readiness.
An unexpected map-targeted event before its map exists is terminal. Recovery
from an unknown map remains unverified. Native handlers explicitly tolerate late
rename, alias, grid, vision, wall and undo-draw events for maps that no longer
exist. Headless preserves these no-op cases. Token deletion uses native
Zone removal. Initiative removal is driven by subsequent authoritative
initiative messages. Calling InitiativeList.update to prune entries locally
would send an unauthorized update to the server. A single GetZone request reconciles an
observable inconsistency on a known map. The matching map replacement is
accepted, with state queries suspended until it arrives. Native source does
not provide causal versioning or a snapshot barrier. Repeated GUID-token/map
puts and deletes converge. Duplicate non-idempotent operations (for example
flipX) lack identity and cannot in general be distinguished from legitimate
repeated actions.

Remaining Stage 1 guards include renderer-derived ExposePcAreaMsg, asset
transfer, framework/add-on and data-store synchronization, and unknown
native messages. Targeted peer execution remains disabled; framework
initialization, map renderer/view state and selection context are deferred.
No automatic reconnect, asset download, macro execution or campaign write
was added.


### Validation

The Java launcher passed event and lifecycle fixtures against the pinned JAR.
The focused C# IPC suite passed 6 tests and the complete C# suite passed
403 tests (zero failures/skips). Release C# compilation passed with zero
warnings/errors. The fixture drives the real native ClientMessageHandler
with serialized protobuf events. The reconciliation fixture injects a
same-map PutZone response because its client is disconnected. Live GetZone
reconciliation was not triggered during owner gameplay.

Three bounded, separate read-only observations used the distinct native GM
identity. The 120-second run confirmed idle stability. The 300-second
owner-guided observation saw token movement, property updates, initiative,
map and chat events without disconnection. The subsequent 60-second
gameplay observation recorded 2 moves, 87 token updates, 3 initiative
updates, 3 map updates, 12 chat messages and 3 heartbeats. Token coordinates
and raw HP reflected changes; initiative advanced from round 1/current
index 4 to round 2/current index 0, and subsequent queries confirmed the
new state. Each run verified one client TCP connection owned by Java,
normal console exit and transport disconnection. The final 60-second run
preceded the last narrow native-equivalent missing-map no-op adjustments,
which were verified in Java fixtures. No new test token or map creation,
removal, or remote roster departure was observed in the live windows.

## Milestone 7.2f - Native map and selection context

Historical implementation checkpoint before the synthetic runtime adapters.

SelectionModel's constructor only stores the Zone. Its replaceSelection,
removeTokensFromSelection and getSelectedTokenIds methods can operate in
headless mode, with one qualification: isSelectable calls Zone.isTokenVisible,
which calls MapTool.getFrame().getZoneRenderer(this).getPlayerView() when fog
is present. AppUtil.playerOwns returns true for a GM, so checking native
ownership first in the headless overlay preserves the native eligibility
result without needing that GUI dependency. The original application JAR is
used with the existing classpath overlay mechanism.

The native event bus dispatches SelectionChanged synchronously. The adapter
serializes requests and reconciles selection after authoritative campaign
messages on the EDT. The current map and per-zone SelectionModel instances
are Java process-local. MapFunctions.setCurrentMap and TokenSelectionFunctions
require the stock frame/current renderer; their underlying model operations
provide the display-free implementation boundary. The adapter does not invoke
the MTScript functions or publish renderer lifecycle/readiness events.

Source evidence at pinned revision 0016acbddd8958a588caa0c8faaee862420251e9:
client/ui/zone/SelectionModel.java, client/functions/TokenSelectionFunctions.java,
client/functions/MapFunctions.java, client/ui/MapToolFrame.java,
client/AppUtil.java, model/Zone.java, and events/MapToolEventBus.java.

Live verification used the authorized development campaign with two maps.
The adapter switched to the alternate map and back, selected a single token,
selected two other tokens together, and cleared selection.
Follow-up IPC queries confirmed membership at each step. Six selection events
and one heartbeat were observed, campaign queries succeeded, and native status
reported connected with zero windows. The owner confirmed that the human GM's
map and selection remained unchanged throughout the test. Live campaign
mutations were outside this test; incremental event synchronization remains
covered by the existing native Java regression scenarios.

## Native runtime initialization — owner review specification

Historical source investigation and implementation specification. Completed
dispositions are documented below.

### Evidence and minimum runtime

This extends sections A, D7 and Stage 1 using the persistent adapter and the
[verified MTLib inventory](PROTOCOL.md#native-add-on-reference-and-framework-dependency-discovery).
The pinned source checkout reports revision
`0016acbddd8958a588caa0c8faaee862420251e9`. The application JAR SHA-256
matches Stage 1. Selected class signatures for the parser, add-on lifecycle,
data store and Graal engine were also inspected with Java 21 javap (the
command printed the signatures but reported a file-access error at exit).
No interpreter or framework script was executed. The PF2E archive MD5 still
matches `c6708ef88cbd167a4f45a29d880d75b4`; the initialization, first-init,
data loader, UI update, event metadata and macro-panel sources examined below
match the corresponding archive entries after line-ending normalization.
The previous live discovery remains the evidence for the advertised identity.

At the time of this investigation the native parser was already constructed.
The table records the original service requirements. The implemented
[passive services](#implemented-passive-services-increment-1) and
[scoped asset storage](#implemented-preparation-boundary-increment-3)
supersede the original proposal to populate the global asset manager.

| Native component (paths relative to the pinned Java source root) | Original findings and proposed services |
| --- | --- |
| `client/MapTool.java`, `client/MapToolLineParser.java`, `client/MapToolExpressionParser.java` | MapTool owns the line parser; its static expressionParser registers native functions through the expression parser constructor. Reuse these singletons. Native `runMacro` establishes macro context and resolves library macros. Token fallback searches renderer lists; parser completion refreshes the frame conditionally. |
| `client/MapToolVariableResolver.java`, `client/functions/UserDefinedMacroFunctions.java` | Resolver supplies scope, token and variables. Undefined-variable prompts and initiative permission checks need interaction/context adapters. defineFunction registers aliases in the native parser; enumerate actual aliases for evidence. |
| `client/macro/MacroManager.java` | Slash commands and user-facing macro dispatch. Direct library initialization uses runMacro; complete button/chat dispatch is a later concern. |
| `model/library/LibraryManager.java` | init initializes library-token tracking, loads built-ins and registers the add-on slash-command listener. Initialize once per process before campaign events can require tracking. Verify tracking from initial native campaign and subsequent reconciliation; avoid automatically executing library-token callbacks. |
| `client/MapTool.java` startup URL factory | Register native RPTURLStreamHandlerFactory with asset and lib handlers once (cp provided by factory). Native lib URIs are needed for JS and HTML resources. Skip desktop startup, JavaFX, splash, sound and graphical AppSetup installation; retain isolated application directories/preferences, localization and native asset services as required. |
| `model/gamedata/DataStoreManager.java`, `GameDataImporter.java`, `DataStoreUpdateClientsProxy.java` in same directory | The normal remote handshake imports game_data_dto into the remote-update memory store. Import before registering any framework; keep subsequent native data changes synchronized. The default store wraps this memory store and propagates local writes. |
| `model/library/addon/AddOnLibraryImporter.java`, `AddOnLibraryManager.java`, `AddOnLibrary.java`, `AddOnLibraryData.java` | Import original verified archive, populate native AssetManager, resolve library URI/resource paths, track event metadata and native add-on namespace. Registration invokes initialization; use a deliberate execution boundary. |
| `client/script/javascript/JSScriptEngine.java`, `api/JSAPIMTScript.java`, `JSMacro.java` | Graal JS context builder exports annotated host APIs, creates trusted add-on contexts and supplies MTScript bridge. registerMacro requires trusted context and installs native js-prefixed functions. Preserve native trust checks. Context creation and API bindings are distinct from evaluating framework scripts. |
| `client/script/javascript/api/JSAPITokens.java`, `JSAPIToken.java` | Current/all-map token lookup and selected-token APIs assume renderer instances. Route required semantic operations through native Campaign/Zone/Token and existing NativeSelection; use matching native token objects and resolver context. |
| `model/Campaign.java`, `client/functions/MacroFunctions.java` | Native GM/campaign button creation and update mutate campaign lists, then reset graphical panels. Extract/guard panel refresh in headless branch and preserve index and property semantics. Local panel-model changes are observable locally. Both lists are campaign-backed; the inspected add/save methods and GmPanel/CampaignPanel.reset themselves do not send updates. Verify persistence and synchronization independently before enabling writes. |
| `client/functions/MacroLinkFunction.java`, `ExecFunction.java` | Native callbacks send server commands, including self-targets. Incoming execution is a separate authority boundary. Do not enable automatic peer execution by restoring the stock message handler wholesale. |

The original static `NativeLibraryAssets` transfer verified the original MD5,
size and metadata, then deleted the assembled archive while retaining
inspection text and manifest. Native import needs the whole verified asset,
including binary images and JSON data. Extend verified transfer ownership
to retain the bounded archive in isolated session storage (or retain verified
bytes) until invalidation/shutdown; do not reconstruct an MTLib from the
inspection catalog. `NativeAddOns` remains the advertisement authority and
`NativeEvents` remains the single incoming model dispatcher. The initial
`native-stage-one.patch` handshake skipped remote game data and imports. Increment 2 now imports game data and applies the six remote-store
messages on the EDT. Increment 3 prepares verified native library objects
from the original verified archive, using isolated native Asset storage and
native resource lookup. The add-on reference dispatcher still performs
passive reference tracking.

### Corrected builtin lifecycle boundary

The pinned source has two distinct registration methods. The call from
`BuiltInLibraryManager.loadBuiltIns()` resolves to its own
`registerLibrary(BuiltInLibrary)`, which only inserts into its native
namespace map. It then calls `ClassPathAddOnLibrary.initialize()`, which
only calls `AddOnLibrary.registerSheets()`. It does not reach
`AddOnLibraryManager.registerLibrary(AddOnLibrary)` or the full
`AddOnLibrary.initialize()` callback chain. The installed builtin add-on
JAR contains two stat-sheet archives, neither with an events.json entry.
Native parser functions are registered independently by the expression
parser. Executable initialization is therefore unnecessary for passive
builtin metadata and resource resolution.

The headless overlay explicitly loads builtin resources and namespace
entries without registering sheets or the add-on slash-command listener.
The existing native token manager reconciles its tracking from the
authoritative campaign on model dispatch. Desktop initialization retains
its original sheet registration and listeners. Stat-sheet presentation,
active add-on registration, trusted JavaScript contexts and framework
callbacks remain deferred to subsequent authorized work.
Passive runtime status represents infrastructure readiness only.

### Normal client load sequence and proposed headless ordering

Stock MapTool startup installs URL handlers, initializes libraries and asset
transfer services, creates the frame and installs a campaign. In
`server/ClientHandshake.handle(ConnectionSuccessfulMsg)`, the remote client
sets policy and player role, clears prior campaign data, imports the handshake
game data and asynchronously resolves each advertised asset with
AssetManager.getAssetAsynchronously. Its completion callback calls
AddOnLibraryImporter.importFromAsset and LibraryManager.reregisterAddOnLibrary.
The latter deregisters an existing namespace, registers the new object and
posts library events. The initial SetCampaignMsg follows the handshake.
There is no explicit combined campaign-and-library readiness barrier in this
path. The headless implementation should wait for both initial authoritative
campaign/context and game data before any initialization script starts.

AddOnLibraryManager.registerLibrary inserts the namespace before calling
AddOnLibrary.initialize. The native sequence is sheet registration, library
data initialization, needs-init lookup, removal/recreation of the named
trusted JS context, JS then MTScript onFirstInit if required, flag update,
then JS and MTScript onInit. AddOnsAddedEvent follows initialize returning.
The namespace may be visible despite failure. AddOnLibrary.initialize uses
nested futures, and its off-EDT callMTSFunction queues execution with
invokeLater and immediately returns a completed future. A join on the outer
method or AddOnsAddedEvent cannot prove the callback finished. Calling the
whole method on EDT and waiting for a future that needs EDT can deadlock.

For the headless path, use a completion chain that awaits every data and
script step, schedules interpreter work onto the native EDT, and resolves
only after actual return or captured failure. Never block EDT waiting on
a task that dispatches to it. Preserve native event order and context/trust.
Report deferred callbacks separately from initial script completion. Keep
normal desktop methods and their callers intact. An isolated process timeout
is needed for non-returning scripts; a time limit cannot roll back their
effects.

### PF2E registration and effects

| Matched archive entry | Behaviour and impact |
| --- | --- |
| `events.json` | onFirstInit and onInit MTScript callbacks; legacy onInitiativeChange, onTokenMove, onMouseOver. Future automatic callbacks need independent authorization and completion handling. |
| `library/mtscript/public/onInit.mts` | Creates a named JS namespace with js.createNS, enumerates library.getContents, defines MTScript aliases from filenames and evaluates matching JS files through js.evalURI in that namespace. The JS registrations and parser alias registry are client-local. The library's native add-on JS context and explicitly created named script context both matter. |
| Same onInit, after registration | Generates image_dict and writes it to Lib:ca.pz2e; saves pz2e_enabledSources, calls Load_Addon_JSON, restores the old enabled-source value, calls createGMMacros and createCampaignMacros, then defers execFunction(ca.pz2e.updateUI). |
| `library/mtscript/public/Load_Addon_JSON.mts` | Reads static data JSON entries via data.getStaticData and writes properties, loads glossary and themes. The add-on's library properties are shared game data, even if values are unchanged. |
| `library/public/script/Helper/macro_panels.js` | Reads GM and campaign macro lists. Recognizes generated buttons by known label and generated-tooltip marker, preserves existing index/group where matched and updates properties; otherwise creates buttons. This is partial re-entry tolerance, with potential duplicates/overwrites and local inventory changes. |
| `library/mtscript/public/updateUI.mts`, `loadOverlays.mts`, `library/public/script/Display/party_overlay.js` | updateUI sends execLink targeting all clients. loadOverlays calls party_overlay, which reads PC library tokens, state and token images, then emits an overlay. The deferred self execFunction and subsequent all-client link are observable network execution requests. A local successful onInit is insufficient evidence of UI callback completion. |
| `library/mtscript/public/onFirstInit.mts` | Repeats registration, sets system, theme, image data and custom-content defaults, renames Grasslands or creates Player Characters map, imports data, creates macros, opens Welcome frame5 and schedules UI update. Optionally configures DateTime add-on theme. This is substantial shared mutation and can depend on another add-on. |

Native AddOnLibraryData.initialize uses the shared default data store with an
internal:needsInit flag. Missing namespace creates the namespace and marks
true; an existing namespace with no flag is marked false. The native
first-init completion sets the flag false. Its read/check/write is not an
atomic cross-client election. DataStoreUpdateClientsProxy sends property
and namespace updates to the server, so treating these as private client
initialization would be incorrect. Native schemas include
ConnectionSuccessfulMsg.game_data_dto and UpdateDataStore/UpdateData/
UpdateDataNamespace/RemoveDataStore/RemoveDataNamespace/RemoveData messages
in handshake.proto and message.proto, with DataStoreDto in gamedata.proto.
Use ClientMessageHandler's corresponding remote-store handlers as reference.
Importing incoming data via the default write-propagating store would echo
changes. The current headless dispatcher needs these message cases before
any framework registration.

Repeated connections run ordinary onInit again even when first-init is
complete. Native reregistration tears down the old add-on context and
registers again. AddOnLibrary.cleanup only removes its named add-on context;
it does not demonstrate removal of all dynamically installed parser aliases,
JS macro bindings, or the separate context named by js.createNS.
JSScriptEngine.resetContexts, JSMacro.clear and
UserDefinedMacroFunctions.clearUserDefinedFunctions are relevant whole-runtime
reset operations; verify parser alias removal before claiming reset.
Two GMs with distinct usernames and processes can hold independent local
registries and selections, but they share property writes, map changes and
peer execution broadcasts. A save-and-restore of enabled sources can
overwrite intervening edits. No native lock or exactly-once transaction was
identified. Avoid automatic repeat initialization within a session and
require owner approval for any initialization that can write or broadcast.
An authorized disposable campaign test is necessary even when the archive
is already present and the first-init flag is false.

### Compatibility and authorization boundary

The proposed first step led to [controlled registration in isolated
fixtures](#implemented-controlled-registration-boundary-increment-4).
Do not enable full PF2E onInit on existing live connections by default.
There is no verified framework-provided registration-only entry point.
Running only the initial registration lines would change framework lifecycle
semantics and would omit top-level JS side effects and required data setup;
it would need separate owner approval. Do not edit PF2E scripts, fake a
first-init marker, silently discard requested mutations, substitute a private
store for shared semantics, or claim readiness after partial initialization.

A narrowly scoped headless context adapter should supply the current native
zone, all zones, native token lookup and existing per-map selection without
constructing ZoneRenderer or MapToolFrame. Reuse the existing context in
NativeSelection. Add only the function call sites demonstrated by tests.
Pure presentation refreshes can be guarded, including macro-panel rebuilds.
Interactive operations require structured failure/capture (see sections C
and D), including undefined variable JOptionPane, input(), showError and
showWarning dialogs, HTML frame5/dialog5/overlay, renderer image/state lookup
and UI navigation. AddOnLibrary.registerSheets can show an error dialog.
PF2E Welcome and overlay paths need this handling even before normal attack
macros. Preserve failure details, avoid opening windows or blocking while
waiting for user input, and do not report an ignored interaction as success.
Full Swing/JavaFX rendering, external macro access preferences, asynchronous
legacy callbacks and complete PF2E execution remain separate work.

### Incremental implementation specification (proposed)

Historical owner-review specification. Increments 1-5 below were approved,
implemented and tested with synthetic-only execution. Refer to the
implemented boundaries for their actual behavior and validation. Step 6
is a conditional record of the original proposal. The owner has since
authorized the synthetic-only work described in the
[Increment 6A checkpoint](#implemented-controlled-scenarios-increment-6a).
The remaining proposal requires further authorization for real framework
initialization, campaign operations and macro invocation.

Each increment is independently reviewable and testable. Implement only
after owner approval. Keep existing NDJSON, Java 21 launcher and pinned
source patch conventions. Use the existing Java test runner and focused
tests in the adapter namespace. Keep default persistent operation read-only
with no framework scripts, no new general execution IPC and no changes to
the C# protocol library. Tests involving execution must use synthetic local
fixtures or a separately authorized disposable server/campaign.

1. **Initialize passive native services.** In StageOne startup, after
   isolated home/preferences are established and before connection/campaign
   dispatch, install native URL handlers once and initialize library
   services once. Check built-in loading and library-token listeners for
   script dispatch and split registration/list tracking from callbacks
   where required. Retain native parser singleton and Graal dependencies.
   Add an explicit passive runtime status separate from campaign READY.
   Tests: strict headless startup twice in separate JVMs, zero AWT windows,
   built-in parser function and native URL resolution, synthetic zone/token
   tracking without scripts, duplicate setup in one JVM rejected or
   coalesced, failure surfaced with bounded shutdown, existing lifecycle
   and selection tests pass. No outbound mutation or execution messages.

2. **Import and synchronize game data passively.** Extend the patched
   handshake to import server game data via GameDataImporter and
   getDefaultDataStoreForRemoteUpdate before the session becomes ready;
   handle the six native data update/removal messages through NativeEvents
   with native DTOs and remote-store semantics. Preserve EDT ordering;
   report missing or invalid initial data and failed import honestly, and
   clear local data on lifecycle reset without sending removal. Keep
   add-on initialization disabled. Tests: fixture handshake with populated
   namespace and needs-init flag, missing game_data_dto, malformed DTO,
   ordered property/namespace/store update/removal, no echoed writes,
   unrelated state preserved and query/event handling remains responsive.
   Verify against pinned schema and native handler behavior.

3. **Prepare verified native libraries.** Extend NativeLibraryAssets to
   provide original verified archive only while its exact namespace,
   version and asset key remain advertised. Use importer with native asset
   storage on the existing verified-file path, without invoking register
   or initialize; inspect native metadata and static resources. Keep
   transfer limits, cancellation, cleanup and asynchronous verification.
   Tests: synthetic MTLib containing binary and text assets and event
   metadata, resource bytes and native public macro lookup match archive,
   no callback marker, digest/metadata mismatch rejected, changed reference
   or cancellation invalidates prepared object, late result discarded,
   no native registration event or network write; run existing asset tests.

4. **Establish controlled registration and real completion on fixtures.**
   Add a small lifecycle coordinator in the Java adapter for authorized
   initialization of prepared exact identities only. Require synchronized
   campaign, data and context, and the approved identity set. Adapt
   AddOnLibrary lifecycle to expose completion of actual JS/MTScript
   callbacks, with errors and phase information; preserve normal
   registration and trust policy. Do not expose raw script evaluation.
   Track prepared, initializing, ready, failed and stale independently of
   advertised and transfer state. Coalesce duplicate initialization requests.
   If a reference/campaign changes or a callback fails, mark execution
   unavailable; stop and reconcile rather than retrying a potentially
   partial initialization. For the initial increment use a synthetic
   library with an existing first-init flag and local-only callbacks;
   use recording/failing transport for tests, fail before unauthorized
   network submission, and record attempts. Compare parser alias registry
   and registered JS function names to expected fixture registrations
   without executing discovered user functions. Tests: native callback
   ordering, first-init true/false/missing, actual delayed callback
   completion, thrown parser/JS error and partial registration, untrusted
   registration rejected, duplicate requests and stale identities, blocked
   write/exec request reported, no deadlock/zero windows; timeout handled
   by process shutdown with uncertain outcome where effects may have begun.
   For initial hot replacement/removal, invalidate readiness and require
   a clean JVM session before further execution until complete alias and
   context cleanup is proven.

   **Approved independent review acceptance requirements R1–R5 (increment 4).**
   The following requirements extend the approved specification above and are
   mandatory at the three internal checkpoints. Synthetic fixtures only.

   - 4A: R1 requires scoped asset resolution through native JavaScript initialization,
     including `AssetDataValue` conversions (`asAsset`, JSON object and array).
     Scoped values must resolve against their owning prepared resource store and
     fail after invalidation, without global cache publication or asset requests.
     R2 requires a distinct execution-readiness gate for passive services, synchronized
     authoritative campaign, game data, valid current-map context, healthy session,
     exact prepared identity, explicit authorization and recording/failing transport.
     R3 binds authorization to the campaign/session generation; replacement invalidates
     eligibility even with identical advertised references. Install transport
     protection before registration. Ordinary adapter startup remains passive.
   - 4B: reuse native registration and trust checks, the native add-on JS context
     and MTScript interpreter. Await the actual JS and MTScript callbacks in native
     order. Exercise the `addon:` datastore type, lowercase namespace and
     `internal:needsInit` independently for absent namespace, absent flag, true
     and false. Record rejected outbound mutations before transmission and inspect
     partial local changes. Test JS resources with the global cache empty for those
     keys, and inspect actual registered aliases and JS function names without
     invoking unrelated discovered functions.
   - 4C: maintain prepared, initializing, ready, failed and stale lifecycle states.
     Coalesce concurrent requests for the same authorization. Neither namespace
     insertion nor registration events establish readiness. Capture actual callback
     completion and exceptions, revalidate prerequisites at asynchronous phase
     boundaries, and discard late completion after cancellation, replacement or
     stale identity. Avoid EDT waits on EDT-dependent work and unexpected asset
     requests. Verify bounded process shutdown and uncertain outcomes. Require a
     fresh JVM after possible partial initialization until safe recovery is proven.
     Preserve existing storage limits and desktop behavior. General uncached
     asset-valued game data and builtin stat-sheet registration remain deferred.

5. **Adapt demonstrated semantic and presentation paths.** Use synthetic
   fixture callbacks to exercise the native library APIs, resolver, map
   and selection operations, macro panel model changes and UI boundaries
   listed above. Reuse NativeSelection and native models for both MTScript
   and JS access. Preserve the original graphical code branches. Collect
   errors at the actual interpreter boundary; record presentation requests
   through the existing proposed interaction boundaries. Unsupported
   synchronous prompts fail explicitly. Tests: correct current/all-map
   lookup and token selection, null/no-map behavior, trusted and untrusted
   operation enforcement, native macro list/index preservation for local
   fixture, error/dialog/overlay request without a window or hang, native
   desktop branch compiles and existing state tests pass. Do not treat
   an unsupported presentation or deferred callback as a completed script.

6. **Historical conditional owner checkpoint before PF2E initialization.**
   The original proposal identifies the need for an approved exact archived
   version, disposable campaign, permitted shared data and macro-list updates,
   map creation/rename permissions if first-init is considered, and callback
   recipients. Any separately authorized validation would require baseline
   campaign, library data, first-init flag, button definitions and both GM
   contexts, actual native callback order and completion, registered aliases,
   observed shared writes, deferred callbacks, errors and interaction requests.
   The 57 filename-derived MTScript and 134 literal JS name candidates are
   historical lexical comparisons, without establishing required registry totals.
   The original scope also requires authoritative post-state comparison and
   authorized stock-client comparison, repeated initialization and distinct
   GM observations to investigate duplicate/overwritten buttons, lost enabled
   sources, duplicate maps, broadcasts and independent selection. Unexpected
   or uncertain effects require an immediate stop and owner decision.
   Campaign cleanup requires explicit authorization, and disconnect
   verification would be part of the approved validation.
   Production-campaign use and arbitrary macro invocation are outside the
   conditional scope.

Run compilation and git diff --check for each increment, new targeted
tests and directly affected regression tests; full suites at major child
milestone/integration boundaries per AGENTS.md. Record exact commands and
counts. Future execution readiness must depend on actual native registry
and required callback completion, not on archive availability, handshake
success or a static candidate count.

### Implemented passive services (increment 1)

`5cd62a5` corrected the Java harness to stop on a nonzero compiler exit.
`ee1f797` initialized passive services before campaign dispatch.
`MapTool.initializeStageOne` retains isolated preferences and native parser
singletons, installs native asset/lib URL handlers and calls passive native
library initialization once. Duplicate setup is rejected. Built-in loading
inserts built-in namespace entries and reads resources while deferring
stat-sheet initialization, active add-on registration and slash-command
listeners. The native library-token manager tracks authoritative campaign
and zone removal without dispatching legacy callbacks. See the
[corrected builtin lifecycle](#corrected-builtin-lifecycle-boundary).

`StageOne.passiveRuntimeReady` represents infrastructure readiness, separate
from a received GM campaign and the controlled execution gate.
`StageOneTests` exercises native parser functions, built-in URI resource
resolution, passive tracking with no callback marker, duplicate setup,
removed-zone invalidation and zero windows. Its client is closed in a finally block even on failure, and process exit
is explicit because native library services can own background threads. The later full
suite includes this coverage. A separate historical standalone test count
for Increment 1 is not recorded.

### Implemented passive game data (increment 2)

`74e300e` imports handshake shared data into the native remote-update
datastore and orders its six update/removal messages on the EDT without
echoing writes. Initial malformed or failed imports clear local partial
state. `NativeGameData` reports pending, missing, malformed, failed or
ready, rejects uncached asset-valued data to avoid blocking the dispatcher,
and clears the store on shutdown. A connected campaign alone permits
no execution. Missing property's native DataValue is undefined and
`hasProperty` is false after removal, with sibling properties intact.
See the [wire and status contract](PROTOCOL.md#passive-game-data) and
[historical validation](../CHANGELOG.md#native-runtime-increment-2--passive-game-data).

### Implemented preparation boundary (increment 3)

`AddOnLibraryImporter.importFromFile` builds native metadata, event mappings,
resource mappings and an MTLIB Asset without invoking initialization. Its
normal `addAsset` path calls `AssetManager.putAsset`, which can notify asset
listeners and write to the persistent cache. The overlay supplies a scoped
native Asset map for passive imports and routes `AddOnLibrary` asset lookup
through that map; the desktop path retains `AssetManager.getAsset`. Native
unsupported media factories can return empty broken-image placeholders.
The scoped importer preserves those resource bytes in native DATA assets.
The original MTLIB bytes remain available only while the advertised identity
is current, with 64 MiB transfer and expanded limits, four prepared libraries,
128 recorded transfer identities and one verification worker. Cancellation,
reference changes and shutdown release the scoped assets; late completion is
discarded. In passive operation the global add-on manager and native callbacks remain inactive.

### Implemented controlled registration boundary (increment 4)

The Java adapter has an internal `NativeExecution` coordinator for the isolated
`NativeFixtureClient` only. Its authorization binds an approved exact
`NativeAddOns.Reference`, the verified native `AddOnLibrary` instance, the
fixture client, the campaign object and the campaign generation. The gate checks
passive services, the native GM context, synchronized initial game data, a valid
current map, no reconciliation pending, an active session and available scoped
assets. The ordinary persistent adapter reports `executionReady: false` and
exposes only the existing passive operations. No initialization IPC is exposed.

`AssetDataValue` retains its owning scoped lookup through conversion to Asset,
JSON object or JSON array. `AddOnLibrary.readFile` uses the scoped factory for
prepared libraries; desktop imports use the original native asset lookup.
The fixture tests checked that JavaScript resources were absent from the global
asset cache before and after execution, and that invalidated scoped values fail
without fetching assets. The original archive and existing storage limits remain
as described in increment 3.

`LibraryManager.registerControlledAddOnLibrary` delegates to the native
`AddOnLibraryManager`, which verifies the coordinator's authorization before
inserting into its existing namespace map. `AddOnLibrary.initializeControlled`
awaits the data initialization and each callback in native lifecycle order on the
EDT. `AddOnLibraryData.initializeControlled` awaits namespace creation, including
its native outbound notification, before setting the flag. The controlled path
uses `JSScriptEngine.evalAddOnScript` with the registered trusted add-on context
(the native ordinary `runJS` uses `evalScript`, which resolves the separate named
context map), and calls the native `callMTSFunction` on the EDT so the returned
future represents actual interpreter return. Each asynchronous continuation
rechecks the execution prerequisites. The added event is posted after the
callbacks and data stages complete; the coordinator establishes readiness only
after that future settles successfully. The desktop registration and
initialization entry points retain their original behavior.

The native datastore type is `addon:`, with a lowercase namespace and the
`internal:needsInit` property. The socket-free fixture client rejects and records
all server commands, including direct transport calls, before a transmission or
server-command local execution can occur. The four independent datastore cases
observed these outcomes:

- Absent namespace: local namespace creation remained visible, but its rejected
  `updateDataNamespace` interrupted initialization before the flag was written.
- Absent flag: the native local false flag was present after `updateData` was
  rejected. Neither callback ran.
- True flag: the native first-init JS and MTScript callbacks actually completed,
  and the local flag became false before the outbound flag update was rejected.
  Ordinary onInit remained unexecuted.
- False flag: ordinary onInit completed successfully with no outbound commands.
  The actual JS function names and MTScript alias locations were verified, and
  the unrelated fixture target and unused JS function were never invoked.

The lifecycle distinguishes prepared, initializing, ready, failed and stale;
requests for the same current grant share one initialization. Registration events
and namespace presence are insufficient. Cancellation, changed references,
campaign replacement (even with the same campaign ID and library advertisement),
and lost prerequisites invalidate eligibility. On each accepted `SetCampaignMsg`,
`NativeEvents.apply` installs the campaign and calls `StageOne.campaignReceived`,
which increments the generation and calls `NativeExecution.invalidateStale`.
This generation is local to the process and supplies no server revision or
concurrency guarantee. `NativeExecution.requireContext` allows grants only
during initial campaign generation. After any accepted replacement, the JVM
cannot issue a new grant, even if it never issued one before. A prepared grant
expires on replacement.
A ready datastore and unchanged advertisement do not establish that the data
belongs to the replacement campaign. Passive synchronization, selection and
inspection remain available, including after authoritative refresh. Another
grant requires a fresh JVM session with its prerequisites. The client does not
restart automatically.

The coordinator rejects subsequent initialization after a failure or stale
active registration and requires a new JVM. It records actual JS/MTScript
exceptions and recognizes rejected deferred execution commands through the
recording transport and the next phase guard.
Earlier fixture runs recorded an EDT exception from the deliberate deferred
native `execFunction` rejection. Increment 6A now captures that controlled
deferred rejection on its originating initialization while preserving EDT
scheduling. Registration and local data or alias changes may remain partially applied. The tests exercised
late completion after both JS and MTScript callbacks, without establishing
readiness after staleness. Cancellation cannot interrupt an executing interpreter
on the EDT. A timeout marks the outcome uncertain and requires a fresh JVM.
`NativeExecution.Initialization.stale` preserves that uncertainty even when
native completion runs before the queued timeout invalidation. A late return
does not establish what effects occurred. The isolated fixture process
terminated the non-returning synthetic callback
with exit code 2, observed by its parent within the bounded deadline. This does
not establish rollback or general deferred callback completion. No live campaign
connection, mutation or PF2E initialization was performed.

### Implemented semantic and presentation adapters (increment 5)

The native interpreter overlays share `NativeContext` for current-map,
named-map and all-map access. In headless mode it resolves the current map
and per-map `SelectionModel` through `NativeSelection`, and searches the
synchronized native `Campaign` and `Zone` objects. The desktop branch uses
the existing renderers. The MTScript token resolver, map lookup, selection
functions, token context switching and library-token/image-token lookup
retain their native name/GUID resolution and trust checks. The JavaScript
token APIs wrap the same native token objects and use the same selection
model. Named and all-map lookups retain the native ownership, visibility
and trusted-context checks applicable to each API. The map-only JS ID
lookup checks ownership on the resolved token before creating the wrapper.
The pinned call sites are `MapToolLineParser`, `FindTokenFunctions`,
`TokenSelectionFunctions`, `SwitchTokenFunction`, `MapFunctions`,
`FunctionUtil`, `TokenImage`, `JSAPITokens` and `JSAPIToken`.

`setCurrentMap` in the isolated headless context switches the existing
client-local map and restores its local selection. `selectTokens` without
arguments uses the native default player layer because no active desktop
layer exists. A resolver token can differ from the selected token. There
is no command-panel or global desktop impersonation in the isolated
runtime, and the corresponding lookup returns an empty result. Missing
maps and tokens produce empty lookups or explicit context errors according
to the entry point. Renderer-dependent visibility and range/area filtering
remain unsupported. Native map activation/readiness messages, map mutation
and full button dispatch remain outside the approved fixture operations.

The native `Campaign` methods and `MacroFunctions` retain the original
GM/campaign macro collections, native index allocation, property updates,
trust checks and removal logic. The headless branch omits graphical panel
resets and hotkey refreshes. The changes are to the isolated fixture's
local model and do not establish persistence or server synchronization.
Native macro ownership lookup searches the actual owning token, including
tokens on other maps. Native qualified macro calls continue to use the
interpreter's original argument and trust semantics. The socket-free
recording/failing transport still prevents all outbound commands.

`NativePresentation` collects structured observations at the synchronous
native JS and MTScript callback boundaries and the controlled sheet
registration call. Within a controlled scope, `NativePresentation.record`
adds callback phase, campaign generation, selection context and sequence.
Out-of-scope `presentation` events omit those fields. Native message/error dialogs,
local chat display and HTML frame/dialog/overlay requests are captured
without invoking Swing or JavaFX presentation. HTML captures retain the
container kind/name, native options, title, HTML5 flag, input option and
evaluated content. Resource-backed HTML is resolved only against the
authorized prepared add-on's scoped native store, retaining its original
URL, base URI and resolved text. This preserves URI access policy without
publishing scoped assets globally or loading an external resource. Native
chat audience filtering still runs, and server-directed chat still reaches
the recording/failing transport.
The native presentation boundaries are `MapTool.showMessage`,
`MapTool.addErrorMessage`, `MapTool.addServerMessage`,
`HTMLFrameFactory.show` and `MacroDialogFunctions.showURL`.

HTML capture marks an interaction pending for an input dialog, a `form`,
`script`, `a[href]` or `meta[http-equiv]` element, or an attribute whose name
starts with `on` (case-insensitive). Conservative static
detection supplies the original HTML for later inspection and
does not represent live DOM state, execution of browser-side JavaScript,
or a successful deferred callback. Synchronous `input()` and undefined
variable prompts use native parameter parsing before an explicit
unsupported-interaction failure, with the requested specifiers or variable
recorded. Empty input retains its native immediate success. Unsupported
desktop container queries, operations and browser callbacks fail explicitly.
Interpreter failures are recorded with their phase, exception type and
message, and the actual completion future retains the failure. Captured
errors, unsupported requests and unresolved interactions prevent execution
readiness even when the generating parser segment returned. The existing
staleness, partial-initialization and fresh-JVM rules still apply. No form
submission or suspended interpreter continuation is implemented.

The synthetic `NativeSemanticTests` fixtures run through the authorized
registration path rather than a new general macro entry point. The first
checkpoint (`d8d72c9`) passed all nine targeted scenario processes in the
owner's external PowerShell environment with the pinned Java runtime.
The extended suite additionally checks scoped HTML and unapproved-resource
rejection, native local chat and rejected outbound chat, resolver context
switching, token macro ownership and JS ownership with no trusted context.
The extended targeted suite passed all 11 isolated processes and the
integrated suite passed all 33 top-level processes, including the prior
registration and lifecycle coverage. The complete C# regression suite also
passed all 408 tests. Exact commands and validation results are recorded in
the milestone history.

### Implemented synthetic datastore completion (H1)

The pinned `DataFunctions` entry point `data.setData` and
`TokenPropertyFunctions.setLibProperty` now route the native write future through
`NativeExecution.completeScriptDataWrite`. The active synthetic callback is
identified by a thread-local scope during native JS and MTScript initialization.
The helper waits for completion inside that scope and preserves the native
asynchronous call outside it. Both entry points retain native lookup, trust,
and value conversion, with explicit rejection of `asset://` values in the
controlled scope before native retrieval. In the pinned `DataFunctions`,
`data.createNamespace` has a parser branch but is unregistered and remains
unavailable. Other datastore operations and general deferred callbacks are
outside this increment.

The helper checks eligibility around the write and retains the first failure,
including conversion and exceptional future completion causes. The interpreter
receives a `ParserException`. After a caught exception, unrelated callback
statements may still run. The retained failure prevents subsequent writes
through these two entry points, callback phase advancement and readiness.
Native rejection can follow a local change in
`DataStoreUpdateClientsProxy`, so a settled failure can leave partial effects.

The five-second wait starts only after the supplier returns its future.
Synchronous work in that supplier has no five-second bound. This includes an
inline `DataStoreUpdateClientsProxy` `thenApply` continuation waiting on
`toDto().get()`. The callback waits on the EDT, and event processing can stall.
Timeout or interruption preserves uncertainty, invalidates eligibility and
requires a fresh JVM. The underlying future can still settle and late effects
can remain. Late completion cannot restore readiness. The existing bounded
synthetic process boundary remains relevant for a non-returning callback.

The launcher action `TestDatastore` runs 12 isolated `NativeDatastoreTests`
scenarios, also included in the integrated `Test` action. The fixtures cover
native rejection, delayed settlement, failed conversion, unsupported assets,
missing namespace, caught script failures and helper sequencing and timeout.
The `js-caught-conversion` case isolates a caught write failure with zero
attempted transmissions. Both caught JavaScript cases seed the native bridge
resolver with `js.eval('0')` during MTScript execution. Wider JS-to-MTScript
resolver behavior remains unverified.
The positive sequencing fixture uses controlled helper futures within the
synthetic callback. Successful native datastore writes and server acknowledgement
remain unverified, and the socket-free fixture transport still rejects outbound
commands. Live framework registration and general execution remain deferred.

### Implemented controlled scenarios (increment 6A)

The owner accepted M1, H1 and M2 and authorized 6A for fixed synthetic,
socket-free scenarios only. `NativeExecution.Authorization` now binds an
explicit scope to the existing exact prepared library, reference, client,
campaign and generation. The default `ORDINARY_ONLY` scope requires a
synchronized native Boolean false `addon:` / `internal:needsInit` flag in
the normalized library namespace. The asynchronous preflight reads the
native datastore through `getDefaultDataStoreForRemoteUpdate` before registry
insertion. True, absent namespace, absent flag and non-Boolean values deny
the request without creating data or invoking callbacks. `SYNTHETIC_LIFECYCLE`
is explicitly requested by the existing lifecycle fixtures to exercise
native creation, first-init and flag-write paths against the rejecting
transport. An existing grant cannot change scope.

The ordinary preflight uses a five-second future timeout and resumes on the
EDT, rechecking the grant before registration. Native
`AddOnLibraryData.initializeControlled` and
`needsInitializationControlled` check lifecycle steps and flag type again
before callbacks. The ordinary scope denies namespace creation, flag
creation, first-init requirements and first-init phases. Native registry
insertion requires the coordinator's one-use registration window, and
callback entry requires a verified registration and the permitted phase.
These gates operate on local synchronized state and at asynchronous phase
boundaries. Native flag reads and subsequent actions are separate steps,
and concurrent state changes have no atomic exclusion guarantee.
The future timeout cannot bound synchronous retrieval or a blocked EDT.
No flags are overridden to force initialization.

The pinned `ExecFunction.sendExecFunction` and `MacroLinkFunction.sendExecLink`
scheduling overloads call `NativeDispatch.dispatch` after native argument
and recipient processing. Outside a controlled callback the native immediate
send and deferred EDT scheduling behavior is preserved. In a controlled
callback, each attempt captures the operation, originating phase, deferred
status and targets. It is pending before dispatch and the captured grant is
rechecked on the actual send. A valid send reaches the rejecting fixture
proxy, while expiration rejects before that proxy. Each observed attempt
blocks readiness even if the script returns. Deferred rejection is retained
without the earlier routine unhandled EDT exception in the controlled test.
This records native requests and rejections only. No peer invocation is
delivered or acknowledged, and arbitrary deferred callback completion is
still unverified.

`NativeControlledTests`, selected by the launcher through
`-Action TestControlled`, supervises `NativeControlledScenario` in separate
JVMs with individual data directories, stdout/stderr files and no GM password
environment variable. It runs ten scenario children and four supervisor
result-checking probes. At the 6A checkpoint, the integrated `-Action Test`
included this supervisor as one of 49 top-level processes. Nine normal
scenario checks cover ordinary success, four flag denials, change of the
flag after preflight, deferred self
and all requests, and expiration before deferred send. They have a 45-second
process deadline. The tenth child must report entry into a blocked native
callback before the supervisor allows the additional five-second wait.
The supervisor forces termination and verifies the child has exited.
A child-side 65-second halt is a secondary bound.

The supervisor distinguishes nonzero exits, invalid or missing success
evidence and timeouts. A zero exit and an exact matching dedicated result
file are required for an ordinary verified result. Four probes cover
premature failure, missing evidence, malformed evidence and valid success
evidence followed by a nonzero exit. The expected watchdog outcome is a
timeout after confirmed callback entry and without a completion result.
Callback effects remain uncertain after termination, which provides no
rollback guarantee. See the [6A validation](../CHANGELOG.md#native-runtime-increment-6a--controlled-synthetic-scenarios)
and [launcher settings](../src/MapTool.Headless.Java/README.md#build-and-test).

The existing failure, uncertainty and fresh-JVM rules continue to apply.
At the 6A checkpoint the supervisor was an offline fixture tool. The
ordinary adapter stayed passive, and subsequent stages required separate
authorization. The approved 6B.1 offline extension is described below.

### Offline connected-client harness (increment 6B.1)

`NativeConnectedHarness` supervises separate JVMs with isolated data
directories, process deadlines and completion evidence. The observer and
runner use `NativeConnectedFixtureClient` over the in-memory
`ScriptedConnection`. This exercises the native client startup, including
handshake handling, campaign receipt, roster and datastore readiness. Both
the native server-command guard and the raw-frame guard restrict outbound
traffic. Only the runner can request the fixed probe asset. Unexpected
identities, campaign replacement and unsupported traffic invalidate the
scenario.

`NativeProbeLibrary` generates a deterministic synthetic MTLib archive.
`NativeConnectedSession` uses the existing verified archive preparation,
requires the expected campaign, roster, advertisement and native Boolean
false first-init flag, and grants ordinary-only synthetic registration.
The fixed JavaScript callback registers a function whose result the
MTScript callback checks before defining a local alias. The runner checks
completion, registrations and the absence of dispatch and presentation
attempts. The probe tests local registration without shared writes.

`NativeServerSnapshot` samples synchronized native campaign and datastore
DTOs around EDT barriers and computes a deterministic SHA-256 fingerprint.
The harness compares observer and runner evidence from repeated synthetic
inputs, and the runner compares its own state before and after registration.
These comparisons detect observed client-model differences. They establish
neither atomic cross-model observation nor server persistence. The harness
used no real TCP connection or server, and the 6B.1 checkpoint had no live
launcher. The ordinary adapter remains passive. Its scope covered offline harness
implementation and tests only. See the
[offline test command](../src/MapTool.Headless.Java/README.md#build-and-test).

### Restricted live probe launcher (increment 6B.2A)

`NativeProbeExporter` writes the exact deterministic `NativeProbeLibrary`
archive to a fresh isolated data directory and reports its path, MapTool MD5
asset key and SHA-256. It takes no client arguments and uses no connection.
The pinned upstream sources describe what to expect during a future
separately authorized preparation.

- `model/library/addon/AddOnLibrary.java:597–631` sets the first-init flag
  false even when no dedicated first-init callback is defined.
- `model/library/addon/AddOnLibraryData.java:196–219` initializes the shared
  library datastore and maintains the first-init value.
- `model/library/LibraryManager.java:197–210` permits the hosting GM to
  advertise the registered add-on. `model/library/addon/AddOnLibraryImporter.java:199–212`
  retains the original archive bytes as an asset.

`NativeLiveLauncher` and `NativeProbeExporter` live in `src/test/java`.
The restricted launcher actions build into new directories and hash the
normalized UTF-8 inputs in overlay patch order against the pinned digest,
in addition to the original application JAR check. The same guarded
`NativeConnectedFixtureClient` and `NativeConnectedSession` from 6B.1
would connect over native TCP at `127.0.0.1`. Each phase would supervise one
fresh child JVM with isolated data, a 90-second session bound and forced
termination on failure or timeout. Only the child retrieves
`MAPTOOL_GM_PASSWORD`. The launcher suppresses child output and reports
bounded status and digest evidence.

The fixture validates incoming frames before native dispatch. It expects the
shared-password handshake, the exact roster and repeated self announcement
from `MapToolServer.installConnection`, one initial campaign and status
messages for known participants. Only the runner may receive its requested
asset. Each chunk must match the fixed bytes at its offset, and
`NativeLibraryAssets.verify` checks the assembled archive before import.
Peer execution, unsolicited transfers and campaign or datastore updates
permanently invalidate the run, including changes later reversed. The guard
monitors native receive activity through shutdown. Both observer sessions
check that the probe made no asset request or local registration.

An observation produces an attempt ID and a deterministic snapshot fingerprint.
The runner requires matching prior observation evidence and an explicit
ordinary-only argument. Its fixed synthetic probe may request only its
approved asset and tests native ordinary registration without shared writes.
Fresh verification requires matching observation and runner evidence and
observes the same fingerprint from a new observer connection. Exclusive
phase claims prevent replay within an attempt. Local evidence binds target,
fixed identities, archive and fingerprint. These are operator-controlled
records, with checksums for integrity and no independent authentication.
The native snapshot comparison remains observational, with no atomic
cross-model or concurrent-mutation guarantee.

The owner controls campaign preparation and authorization between phases.
Before each further phase, review the prior outcome and verify process exit
and TCP disconnection externally. Stop on a failed or uncertain outcome.
There is no automatic retry or restoration. 6B.2A covers offline implementation
and testing only. Preparation and observation are reserved for separately
authorized 6B.2B. A single runner and fresh post-observer are reserved for
separately authorized 6B.2C. No live validation was performed in 6B.2A.
See the [restricted launcher reference](../src/MapTool.Headless.Java/README.md#restricted-probe-launcher-increment-6b2a).

### Isolated native host and rehearsal boundary (6C.2)

The test-only host tooling stages only the exact `TestCampaign.cmpgn` or
`pf2eTestCampaign.cmpgn` fixture in a fresh temporary directory. Static
preflight validates the archive before startup. The host action runs an
isolated native process with an ephemeral loopback listener. The host overlay
rejects remote connections and peer delivery. The test uses no observer.
See the [native adapter instructions](../src/MapTool.Headless.Java/README.md#isolated-native-host-rehearsal-6c2).

The separate rehearsal starts from another disposable copy of the saved
PF2E fixture. There is no export of running host state. Authorization for
6C.2 A–D is limited to verified ordinary
startup, in-memory datastore behavior, buttons and UI callbacks. It excludes
first-init, gameplay, external or peer delivery, saving, personal servers and
6C.3.

**Native startup.** Windows PowerShell 5.1 and Java 21 reproduced the stock
XStream campaign reader with the applicable JVM options from pinned
`build.gradle`. Java ZipFS checks the writability of the application JAR in
`BuiltInLibraryManager.loadBuiltIns`, so each runtime uses a private copy
verified against the same JAR pin. The host overlay disables recovery,
autosave, backup, interactive input and remote dispatch. Java Preferences
use in-memory roots. An earlier basic run stopped because the initial check
required identical post-load and multiplayer digests. The originals were unchanged.

**Two construction paths.** `AppActions.CampaignLoader.done` sends the
campaign through `ServerMessageHandler` and `Campaign.fromDto` to the initial
personal server. `MapTool.startServer` and the `MapToolServer` constructor
each invoke `new Campaign(campaign)`. The copy constructor omits some
DTO fields, including macro index counters. `Zone(Zone, true)` preserves
primary token IDs but can assign new exposed-area GUIDs and invokes
`InitiativeList.setCurrent`, which can call `updateServer`. These effects
make a byte comparison across the transition a distinct question from
whether the server remains stable after startup.

**Offline construction comparison.** `HostCopyCheck` reads each archive on
a fresh copy, calls both construction paths in memory and compares the
resulting DTOs with tokens sorted by ID. Only its disconnected test client
counts and discards the exact zone-constructor `updateInitiative` calls.
On each input it recorded four such calls and zero other outbound attempts.
Both outputs preserved the source campaign ID, ordered zone IDs and per-zone
token IDs. The basic input produced 11 differing field paths, including
exposed-area IDs and prior movement. The PF2E input produced 37, including
521 token macro ID differences, state keys, fog, topology and macro index
counters. Three tokens had nonempty exposure histories. Desktop exposure
handling depends on context unavailable to this offline test.

These counts compare two native representations of the original fixtures.
The owner subsequently resaved both fixtures. The revised PF2E file
passed static admission with the same `ca.pz2e` 0.16.0 archive and native
Boolean false flag. Its offline comparison again showed 37 differing field
paths, including 521 token macro IDs. Nine tokens differed in the presence
of a movement path. The recorder discarded eight constructor-generated
initiative requests and recorded no other outbound attempts. The revised
basic file retained no add-ons or load callbacks. Its comparison produced
11 differing field paths, four missing movement paths, four discarded
constructor requests and no other outbound attempts. Static inspection
confirmed the saved paths before either comparison.

**Owner observations on the revised PF2E campaign.** After a save and reload,
the hosting GM retained both tested paths through server startup. A second
GM initially saw neither path and the player lacked the owned token's path.
After the owner moved that token, all three clients saw its new path. The
second GM disconnected and rejoined the same running server and still had
the path and Revert Last Move. No restart or cross-process persistence was
tested for that move.

**Native explanation.** The hosting client retains its loaded campaign.
`Token(Token)` copies current coordinates but omits the previous coordinates
and path. During play, `ZoneRenderer.commitMoveSelectionSet` sets the path
and calls `ServerCommandClientImpl.putToken`. `Token.toDto` and `Token.fromDto`
carry a present path. `ServerMessageHandler.putToken` updates the server's
campaign, which `MapToolServer.addRemoteConnection` sends to joining clients.
Treat a missing path as unavailable history.

**Fog and topology.** The detached client has no personal server and
individual fog is off. In `Zone(Zone, true)`, `exposeArea(Area, Token)`
therefore adds token history to the global area, which is subsequently
replaced by the source global area. The revised fixtures have one and
three nonempty token histories respectively. The desktop follows a
different path. `MapTool.stopServer` retains the personal server reference
until both copies in `MapTool.startServer` finish. The desktop check
requires preservation of the histories under the regenerated IDs.

There is a separate effect in both contexts. The zone constructor builds
a fresh metadata map by visiting current tokens. It does not iterate
unreferenced records. The revised basic save has one additional nonempty
history whose key matches no token in its zone. The PF2E save has four.
The offline copies omitted all five. The initial preservation check rejected
both transitions before any host was started. These counts do not establish
which tokens originally created the records. The owner approved omission
of only these records during the disposable startup transition, subject
to verification of the source mapping. No change to global fog or loss
of a current token's nonempty history is permitted on the desktop host.
`HostCopyTransition.verifiedOrphanOmission` checks the exact count and
an aggregate SHA-256 over sorted, length-prefixed zone IDs, history keys
and source area bytes. It verifies the original token associations and
the initial server's native representation before allowing these keys
to disappear. Empty histories remain equivalent to absent histories.

`Zone.fromDto` uses `Mapper.map(AreaDto)`. The intermediate
`ExtendedGeneralPath_Double` uses a float-backed `GeneralPath`, so this
round trip can change topology coordinates and segment counts. The
multiplayer constructor copies the native areas directly. Comparing two
reconstructed areas can introduce another rounding step. Hosted global fog
and topology must match the copy source exactly. A different initial
server representation must match the exact native round trip of that source.

**Separate multiplayer baseline.** The startup comparison reports differing
field paths and counts. It permits only reviewed native copy changes while
checking campaign and zone identity, zone order, token IDs and current
positions, initiative, datastore and counters. Once multiplayer hosting
settles, the host compares the final snapshot strictly against that baseline.
The startup allowances do not apply during the observation window.

**Resaved fixture results (6C.2B–C).** Both offline comparisons verified
the pinned omissions and the expected detached fog differences. Their
strict desktop history check remained false, as expected without a desktop.
The isolated basic host accepted the transition with 11 differing field
paths, including four omitted movement paths. Its campaign and datastore
digests and callback counts matched at readiness and after five seconds.
No callbacks completed and no deferred self-calls were blocked.

The first isolated PF2E host reached the transition comparison but stopped
before readiness. It reported 37 differing field paths, including nine
omitted movement paths. Only `campaign.zones[].exposed_area_meta.keys`
failed the semantic checks. That category covers token history contents,
key associations and verification of unreferenced records. The report
does not identify which condition failed or establish a visible fog change.
No PF2E observation window ran and no PF2E hosted baseline was accepted.
Both host processes exited, their listeners closed, source and copy hashes
matched, and disposable run directories were removed.

**Focused PF2E fog diagnostic (6C.2C).** The owner reported shared historical
exposure and character sight blocked by vision-blocking geometry on Drann
Quays. These are distinct from the per-token history check. The diagnostic
does not identify a specific map or token or verify a player's rendered view.

`HostCopyCheck.nativeFogUnion` replayed the two calls to
`ExposedAreaMetaData.addToExposedAreaHistory` made by the desktop copy path.
Each pass unions a native area into a fresh empty `Area`. The replay used
clones of the original areas to avoid another DTO round trip. One of three
referenced histories changed from 88 to 86 serialized path segments on
the first pass. The second pass produced the same bytes. Java
`Area.equals(Area)` found no change in filled region relative to the original
after either pass. The source campaign DTO remained unchanged.

On the one approved follow-up host, `HostCopyTransition.fogEvidence`
matched the offline source digest and both replay digests at their
respective stages. Each aggregate binds nonempty history bytes to the
zone and token IDs, excluding regenerated fog IDs. All three histories
remained associated, all three initial server representations matched the
native DTO round trip and the four approved unreferenced omissions verified.
Global exposure and topology checks passed. The strict source-byte check
rejected the one re-encoded history before readiness. At this diagnostic
checkpoint no exception was authorized. No observation window ran. The host exited,
the listener closed, both file hashes matched and run files were removed.

**PF2E startup correction (6C.2C).** The owner subsequently approved the
single observed re-encoding. The Java check and PowerShell launcher pin
the active-history digests of the source, initial server and hosted copy.
Java requires all three histories to remain associated, all initial
histories to match the native round trip, exactly one change from 88 to
86 segments and the separate verified omission of four unreferenced
histories. This rule is limited to the pinned PF2E startup transition.
Geometric equality alone never permits a new representation.

The offline comparison keeps the actual detached result intact.
`HostCopyCheck.projectedDesktopFog` separately maps the second native
union's nonempty histories onto the detached copy's regenerated keys
in a new in-memory DTO. It verifies the mapping and evaluates the same
Java transition policy. No projected state is sent to a host or saved.

On a fresh PF2E copy the detached result remained rejected and the
projection passed. The one authorized corrected host run reached readiness
with the same 37 field paths and counts as the diagnostic run. All three
active-history digests matched the reviewed stages. Two ordinary callbacks
completed and the guard blocked the single deferred `ca.pz2e.updateUI`
self-call before dispatch. After five seconds the final campaign and
datastore digests and callback counts matched the settled baseline.
The host exited, its listener closed, both file hashes matched and the
run directory was removed. This host-only result does not establish
connected headless initialization or verify a player's rendered view.

**Socket-free rehearsal on the earlier fixture.** `Pf2eRehearsal` reads the saved campaign via
`PackedFile.getContent`, loads the real passive datastore and verifies
the embedded `ca.pz2e` 0.16.0 archive. With the authentic Boolean flag false,
`NativeExecution` entered ordinary MTScript initialization. The first
`updateData` for `image_dict` was rejected by `NativeFixtureClient`.
The local value already differed from the saved value and matched the
rejected payload. The flag stayed false, both GM and campaign macro inventories
were unchanged and no peer dispatch occurred. This verifies the rejection
boundary. It does not establish completion or connected compatibility.

### Isolated PF2E passive observer (6C.3A–B)

The opt-in `Invoke-IsolatedPf2ePassive.ps1` pairs the pinned disposable
`pf2eTestCampaign.cmpgn` host with one native headless GM observer and requires
explicit owner approval for live validation. The 6C.2 host-only action and
its socket-free rehearsal retain their previous scope. The supervisor uses
the existing host preflight, startup transition and settled baseline checks,
with a separate fresh temporary root for each Java process.

`IsolatedHost` arms admission only after the supervisor verifies readiness
and exclusive ownership of the ephemeral IPv4 loopback listener. The native
host overlay gates authentication, admitted peer delivery and inbound server
commands. It permits only the single expected GM `sixc-observer`, its native
heartbeat and one request for the pinned PF2E archive. The host checks the
roster, admission and departure counts, the actual native campaign and game
data sent to the peer, and the final settled host snapshot. It continues to
block the deferred PF2E UI self-call. The `IsolatedNetworkGuard` permits the
observer's single synchronous native connection to the assigned port and
denies observer listeners and other socket access. Disposable credentials
travel through child standard input.

`IsolatedPf2eClient` runs the real native StageOne client startup against
that desktop host. Its `NativeConnectedFixtureClient.PassiveFixture` profile
checks the expected native GM identity, two-GM roster, campaign identity,
game data and `ca.pz2e` 0.16.0 archive reference. The native wire campaign
and game data digests must agree with the host's transfer. The guarded
transport admits the corresponding native asset header and chunks, checks
their complete digest, and uses `NativeLibraryAssets` passive preparation
to verify the received archive. The observer requires the native Boolean
false initialization flag, absence of registration and matching local
snapshots before preparation, after preparation and after the receiver exits.
It has no synthetic runner grant. This exercises a real native server and
client connection with a deliberately restricted test transport, beyond the
socket-free rehearsal and controlled synthetic library scenarios.

The supervisor monitors the owned TCP pair and ordered report events during
the bounded observation (default five seconds, range 1–15). The separate
startup, transfer and shutdown deadlines follow the established bounded
native lifecycle approach. It requires confirmed observer departure before
host shutdown and checks process exit, live TCP closure, unchanged source
and copy hashes and disposable stage cleanup. The Java Security Manager
guard remains test-only and cannot sandbox arbitrary native code. The passive
action leaves connected registration, callback execution and gameplay outside
its scope. Use the [launcher instructions](../src/MapTool.Headless.Java/README.md#isolated-pf2e-passive-observer-6c3ab)
for the approved fixture only.

The first 6C.3B passive attempt stopped before observer readiness. The
host passed its startup transition, settled baseline and listener ownership
checks. The observer reported `native-connect (rejected)`. This generic
failure category does not distinguish a local guard failure, socket setup
or native handshake startup. That attempt did not verify authentication
or campaign transfer. No headless registration or initialization ran. Both processes
exited, their live TCP endpoints closed, source and copy hashes matched
and the supervisor removed the disposable run files.

The authorized 6C.3B diagnostic repeat reproduced the same accepted host
transition and stopped at `socket-open` with a `SecurityException` in
`IsolatedNetworkGuard.checkConnect` (line 131 at the time). The numeric
loopback check had passed. The guard rejected the thread or port check,
which also rejects a call after the one-shot permission has been consumed.
The report preserves the first connection failure separately from cleanup
and omits exception text. It does not record the check count or which
operand failed. Process exit, TCP closure, file hashes and cleanup passed
again. Neither observer readiness nor headless initialization was reached.

Both attempts preceded the guard correction. The pinned `clientserver`
`SocketConnection.open` calls `new Socket(hostName, port)`, while
`java.net.Socket.connect` and the default `java.net.SocksSocketImpl.connect`
both check the destination. The corrected guard permits the nested checks
for one native connection to the assigned IPv4 loopback listener, then
closes client access. It does not authorize proxy-based or alternate
`Socket` construction paths, nor alternate socket factories.

Offline `IsolationTests` now include real JDK `Socket` constructor checks
with an irreversible restriction that throws at the second permission
check before any TCP connection is made. Only this offline constructor
test requires the reviewed Microsoft OpenJDK `21.0.13.1+2-LTS` build.

The single 6C.3B passive run after correction passed. The same reviewed
host transition was accepted. The observer confirmed the native two-GM
roster, matching campaign and game data, the complete pinned archive,
the false initialization flag and no headless registration. After five
seconds of observation and a verified departure, the host again had one
GM. Its final state, macro inventory and callback counts matched the
settled baseline. Both processes exited, TCP endpoints closed, source
and copy hashes matched and the supervisor removed both run directories.

### Offline PF2E ordinary initialization (6C.3C)

The [opt-in rehearsal](../src/MapTool.Headless.Java/README.md#offline-pf2e-ordinary-initialization-6c3c)
uses the saved PF2E fixture and a fresh socket-free `NativeFixtureClient`.
The 6C.2 default still rejects the first write. In the new mode,
`NativeExecution` checks the target before each ordinary MTScript write.
The fixture pairs it with exactly one native `updateData` notification,
which can arrive on a worker thread. The native store has already applied
the value. The fixture neither reapplies it nor transmits it.

`Pf2eEffects` checks 23 writes to 22 properties, including exact restoration
of `pz2e_enabledSources`. In this fixture `pz2e_enabledSources` and
`pz2e_publications` are JSON array text in native string values. The other
20 are JSON objects. This distinction follows
`MTScriptDataConversion.parseMTScriptString` and matters for typed comparisons.
The final datastore and campaign must preserve unrelated state and the
native Boolean false flag.

The pinned `MacroFunctions` and `Campaign.saveMacroButtonProperty` paths
change local GM and campaign panels. The rehearsal checks generated labels,
markers, indices and groups and preserves unrelated buttons. A reused button
can already have the expected contents. `NativeDispatch` records and withholds
the single deferred, argument-free `ca.pz2e.updateUI` self-call before
queueing. Local completion leaves `executionReady` false and establishes
neither server propagation nor UI completion.

The 6C.3C rehearsal completed on the pinned disposable save. All 23 native
writes were verified, the prior enabled sources were restored exactly,
50 GM buttons and one campaign button were reused and none were created.
The one expected self-call was withheld. No presentation observation or
rejected fixture command was recorded. The flag stayed false, the runtime
remained healthy and the source and copy hashes matched after shutdown.

### Connected PF2E ordinary initialization (6C.3D)

The initial isolated D build failed while applying the host
patch because of CRLF line endings. Converting the patch to LF resolved that
application check (`git apply --check` passed against the staged pinned
sources). A subsequent Windows PowerShell `Test-IsolatedCampaign.ps1` run
confirmed patch restoration, passed the helper checks and all 25 isolated
Java scenarios exited with code 0. The standard suite had passed earlier,
before the focused corrections described below.

The [opt-in ordinary launcher](../src/MapTool.Headless.Java/README.md#connected-pf2e-ordinary-initialization-6c3d)
reuses the isolated host and admits the native headless GM `sixc-runner`.
`NativeConnectedFixtureClient` pairs each approved local MTScript write
with its native `updateData` notification and permits only the resulting
exact wire frame. The supervisor grants ordinary execution once, after
verifying the pinned archive, native datastore, false initialization flag
and owned TCP pair against the settled hosted baseline.

In the pinned source, `ServerCommandClientImpl.updateData` constructs the
native `UpdateDataMsg` envelope. `ServerMessageHandler` forwards this message
through `sendToClients` excluding its sender. `ClientMessageHandler.handle(UpdateDataMsg)`
imports the value through `GameDataImporter` into the remote-update store.
The isolated host overlays guard the native server and desktop handler paths
and verify the native typed value after the stock importer completes. Each
of the 23 writes must be accepted by the server, delivered to the desktop
and confirmed by the importer in the same order.

`IsolatedPf2eWrites` requires exact encoded baseline values and the reviewed
write sequence for 22 distinct properties. Both `pz2e_enabledSources` frames
must equal the settled baseline value. The 19 static imports, including
the first enabled-source write, may occur in varying library enumeration
order, with `image_dict` first, then the static imports, followed by
`pz2e_glossary`, `pz2e_themes` and final restoration of enabled sources.
The normalized native datastore fingerprint sorts property enumeration while
preserving the native types, raw JSON and remaining fields.

The runner verifies reuse of 50 local GM and one local campaign button,
with no creation, and withholds the single deferred `ca.pz2e.updateUI` call
before queueing. After verified runner departure and TCP closure, the host
must settle to its original campaign and datastore baseline. The supervisor
then admits a fresh passive `sixc-observer` and verifies its campaign and
data wire payloads, normalized native imported datastore against the settled
host, stable local snapshots, archive, false flag and absence of registration
before final host comparison and shutdown. No general
execution authority is granted and `executionReady` stays false. Failures or
uncertain outcomes terminate the attempt without retry or restoration.

Three focused corrections followed source review.

- The D host and supervisor compare normalized native datastore snapshots
  across writes. In the pinned `MemoryDataStore`, `getProperties` returns
  `Set.copyOf(values.values())`, `setData` replaces property values and
  `toDto(type, namespace)` iterates the returned set. Its enumeration order
  is unspecified and may change across equivalent snapshots. The correction
  normalizes only the property enumeration order, preserving native typed
  values and raw JSON. Individual update frames remain exact, and the actual
  native handshake payload and receiver wire digests must agree for each
  transfer.
- The fresh passive verifier uses ordinary-observation mode to compare its
  normalized imported datastore against the settled host, alongside its
  native wire fingerprints and stable local model checks.
- On host failure, the supervisor preserves bounded, sanitized runner
  progress from already-flushed report records.

Independent read-only review after these corrections identified no material
blocker to the single owner-authorized connected attempt.

The attempt exited with code 1. The host transition was accepted for all 37
reviewed paths, and the runner's baseline, native datastore, archive,
native Boolean false flag and owned TCP pair were verified before the
supervisor sent `RUN`. The runner then reported `ordinary-initialization`
(`outbound`) failure with `nativeState STALE`, `nativeFinished true` and
`uncertain true`. Its retained progress recorded `armedWrites=1`,
`wireWrites=0`, `acceptedWrites=1` and `completedWrites=0`. The host
reported `observer departure failed` during the runner phase.

There is no confirmed ordinary completion or fresh observer verification.
The cause and actual effects are unknown. In particular, possible JSON
object key enumeration differences in `image_dict` remain an unverified
risk. The reported counters establish neither the cause of the failure nor
the authoritative outcome of the attempted write. The exact-frame
requirement remains in effect.

All owned Java processes exited and TCP endpoints closed. The source and
disposable campaign file hashes matched and temporary run files were
removed. No retry or restoration was attempted. The single authorization
was consumed. The instrumented investigation below does not revise that result.

### Drann Quays pursuit readiness

The [staged compatibility assessment](NATIVE-FRAMEWORK-COMPATIBILITY.md#drann-quays-compatibility-extension-mvp-2h10a)
retains MapTool 1.18.9. Two bounded read-only sandbox visits used the native
console with temporary passive diagnostics, the identified GM and no
other peers. The 0.16.0 archive matched all 228 saved script sources,
including 171 JavaScript files. The framework remained unregistered.
The GM session reported a 50-pixel square grid, five units per cell,
One-Two-One costs, shared night fog and automatic movement exposure.
The client could reveal for the owned PC but not for unowned NPCs.
The [stock host comparison](NATIVE-FRAMEWORK-COMPATIBILITY.md#stock-host-comparison)
found two startup frame mismatches. The sandbox received no initialization
or gameplay commands.

**Startup.** The [frame qualification](../src/MapTool.Headless.Java/Invoke-PursuitFrameEligibility.ps1)
transfers the first socket-free process's settled native datastore directly
to a fresh process. Each runs ordinary initialization with the typed false
flag, validates registration, and checks all 23 encoded frames against
the 22 distinct settled values. The proof preserves raw JSON, including
member order. Matching content alone does not qualify. The supervisor
compares the two reports, requires the same final native datastore and
binds the digest to both the host and the writer before execution.
Reports retain counters, typed property names and fingerprints.

The one authorized instrumented run passed. The launcher performed a
new two-process proof and admitted the writer only after verifying the
host transition, archive identity, roster, flag, data and TCP ownership.
Server receipt, desktop handling and native importer replacement each
reached 23/23. The runner verified registration, 50 reused GM buttons,
one reused campaign button and one withheld UI call. After it left, a
new passive observer confirmed the settled native baseline without
registering the framework. The final model and file hashes matched,
all owned processes and TCP endpoints closed, and temporary roots were
removed. The attempt is spent. It involved no connected gameplay.

**Gameplay.** The [isolated rehearsal](../src/MapTool.Headless.Java/README.md#isolated-pursuit-rehearsal-mvp-2h)
retains the registered JavaScript context through ten movement decisions
and ten native initiative advances. The fixture chooses a native path
toward the current target, stops at an affordable unoccupied cell, and
checks an alternative step if a double-cost diagonal would leave movement
unused. It applies the same topology to the 40-unit pursuer. The PC goes
five cells east and then five north. The remaining pursuers have a
25-unit budget. These choices stay in the fixture.

The [turn checks](../src/MapTool.Headless.Java/src/isolatedRehearsal/java/Pf2eTurns.java)
require the reviewed five actors with no holds, active conditions or effects.
Each incoming actor's three counters reset to 3 actions, 1 reaction and
0 attacks this round. Each NPC turn includes six state writes on that NPC.
On PC turns the six state changes apply to each of the library token and
the other copy listed in its `pcTokens` on two additional maps. The
Drann Quays PC receives the counters. No link is repaired. The eight NPC
turns and two PC turns therefore produce 102 typed deltas, including
equal-value writes. Each turn checks the reviewed NOTGM and GM message
in that order, plus local GM filtering. Only the reviewed self UI request
is withheld during startup. There is no peer delivery or desktop claim.

The [native command capture](../src/MapTool.Headless.Java/src/isolatedRehearsal/java/Pf2eGameplayEncoder.java)
uses an unstarted client with no functioning transport. It checks the
same command encoders as the desktop client. The 148 expected envelopes
cover ten moved tokens with history, ten initiative lists, 102 deltas,
six fog messages and 20 chat messages. They exclude drag previews and
desktop pointer notifications. The [state receiver](../src/MapTool.Headless.Java/src/isolatedRehearsal/java/Pf2eGameplayReceiver.java)
replays the 122 token and initiative frames on three detached maps.
Checks compare the complete projected map after each operation. The
native initiative list can resolve via the global client, so the decoded
list is explicitly bound to its detached zone after checking that lookup.
The packed case also exposed a native wire distinction. In 1.18.9
`Token.fromDto` (3063–3065) materializes absent notes, GM notes and
GM name as empty strings. `Token.toDto` (3198–3208) emits the wrappers.
The wire check admits exactly that one-way conversion. The resulting
token must still match the receiver's own prior token plus the movement
and path. The test preserves all unrelated fields.

The separate [fog receiver](../src/MapTool.Headless.Java/src/isolatedRehearsal/java/Pf2eFogReceiver.java)
tests the two PC moves when the actor starts from a campaign DTO. It
applies the last-path exposure, metadata replacement and final exposure
to the packed model in native order. A saved token-key and exposure-key
history share one object before transfer. A DTO copy can separate them.
Only the addressed entry may be replaced. Compare each native import
with the receiving model's own expected state. Exact agreement with the
sender's geometry is a separate measurement. Moving a token back does
not undo fog or other framework effects.

On both PC moves the exact global paths and addressed history paths
differed between sender and receiver. Both independent global projections
and both history wire checks passed. In the global controls, changing just
the starting representation or just the decoded operands also broke raw
equality on both moves. The pinned `Mapper` encodes double coordinates
but reconstructs them through the float-backed path in
`ExtendedGeneralPath_Double` before rebuilding the AWT area. Each check
therefore uses the exact native operations appropriate to that side.
The tests grant no geometric tolerance and establish no visual equivalence.
The largest native movement-mask input had 7,212 segments. The offline
work checks measured 7,554 output segments, 4,138,712 edge-box comparisons
and 664 potential overlaps. Production geometry limits are unchanged.

**Stock host boundary.** The [linked MCP trial](NATIVE-MUTATION-ASSESSMENT.md#linked-synthetic-registration-and-writes-mvp-2h10)
uses a generated library and a separately observed host. On stock 1.18.9,
`ServerMessageHandler` relays datastore updates and `ClientMessageHandler`
imports them locally. A peer can observe a reserialized message. A fresh
handshake can verify final values. Neither observation proves every
same-value import or the order of intermediate application. Map readback
is separate and cannot establish datastore import. Production still
requires a vanilla campaign for writes. No framework action can be
approved using that attestation.

### Remaining questions

- Passive built-in and library-token tracking without load callbacks is
  established by Increment 1. Broader built-in stat-sheet initialization,
  uncached asset-valued data and renderer-dependent needs remain unverified.
- Which Graal API bindings initialize successfully without GUI services,
  whether top-level PF2E JS script evaluations have additional side effects,
  and which semantic renderer adapters are needed by current registrations.
- Which additional scoped resource consumers are required by broader framework
  execution, beyond the validated AssetDataValue conversions and synthetic callbacks.
- How to detect and report general nested/deferred callback completion and
  maintain responsive event processing when a script blocks, beyond the bounded
  synthetic process and recorded rejected commands.
- Whether native GM/campaign macro model changes require explicit
  synchronization to other clients in an authorized scenario, and how to
  prevent concurrent modification of shared library data.
- How to handle native first-init races, runtime replacement, peer
  execution and automatic legacy events safely under the eventual execution
  authorization policy. No policy for accepting these has been approved.
- Whether an already initialized PF2E campaign can support a separately
  approved registration-only lifecycle without losing framework semantics.

The specification originated in a documentation-only investigation.
Completed passive runtime and controlled synthetic registration increments are
recorded above and in the changelog. See the 6C.2 and 6C.3D sections for the
isolated test boundaries. The original conditional scope
for real PF2E initialization requires a verified
exact archive, disposable target campaign, explicitly permitted effects and
recipients, baseline and authoritative post-state comparisons, independent
GM contexts, owner-authorized cleanup and a stop on unexpected or uncertain
outcomes. A false first-init flag alone does not establish read-only
ordinary initialization. Skipping callbacks or altering flags cannot establish
framework compatibility.

Source references: [pinned native Java source root](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool),
the classes and methods identified above, [pinned protocol schemas](../third_party/maptool/1.18.9/proto),
[headless source](../src/MapTool.Headless.Java), and the verified local
PF2E MTLib 0.16.0 archive entries identified above.
