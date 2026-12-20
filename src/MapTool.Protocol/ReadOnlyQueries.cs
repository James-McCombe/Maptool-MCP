// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;

namespace MapTool.Protocol;

public sealed record MapSummary(string Id, string Name);
public sealed record TokenSummary(string Id, string Name, int X, int Y);
public sealed record CachedTokenInspectionResult(MapSummary Map, IReadOnlyList<TokenDto> Tokens, IReadOnlyList<string> MissingTokenIds);
