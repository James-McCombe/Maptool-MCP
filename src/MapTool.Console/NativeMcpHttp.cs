// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net;
using System.Security.Cryptography;
using System.Text;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Hosting;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using ModelContextProtocol.AspNetCore;
using ModelContextProtocol.Protocol;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    internal const string HttpTokenVariable = "MAPTOOL_MCP_HTTP_TOKEN";

    internal static async Task<int> RunHttpConsoleAsync(string[] args)
    {
        // The HTTP port is distinct from the native MapTool target port.
        if (args.Length < 2 || args[0] != "--listen-port" ||
            !int.TryParse(args[1], out int port) || port is < 1 or > 65535 ||
            !TryReadMcpLaunchOptions(args[2..], out var target, out int nativeTimeout, out var campaign, out _, out _) ||
            campaign is not null)
        {
            Console.Error.WriteLine("Use --mcp-http --listen-port <port> followed by read-only MCP target options.");
            return 2;
        }
        string? token = Environment.GetEnvironmentVariable(HttpTokenVariable);
        if (token is null || token.Length != 64 || !token.All(Uri.IsHexDigit))
        {
            Console.Error.WriteLine("Set MAPTOOL_MCP_HTTP_TOKEN to 32 random bytes encoded as 64 hexadecimal characters.");
            return 2;
        }

        string? inheritedPassword = Environment.GetEnvironmentVariable(NativeHostCredential.Variable);
        // Keep both secrets outside ASP.NET configuration and future process inheritance.
        Environment.SetEnvironmentVariable(HttpTokenVariable, null);
        Environment.SetEnvironmentVariable(NativeHostCredential.Variable, null);

        try
        {
            using var credential = new NativeHostCredential(inheritedPassword);
            inheritedPassword = null;
            await using var host = CreateHttpHost(port, token, (log, hostCredential) =>
            {
                var start = NativeConsole.CreateStartInfo(target, out _, enableMcpObserver: true, credential: hostCredential)
                    ?? throw new InvalidOperationException("Native runtime unavailable.");
                return NativeConsole.StartMcpAdapter(start, hostCredential!, log);
            }, new NativeCredentialInput(credential,
                NativeOwnerPrompt.IsAvailable, NativeCredentialPrompt.RequestAsync, TimeSpan.FromMinutes(2)),
                TimeSpan.FromSeconds(nativeTimeout + 60));
            token = null;
            await host.App.StartAsync();
            Console.Error.WriteLine($"MapTool MCP HTTP listening at http://127.0.0.1:{port}/mcp. Press Ctrl+C to stop.");
            var stopping = host.App.Lifetime.ApplicationStopping;
            var shutdown = host.App.WaitForShutdownAsync();
            try
            {
                await host.RunOwnerCommandAsync("connect", stopping);
                if (!Console.IsInputRedirected)
                {
                    Console.Error.WriteLine("GM commands: connect, disconnect, exit. Check readiness with get_status.");
                    while (!stopping.IsCancellationRequested)
                    {
                        var command = await Task.Run(Console.ReadLine).WaitAsync(stopping);
                        if (command is null or "exit")
                        {
                            host.App.Lifetime.StopApplication();
                            break;
                        }
                        if (command is "connect" or "disconnect")
                        {
                            var result = await host.RunOwnerCommandAsync(command, stopping);
                            Console.Error.WriteLine(result.IsError == true
                                ? "GM connection command unavailable."
                                : "GM connection command accepted. Check get_status for the outcome.");
                        }
                    }
                }
            }
            catch (OperationCanceledException) when (stopping.IsCancellationRequested) { }
            finally
            {
                host.App.Lifetime.StopApplication();
                await shutdown;
            }
            return 0;
        }
        catch (Exception)
        {
            Console.Error.WriteLine("MCP HTTP host failed.");
            return 1;
        }
    }

    internal sealed class HttpHost : IAsyncDisposable
    {
        private readonly CancellationTokenSource lifetime;
        private readonly CancellationTokenRegistration stopping;
        private readonly NativeHostCredential? credential;

        internal HttpHost(WebApplication app, CancellationTokenSource lifetime,
            Func<CallToolRequestParams?, CancellationToken, ValueTask<CallToolResult>> call,
            Func<Task> close, NativeHostCredential? credential)
        {
            App = app;
            this.lifetime = lifetime;
            this.credential = credential;
            ownerCall = call;
            closeConnections = close;
            stopping = app.Lifetime.ApplicationStopping.Register(lifetime.Cancel);
        }

        private readonly Func<CallToolRequestParams?, CancellationToken, ValueTask<CallToolResult>> ownerCall;
        private readonly Func<Task> closeConnections;
        internal WebApplication App { get; }

        internal ValueTask<CallToolResult> RunOwnerCommandAsync(string command, CancellationToken cancellationToken) =>
            ownerCall(new CallToolRequestParams { Name = command switch
            {
                "connect" => "connect_maptool",
                "disconnect" => "disconnect_maptool",
                _ => throw new ArgumentOutOfRangeException(nameof(command))
            } }, cancellationToken);

        public async ValueTask DisposeAsync()
        {
            try
            {
                lifetime.Cancel();
                await closeConnections();
            }
            finally
            {
                stopping.Dispose();
                credential?.Dispose();
                lifetime.Dispose();
                await App.DisposeAsync();
            }
        }
    }

    internal static HttpHost CreateHttpHost(int port, string token,
        Func<NativeLifecycleLog, NativeHostCredential?, NativeAdapterProcess> startAdapter,
        NativeCredentialInput? credential = null, TimeSpan? readinessTimeout = null)
    {
        var expected = SHA256.HashData(Encoding.UTF8.GetBytes("Bearer " + token));
        var builder = WebApplication.CreateSlimBuilder();
        builder.Configuration.Sources.Clear();
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(options =>
        {
            options.AddServerHeader = false;
            options.Listen(IPAddress.Loopback, port);
        });

        var lifetime = new CancellationTokenSource();
        var log = NativeLifecycleLog.Create();
        var connections = new McpConnections(() => startAdapter(log, credential?.Credential),
            null, readinessTimeout ?? TimeSpan.FromMinutes(2), lifetime.Token, log.HostSessionId, credential,
            startOnRead: false);
        var shared = CreateServerOptions(connections.CallAsync, mutationEnabled: false, connectionControls: false);
        builder.Services.AddMcpServer().WithHttpTransport(options =>
        {
            options.SessionMode = HttpServerSessionMode.Stateful;
#pragma warning disable MCP9004
            options.EnableLegacySse = false;
#pragma warning restore MCP9004
            // Bound the pinned SDK's initialize-era stateful sessions.
#pragma warning disable MCP9006
            options.IdleTimeout = TimeSpan.FromMinutes(5);
            options.MaxIdleSessionCount = 16;
#pragma warning restore MCP9006
            options.ConfigureSessionOptions = (_, serverOptions, _) =>
            {
                serverOptions.ServerInfo = shared.ServerInfo;
                serverOptions.ServerInstructions = shared.ServerInstructions;
                serverOptions.Capabilities = shared.Capabilities;
                serverOptions.Handlers = shared.Handlers;
                return Task.CompletedTask;
            };
        });

        var app = builder.Build();
        // Run before SDK routing for every method, including stream GET and session DELETE.
        app.Use(async (context, next) =>
        {
            var request = context.Request;
            if (!string.Equals(request.Host.Value, $"127.0.0.1:{context.Connection.LocalPort}", StringComparison.Ordinal) ||
                request.Headers.ContainsKey("Origin"))
            {
                context.Response.StatusCode = StatusCodes.Status403Forbidden;
                return;
            }
            if (request.Headers.Authorization.Count != 1 ||
                !CryptographicOperations.FixedTimeEquals(expected,
                    SHA256.HashData(Encoding.UTF8.GetBytes(request.Headers.Authorization.ToString()))))
            {
                context.Response.StatusCode = StatusCodes.Status401Unauthorized;
                context.Response.Headers.WWWAuthenticate = "Bearer";
                return;
            }
            await next(context);
        });
        app.MapMcp("/mcp");
        return new HttpHost(app, lifetime, connections.CallAsync, connections.CloseAsync, credential?.Credential);
    }
}
