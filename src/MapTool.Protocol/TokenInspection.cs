// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol;

/// <summary>Requested tokens from the first matching map response and the reconciled operation cache.</summary>
public sealed record TokenInspectionResult(CampaignStateCache Cache, ZoneDto? Map,
    IReadOnlyList<TokenDto> Tokens, IReadOnlyList<string> MissingTokenIds);
