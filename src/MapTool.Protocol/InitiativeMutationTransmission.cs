// SPDX-License-Identifier: AGPL-3.0-or-later
using Google.Protobuf;
using Maptool;
using MapTool.Protocol.Transport;

namespace MapTool.Protocol;

/// <summary>Cancellation interrupted an initiative mutation whose delivery or application is uncertain.</summary>
public sealed class InitiativeMutationInterruptedException : OperationCanceledException
{
    internal InitiativeMutationInterruptedException(int completedWrites, bool writeInProgress, OperationCanceledException inner)
        : base("Initiative mutation interrupted. Campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.",
            inner, inner.CancellationToken)
    {
        CompletedWrites = completedWrites;
        WriteInProgress = writeInProgress;
    }

    /// <summary>Number of mutation frames fully written locally, without server acknowledgement.</summary>
    public int CompletedWrites { get; }

    /// <summary>Whether another mutation frame's delivery is uncertain.</summary>
    public bool WriteInProgress { get; }
}

// Tracks only mutation writes, not refresh requests or authentication traffic.
internal sealed class InitiativeMutationTransmission
{
    public int CompletedWrites { get; private set; }
    public bool WriteInProgress { get; private set; }
    public bool MayHaveTransmitted => CompletedWrites > 0 || WriteInProgress;

    // Persistent operations classify failures at the request boundary; standalone
    // initiative operations retain their existing cancellation exception.
    internal async Task WriteFrameAsync(MapToolFrameStream frames, Message message, CancellationToken token)
    {
        var payload = message.ToByteArray();
        token.ThrowIfCancellationRequested();
        await frames.WriteAsync(payload, token, () => WriteInProgress = true);
        CompletedWrites++;
        WriteInProgress = false;
    }

    public async Task WriteAsync(MapToolFrameStream frames, Message message, CancellationToken token)
    {
        try
        {
            await WriteFrameAsync(frames, message, token);
        }
        catch (OperationCanceledException e) when (WriteInProgress)
        {
            throw new InitiativeMutationInterruptedException(CompletedWrites, WriteInProgress, e);
        }
    }
}
