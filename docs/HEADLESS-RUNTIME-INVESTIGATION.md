# Milestone 7.2b — Headless execution runtime and native interactions

Status: source and application-bytecode investigation for owner review.
The implementation and live proof of concept require a subsequent approval.
This extends [Phase A and the native context investigation](PROTOCOL.md#native-headless-execution-context-investigation)
and applies the [approved architecture](ARCHITECTURE.md#native-client-functionality-preservation).

## Recommendation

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
coupled to those containers. Strict display-free startup, complete framework
initialization and dynamic HTML interactions remain unproven.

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
The application JAR contains Java 21 class files (major 65); the default
shell Java is 11. Use a compatible runtime in a future experiment.
No successful display-free initialization has been demonstrated.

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
ignored build directory and compiled against the original JAR. The overlay
contains seven native classes, with regular application paths preserved.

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

All other native runtime classes come directly from the existing JAR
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

The proof intentionally does not initialize framework registration,
asset loading, game data, renderer-backed map context, SelectionModel,
or macro execution. Framework imports and campaign load events can run
scripts, so those remain deferred until explicitly approved. The native
selection model is available in the JAR but requires the later map-context
adaptation. Campaign-changing events outside initial synchronization
cause a diagnostic and terminate the Stage 1 process. Peer macro messages
are never executed in this mode. Campaign identity and tokens are verified
at initial snapshot time. Ongoing full native synchronization is Stage 2
work. No GUI owner observation of the live session was performed.

Recommended Stage 2: extract the native non-rendering map lifecycle and
selection context, preserve serialized event ordering, and adapt campaign
event handling while guarding script callbacks. Validate isolated map and
selection readback before enabling any explicitly authorized macro.


## Milestone 7.2d — Persistent native adapter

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

The C# console launched the distinct MCP-Stage1-Java GM against the
development server. It received connection, campaign and ready events,
then successfully requested status, runtime information, campaign metadata,
one map and all five token summaries. The campaign was pf2eTestCampaign.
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

Source inspection of pinned 1.18.9 confirmed the following native paths.
All supported headless model operations and IPC state queries run on the
EDT. Receive order matters for replacements, deletions and subsequent
partial updates.

| Native message(s) | Native processing and headless behavior |
| --- | --- |
| SetCampaignMsg | ClientMessageHandler calls MapTool.setCampaign; headless uses MapToolClient.setCampaign(Campaign.fromDto). Complete campaign replacement. Server installs roster before sending initial campaign. |
| PutZoneMsg, RemoveZoneMsg | Campaign.putZone/removeZone update the GUID-indexed model. PutZone completely replaces an existing map, including tokens and initiative. No renderer is created. |
| RenameZoneMsg, ChangeZoneDisplayNameMsg, SetZoneVisibilityMsg, SetZoneGridSizeMsg, SetZoneHasFowMsg, SetVisionTypeMsg, SetBoardMsg | Native Zone setters modify existing map state. Rename and display alias are distinct. |
| EnforceZoneMsg, EnforceZoneViewMsg, RestoreZoneViewMsg | GUI renderer navigation and view state. Enforced map is reported as a view request; player map changes use UpdatePlayerStatusMsg and native Player fields. Independent local selection/current renderer is deferred. |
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
The adapter switched to the alternate map and back, selected Goblin Pyro,
selected Goblin Chef and Goblin Commando together, and cleared selection.
Follow-up IPC queries confirmed membership at each step. Six selection events
and one heartbeat were observed, campaign queries succeeded, and native status
reported connected with zero windows. The owner confirmed that the human GM's
map and selection remained unchanged throughout the test. Live campaign
mutations were outside this test; incremental event synchronization remains
covered by the existing native Java regression scenarios.
