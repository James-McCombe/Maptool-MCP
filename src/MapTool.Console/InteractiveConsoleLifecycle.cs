// SPDX-License-Identifier: AGPL-3.0-or-later
using MapTool.Protocol;

namespace MapTool.ConsoleApp;

public static class InteractiveConsoleLifecycle
{
    public static async Task<int> RunAsync(PersistentMapToolSession session,
        Func<CancellationToken, Task<string?>> readLine,
        Func<string, CancellationToken, Task<int?>> execute,
        Action<string> reportError, CancellationToken cancellation)
    {
        Exception? failure = null;
        try
        {
            while (session.IsActive)
            {
                using var inputCancellation = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                var input = readLine(inputCancellation.Token);
                if (await Task.WhenAny(input, session.Completion) == session.Completion)
                {
                    inputCancellation.Cancel();
                    try { await input; }
                    catch (OperationCanceledException) when (inputCancellation.IsCancellationRequested) { }
                    await session.Completion;
                    break;
                }

                var line = await input;
                if (line is null) break;
                if (!session.IsActive) break;
                try
                {
                    var result = await execute(line, cancellation);
                    if (result.HasValue) return result.Value;
                }
                catch (Exception error) when (session.IsActive && IsRecoverable(error))
                {
                    reportError(error is ArgumentOutOfRangeException { ParamName: "entryIndex" }
                        ? "The requested initiative entry index is outside the initiative list."
                        : error.Message);
                }
            }
            cancellation.ThrowIfCancellationRequested();
            return 0;
        }
        catch (Exception error)
        {
            failure = error;
            throw;
        }
        finally
        {
            await session.DisposeAsync();
            // Preserve operation-specific failures, including mutation uncertainty.
            // If cancellation arose from a remote failure, report that terminal failure.
            try { await session.Completion; }
            catch when (failure is not null and not OperationCanceledException) { }
        }
    }

    private static bool IsRecoverable(Exception error) =>
        error is MutationTargetValidationException ||
        error is ArgumentException { ParamName: "mapId" or "tokenId" or "entryIndex" or "tokenIds" or "text" or "scope" or "index" };
}
