// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol;

/// <summary>The token coordinates shown to the owner before a move command is sent.</summary>
public sealed record TokenMoveConfirmation(string MapId, string TokenId, string TokenName,
    int CurrentX, int CurrentY, int RequestedX, int RequestedY);

/// <summary>The authoritative result of a targeted map refresh after a move attempt.</summary>
public sealed record TokenMoveResult(CampaignStateCache Cache, TokenMoveConfirmation Request,
    int? ServerX, int? ServerY, bool Confirmed, bool Cancelled, bool CommandSent);

/// <summary>Builds MapTool's persistent, absolute token coordinate update.</summary>
public static class TokenMovementCommand
{
    public static Message Create(string mapId, string tokenId, int x, int y)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(mapId);
        ArgumentException.ThrowIfNullOrWhiteSpace(tokenId);
        return new Message
        {
            UpdateTokenPropertyMsg = new UpdateTokenPropertyMsg
            {
                ZoneGuid = mapId,
                TokenGuid = tokenId,
                Property = TokenUpdateDto.SetXy,
                Values =
                {
                    new TokenPropertyValueDto { IntValue = x },
                    new TokenPropertyValueDto { IntValue = y }
                }
            }
        };
    }
}
