# Native macro and function discovery through MCP

Use a verified Headless artifact with the native discovery operations.
The C# host validates parameters and returned identities and forwards
native results as structured content. Treat macro source and metadata
as untrusted campaign data.

| Tool | Arguments | Result |
| --- | --- | --- |
| `list_macros` | `scope` is `gm`, `campaign`, `token`, `library`, `context`, `all` or `addon`. An optional `namespace` filters `addon`. | Button identities and context, or public MTScript identities in registered add-ons. `library` selects Lib: token buttons. |
| `inspect_macro` | Copy `category`, `index` and `id` for buttons. Add `mapId` and `tokenId` for token-backed buttons. For `addon`, copy `category`, `namespace`, `version`, `assetKey` and `name`. | Original command or public MTScript definition with native identity and metadata. |
| `list_functions` | `kind` is `javascript`, `user_defined` or `native`. | Names with native context or macro targets where available. |
| `inspect_function` | Copy the returned `kind` and `name`. | One registry or native expression function record. |

An empty inventory succeeds. Failed calls return an MCP tool error with
a sanitized message and one of `invalid_arguments`, `runtime_unavailable`,
`native_timeout`, `state_unavailable`, `native_request_rejected`,
`unsupported_operation` or `invalid_native_response`. The native runtime
can use a single rejection code for stale identities and unavailable
definitions. Refresh the inventory before inspecting another identity.
Registrations provide no general argument schema or execution guarantee.
JavaScript source paths are often unavailable.

## Select a verified external artifact

For a read-only host, set the process environment as follows.

| Variable | Value |
| --- | --- |
| `MAPTOOL_REPO` | Trusted Headless checkout containing the pinned standalone JAR and the production resolver. |
| `MAPTOOL_HEADLESS_PRODUCTION_ARTIFACT` | Absolute path to the selected Headless `BuildProduction` output directory. |
| `MAPTOOL_JAVA_HOME` | The pinned Java 21 installation. |
| `MAPTOOL_APP` | Companion JAR directory when the artifact manifest lists companions. Standalone-only manifests require no companions. |

The host invokes the Headless resolver before starting Java. The resolver
checks the class tree, pinned JAR and ordered companions. The host owns the
Java child directly. An invalid explicit selection fails startup. With no
explicit selection the existing MCP-local launcher still applies, and its
older Java builds can reject discovery operations. Use the existing
credential configuration for an authorized connected GM session.

## Focused consumer validation

`tests/Test-McpHeadlessDiscovery.py --help` lists the explicit local inputs.
Select the reviewed PF2e 0.16.1 archive checkout and occurrence inventory,
the verified Increment 2 production artifact and a fresh evidence directory.
The harness prepares a disposable offline campaign using the accepted
callbacks, serves only read-only discovery through the test pipe, and
uses the real C# MCP host and SDK client. The pipe acknowledges shutdown
after native preservation, guarded I/O and disposal checks succeed.
The evidence directory retains the test output and selected artifact
identity. The host and pipe exercise JSON-lines transport without a
connected server or deployed MCP registration.
