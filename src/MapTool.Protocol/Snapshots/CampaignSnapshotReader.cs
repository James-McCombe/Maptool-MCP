// SPDX-License-Identifier: AGPL-3.0-or-later
using Google.Protobuf;
using Maptool;
using MapTool.Protocol.Transport;

namespace MapTool.Protocol.Snapshots;

/// <summary>Reads the initial campaign message while skipping only expected session traffic.</summary>
public sealed class CampaignSnapshotReader(MapToolFrameStream frames, Action<string>? diagnostic = null)
{
    public async Task<CampaignDto> ReceiveAsync(CancellationToken cancellationToken = default)
    {
        while (true)
        {
            var message = await ReadMessageAsync(frames, cancellationToken);

            switch (message.MessageTypeCase)
            {
                case Message.MessageTypeOneofCase.SetCampaignMsg:
                    diagnostic?.Invoke("SetCampaignMsg received.");
                    return message.SetCampaignMsg.Campaign;

                case Message.MessageTypeOneofCase.HeartbeatMsg:
                    diagnostic?.Invoke("Heartbeat received while awaiting the campaign snapshot.");
                    break;

                case Message.MessageTypeOneofCase.PlayerConnectedMsg:
                    diagnostic?.Invoke("PlayerConnectedMsg received while awaiting the campaign snapshot.");
                    break;

                case Message.MessageTypeOneofCase.PlayerDisconnectedMsg:
                    diagnostic?.Invoke("PlayerDisconnectedMsg received while awaiting the campaign snapshot.");
                    break;

                case Message.MessageTypeOneofCase.MessageMsg:
                    diagnostic?.Invoke("MessageMsg received while awaiting the campaign snapshot.");
                    break;

                default:
                    throw new InvalidDataException(
                        $"Received unexpected {message.MessageTypeCase} before the campaign snapshot.");
            }
        }
    }

    internal static async Task<Message> ReadMessageAsync(MapToolFrameStream frames, CancellationToken cancellationToken)
    {
        var bytes = await frames.ReadAsync(cancellationToken);
        try { return Message.Parser.ParseFrom(bytes); }
        catch (InvalidProtocolBufferException)
        {
            throw new InvalidDataException("The server sent an invalid application message.");
        }
    }
}
