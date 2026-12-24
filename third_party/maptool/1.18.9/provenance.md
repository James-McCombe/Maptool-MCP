# MapTool 1.18.9 protocol provenance

- Official repository: https://github.com/RPTools/maptool
- Pinned commit: `0016acbddd8958a588caa0c8faaee862420251e9`
- Commit source root: https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9
- Retrieved: 2026-12-18, directly from official GitHub HTTPS endpoints.
- Upstream source path for the seven schemas: `src/main/proto/`.
- `proto/*.proto` are unmodified byte-for-byte copies. Their SHA-256 hashes are
  recorded in `schema-sha256.json`.
- Every schema was also compared byte-for-byte against the supplied
  `MapTool-1.18.9.jar`; all seven matched.
- Supplied JAR SHA-256:
  `23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9`.
- `LICENSE` is an unmodified copy of the root upstream GNU Affero GPL v3 license.
  Inspected upstream Java headers specify version 3 or, at the recipient's option,
  any later version. This implementation is licensed AGPL-3.0-or-later.

Copyright belongs to the RPTools.net development team and the respective upstream
contributors. Preserve this notice and the upstream license with these files.
The schemas have no separate per-file license headers in this pinned revision;
they are retained under the repository license rather than presumed permissive.

The original C# implementation and standalone Java test fixture generator derive
protocol behavior from these upstream sources at the pinned commit:

- `clientserver/src/main/java/net/rptools/clientserver/simple/connection/AbstractConnection.java`:
  Zstandard compression, four-byte big-endian framing.
- `src/main/java/net/rptools/maptool/server/ClientHandshake.java`:
  initial identity message, challenge iteration, response and success processing.
- `src/main/java/net/rptools/maptool/server/HandshakeChallenge.java`:
  challenge plaintext structure and Java string reversal behavior.
- `src/main/java/net/rptools/maptool/util/cipher/CipherUtil.java`:
  password derivation, AES-GCM parameters, public-key encoding and fingerprint.
- `src/main/java/net/rptools/lib/MD5Key.java`: lowercase hexadecimal fingerprint.
- `src/main/java/net/rptools/maptool/server/ServerHandshake.java` and
  `src/main/java/net/rptools/maptool/model/player/DefaultPlayerDatabase.java`:
  standard role-password authentication and server-assigned GM role.

Generated C# protobuf classes are build artifacts under `obj/`; the vendored
upstream schemas remain the source of truth. The original C# protocol client,
available through `--legacy-protocol`, requires no MapTool Java sources or
executables. The default console uses the [native Java adapter](../../../src/MapTool.Headless.Java/README.md).

## Isolated native pathfinding patch

The 22 December 2026 proof and connected read-only preview adapt these sources
at the pinned revision above. The stock JAR classes and repository walker
sources remain unchanged. [PathPreviewBuild.ps1](../../../src/MapTool.Headless.Java/PathPreviewBuild.ps1)
hashes the normalized original sources, checks patch applicability, applies the
patch and verifies that it can be reversed. It then
generates `PreviewAbstractAStarWalker` and `PreviewAStarSquareEuclideanWalker`
by renaming the patched classes and their references. The launchers also verify
the pinned JAR.

- `src/main/java/net/rptools/maptool/client/walker/astar/AbstractAStarWalker.java`
- `src/main/java/net/rptools/maptool/client/walker/astar/AStarSquareEuclideanWalker.java`

The sources carry AGPL-3.0-or-later headers and copyright belongs to the
RPTools.net development team and the respective contributors. The
[isolated walker patch](../../../src/MapTool.Headless.Java/src/isolatedPathfinding/walker.patch)
preserves the original notices and records this project's modifications for
explicit detached GM inputs, isolated native topology and terrain preparation,
bounded adaptive search and explicit result status. The patch also exposes the
same native neighbor evaluation for a standalone bounded outward search.
The `PathPreview`, `PreviewMasks` and `PathReachability` helpers and synthetic
fixtures are project sources.

The standalone launcher, regular client and rehearsal client share source
preparation using the original 1.18.9 JAR and pinned sources. The ordinary
host build is unchanged. No upstream source file or stock JAR is replaced.
The adaptations retain the original notices and AGPL-3.0-or-later terms.
See [NOTICE](../../../NOTICE)
and [the native pathfinding record](../../../docs/NATIVE-PATHFINDING.md) for
the contract and limitations.
