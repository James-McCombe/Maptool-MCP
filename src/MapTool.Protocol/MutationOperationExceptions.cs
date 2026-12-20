// SPDX-License-Identifier: AGPL-3.0-or-later
namespace MapTool.Protocol;

/// <summary>The mutation target failed validation before any mutation was sent.</summary>
public sealed class MutationTargetValidationException : InvalidOperationException
{
    internal MutationTargetValidationException(string message) : base(message) { }
}

/// <summary>An authoritative initiative refresh failed before mutation transmission.</summary>
public sealed class InitiativeRefreshException : IOException
{
    internal InitiativeRefreshException(Exception inner)
        : base("The authoritative initiative refresh failed before mutation transmission.", inner) { }
}

/// <summary>An authoritative initiative refresh exceeded its bounded deadline before transmission.</summary>
public sealed class InitiativeRefreshTimeoutException : TimeoutException
{
    internal InitiativeRefreshTimeoutException(TimeSpan timeout)
        : base($"Timed out waiting for authoritative initiative state after {timeout}.") { }
}

/// <summary>A persistent token mutation may have been sent without confirmed authoritative results.</summary>
public sealed class TokenMutationUncertainException : IOException
{
    internal TokenMutationUncertainException(Exception inner, InitiativeMutationTransmission transmission)
        : base("Token mutation outcome is uncertain. Reconcile authoritative state before retrying.", inner)
    {
        CompletedWrites = transmission.CompletedWrites;
        WriteInProgress = transmission.WriteInProgress;
    }

    /// <summary>Number of mutation frames fully written locally, without server acknowledgement.</summary>
    public int CompletedWrites { get; }

    /// <summary>Number of mutation frames planned for the operation.</summary>
    public int PlannedWrites => 1;

    /// <summary>Whether the delivery of an additional mutation frame is uncertain.</summary>
    public bool WriteInProgress { get; }
}

/// <summary>A persistent mutation failed before its first frame started writing.</summary>
public sealed class MutationTransmissionFailedException : IOException
{
    internal MutationTransmissionFailedException(Exception inner)
        : base("Mutation failed before transmission. No mutation frame was sent.", inner) { }
}
