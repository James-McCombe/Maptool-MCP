// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol;

public sealed record TokenPropertyConfirmation(string MapId, string TokenId, string TokenName,
    string PropertyName, bool CurrentValueExists, string? CurrentRawValue, string RequestedRawValue);

public sealed record TokenPropertyResult(CampaignStateCache Cache, TokenPropertyConfirmation Request,
    bool Confirmed, bool Cancelled, bool CommandSent, bool ServerValueExists, string? ServerRawValue);

/// <summary>Builds MapTool's game-agnostic setProperty token update.</summary>
public static class TokenPropertyCommand
{
    public static Message Create(string mapId, string tokenId, string propertyName, string propertyValue)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        ArgumentException.ThrowIfNullOrWhiteSpace(propertyName);
        ArgumentNullException.ThrowIfNull(propertyValue);
        return new Message
        {
            UpdateTokenPropertyMsg = new UpdateTokenPropertyMsg
            {
                ZoneGuid = mapId,
                TokenGuid = tokenId,
                Property = TokenUpdateDto.SetProperty,
                Values =
                {
                    new TokenPropertyValueDto { StringValue = propertyName },
                    new TokenPropertyValueDto { StringValue = propertyValue }
                }
            }
        };
    }
}
