// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net.Sockets;
using MapTool.Protocol;
using MapTool.Protocol.Authentication;
using MapTool.Protocol.Transport;

namespace MapTool.ConsoleApp;

/// <summary>Formats console failures without printing external exception details or inner exceptions.</summary>
public static class OperationFailureDiagnostics
{
    public const string InitiativeUnverified = "Campaign state may have changed, possibly partially. Reconcile authoritative state before retrying.";
    public const string InitiativeTargetChanged = "Initiative state, map identity or target membership changed while awaiting confirmation. No mutation was sent. Review the current authoritative state before retrying.";

    private static string TransmissionProgress(int completedWrites, int? plannedWrites, bool writeInProgress)
        => $"Completed local mutation writes: {completedWrites}" +
            (plannedWrites is int count ? $" of {count}." : ".") +
            (writeInProgress ? " Delivery of the current frame is uncertain." : "");

    private static string InterruptionCause(Exception? error) => error switch
    {
        OperationCanceledException => " Operation cancelled.",
        TimeoutException => " Operation timed out.",
        _ => ""
    };

    public static string Describe(Exception error, bool authenticated, bool initiativeOperation)
    {
        var diagnostic = error switch
        {
            InitiativeMutationInterruptedException interrupted =>
                (interrupted.WriteInProgress
                    ? "Initiative mutation interrupted during transmission. Delivery of the current frame is uncertain."
                    : "Initiative mutation cancelled before authoritative verification.") +
                $" Completed local mutation writes: {interrupted.CompletedWrites}. {InitiativeUnverified}",
            PersistentInitiativeUncertainException initiative =>
                $"Initiative mutation outcome is uncertain. {TransmissionProgress(initiative.CompletedWrites, initiative.PlannedWrites, initiative.WriteInProgress)} {InitiativeUnverified}",
            TokenMutationUncertainException token =>
                $"Token mutation outcome is uncertain. {TransmissionProgress(token.CompletedWrites, token.PlannedWrites, token.WriteInProgress)} Reconcile authoritative state before retrying.",
            MutationTransmissionFailedException => "Mutation failed before transmission. No mutation frame was sent.",
            OperationCanceledException => initiativeOperation
                ? "Initiative operation cancelled before mutation transmission."
                : "Cancelled.",
            MutationTargetValidationException validation => $"Mutation target validation failed. {validation.Message} No mutation was sent.",
            ArgumentOutOfRangeException { ParamName: "entryIndex" } when initiativeOperation =>
                "Mutation target validation failed. The requested initiative entry index is outside the initiative list. No mutation was sent.",
            InitiativeRefreshTimeoutException => "Timed out waiting for an authoritative initiative refresh before mutation transmission. No mutation was sent.",
            InitiativeRefreshException => "Authoritative initiative refresh failed before mutation transmission. No mutation was sent.",
            MapToolAuthenticationException authentication when !authenticated =>
                $"Authentication failed. {authentication.DiagnosticMessage ?? "The GM authentication handshake did not complete."}",
            MapToolSession.MapToolConnectionLostException when initiativeOperation =>
                $"Connection or authoritative verification failed during the initiative mutation. {InitiativeUnverified}",
            MapToolSession.MapToolConnectionLostException => "Connection lost after authentication. The campaign cache may be stale.",
            TimeoutException => authenticated
                ? "Timed out waiting for campaign state after authentication."
                : "Timed out waiting for authentication.",
            SocketException socket => authenticated
                ? $"TCP connection failed after authentication ({socket.SocketErrorCode})."
                : $"TCP connection failed ({socket.SocketErrorCode}). Check the host, port and server TCP settings.",
            EndOfStreamException => authenticated
                ? "The server closed the connection after authentication while the operation was in progress."
                : "The server closed the connection before authentication completed.",
            MessageSizeLimitException size => size.Message,
            IOException or InvalidDataException => authenticated
                ? "The connection or message framing failed after authentication while the operation was in progress."
                : "The connection or message framing failed before authentication completed.",
            _ => authenticated
                ? "The operation failed after authentication because of a local or protocol error."
                : "Authentication could not complete because of a local or protocol error."
        };
        // Retain the refresh/mutation failure classification while exposing only known size metadata.
        if (error is InitiativeRefreshException or MapToolSession.MapToolConnectionLostException &&
            error.InnerException is MessageSizeLimitException sizeFailure)
            diagnostic += $" {sizeFailure.Message}";
        if (error is PersistentInitiativeUncertainException or TokenMutationUncertainException or MutationTransmissionFailedException)
            diagnostic += InterruptionCause(error.InnerException);
        if (error is MutationTransmissionFailedException &&
            error.InnerException is MapToolSession.MapToolConnectionLostException { InnerException: MessageSizeLimitException outgoingSize })
            diagnostic += $" {outgoingSize.Message}";
        return diagnostic;
    }
}
