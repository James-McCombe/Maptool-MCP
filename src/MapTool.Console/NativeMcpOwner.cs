// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using ModelContextProtocol.Protocol;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private static async Task<int> RunOwnerConsoleAsync(string[] args)
    {
        bool runtimeEvents = args.Length == 3 && args[2] == "--runtime-events";
        if (!OperatingSystem.IsWindows() || (args.Length != 2 && !runtimeEvents) || args[0] != "--runtime-owner" ||
            !OwnerControllerConnection.IsLocalName(args[1]))
        {
            Console.Error.WriteLine("Use --mcp --runtime-owner <local-pipe-name> [--runtime-events] on Windows, without connected-mode options.");
            return 2;
        }

        var log = NativeLifecycleLog.Create();
        using var sessionEnded = new CancellationTokenSource();
        ConsoleCancelEventHandler handler = (_, e) => { e.Cancel = true; sessionEnded.Cancel(); };
        Console.CancelKeyPress += handler;
        try
        {
            using var owner = await OwnerControllerConnection.ConnectAsync(args[1], log, "mcp", sessionEnded.Token);
            using var closeOnCancellation = sessionEnded.Token.Register(owner.Dispose);
            log.Write("mcp_owner_attached", new { owner.SessionId, owner.JavaPid });
            try
            {
                if (runtimeEvents)
                {
                    using var deadline = CancellationTokenSource.CreateLinkedTokenSource(sessionEnded.Token);
                    deadline.CancelAfter(TimeSpan.FromSeconds(10));
                    await owner.SubscribeAsync(deadline.Token);
                }
                var options = CreateServerOptions((call, token) => CallAsync(null, call, token, owner),
                    mutationEnabled: false, connectionControls: false, ownerMode: true, runtimeEvents: runtimeEvents);
                await RunStdioSessionAsync(Console.OpenStandardInput(), Console.OpenStandardOutput(), options,
                    sessionEnded, log, runtimeEvents ? owner : null);
                return 0;
            }
            finally
            {
                owner.Dispose();
                log.Write("mcp_owner_detached", new { owner.SessionId, owner.JavaPid });
            }
        }
        catch (OperationCanceledException) when (sessionEnded.IsCancellationRequested) { return 0; }
        catch (OwnerControllerAttachmentDeniedException)
        {
            Console.Error.WriteLine("attachment_denied");
            return 1;
        }
        catch (OwnerControllerBusyException)
        {
            Console.Error.WriteLine("runtime_busy");
            return 1;
        }
        catch (Exception)
        {
            Console.Error.WriteLine("MCP runtime owner session failed.");
            return 1;
        }
        finally { Console.CancelKeyPress -= handler; }
    }

    private static bool IsOwnerTool(string? name) => name is "get_status" or "list_maps" or "list_tokens" or
        "create_campaign" or "get_campaign_info" or "prepare_library" or "register_prepared_library" or "list_prepared_libraries" or "runtime_snapshot";

    private static IList<Tool> SelectTools(bool ownerMode, Tool[] tools, bool runtimeEvents)
    {
        if (!ownerMode) return tools;
        return [
            DescribeTool("get_status", "Session | Status",
                "Read Java application readiness, the PID and the attached controller session ID.", NoArguments),
            ..tools.Where(tool => tool.Name != "get_status" && IsOwnerTool(tool.Name)),
            DescribeConnectionTool("create_campaign", "Create the initial in-memory campaign in the owner application.", false),
            DescribeTool("get_campaign_info", "Session | Campaign", "Read the current in-memory campaign identity.", NoArguments),
            DescribeTool("list_prepared_libraries", "Session | Libraries", "Read preparation and registration state.", NoArguments),
            DescribeOwnerLibraryTool("prepare_library", "Prepare a library already authorized by the runtime launcher.", false),
            DescribeOwnerLibraryTool("register_prepared_library", "Register the exact prepared library authorized by the runtime launcher.", true),
            ..(runtimeEvents ? new[] { DescribeTool("runtime_snapshot", "Session | Runtime snapshot",
                "Read current state after a notification gap. Retry after settlement if runtime_busy.", NoArguments) } : [])
        ];
    }

    private static string[] OwnerLibraryFields(bool registration) => registration
        ? ["campaignId", "namespace", "version", "sha256", "assetKey"]
        : ["campaignId", "namespace", "version", "sha256"];

    private static Tool DescribeOwnerLibraryTool(string operation, string description, bool registration)
    {
        var fields = OwnerLibraryFields(registration);
        return new Tool
        {
            Name = operation,
            Description = description,
            InputSchema = JsonSerializer.SerializeToElement(new
            {
                type = "object",
                properties = fields.ToDictionary(field => field, _ => new { type = "string", minLength = 1 }),
                required = fields,
                additionalProperties = false
            }),
            Annotations = new ToolAnnotations { ReadOnlyHint = false, OpenWorldHint = false, IdempotentHint = false }
        };
    }

    private static CallToolResult OwnerRequestError(string? code) => code switch
    {
        "permission_denied" => NativeDiscoveryError("permission_denied", "This controller has observe permission."),
        "runtime_busy" => NativeDiscoveryError("runtime_busy", "A previously submitted operation is still pending."),
        "state_unavailable" => NativeDiscoveryError("state_unavailable", "The requested campaign state is unavailable."),
        "operation_not_allowed" => NativeDiscoveryError("operation_not_allowed", "The runtime owner does not permit this operation."),
        "library_not_authorized" => NativeDiscoveryError("library_not_authorized", "The runtime launcher did not authorize this library identity."),
        "library_not_prepared" => NativeDiscoveryError("library_not_prepared", "The matching library has not been prepared."),
        "registration_uncertain" => NativeDiscoveryError("registration_uncertain", "Native registration cleanup remains uncertain."),
        "preparation_failed" => NativeDiscoveryError("preparation_failed", "Native library preparation failed."),
        "registration_failed" => NativeDiscoveryError("registration_failed", "Native library registration failed."),
        _ => NativeDiscoveryError("native_request_rejected", "The runtime rejected the request.")
    };
}
