// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;

namespace MapTool.Protocol.Snapshots;

/// <summary>Complete incoming message and the result of applying it to the cache.</summary>
public sealed record CampaignObservation(Message Message, string Description, bool Warning,
    bool Unchanged, IReadOnlyList<ObservedProperty> Properties);

/// <summary>Raw property values. Null represents absence from the native string map.</summary>
public sealed record ObservedProperty(string Name, string? Before, string? After, string? PreviousName = null);
