# SPDX-License-Identifier: AGPL-3.0-or-later
"""Optional fixture regeneration with Python 3.14+; not required to run .NET tests."""
from compression import zstd
from pathlib import Path
import json

payload = ("Independent Zstandard interoperability fixture: MapTool 🎲 é\n" * 100).encode("utf-8")
compressor = zstd.ZstdCompressor()
compressed = compressor.compress(payload) + compressor.flush()
fixture = {"PayloadHex": payload.hex(), "CompressedHex": compressed.hex()}
Path(__file__).with_name("zstandard-python.json").write_text(
    json.dumps(fixture, indent=2) + "\n", encoding="utf-8"
)
