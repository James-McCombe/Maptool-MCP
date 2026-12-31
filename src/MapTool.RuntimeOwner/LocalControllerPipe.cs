// SPDX-License-Identifier: AGPL-3.0-or-later
using System.ComponentModel;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Security.AccessControl;
using System.Security.Principal;
using Microsoft.Win32.SafeHandles;

[SupportedOSPlatform("windows")]
internal static class LocalControllerPipe
{
    internal static NamedPipeServerStream Create(string name, uint instances, bool first)
    {
        using var identity = WindowsIdentity.GetCurrent();
        var sid = identity.User ?? throw new InvalidOperationException("The owner has no Windows user SID.");
        var descriptor = new RawSecurityDescriptor($"D:P(A;;GA;;;{sid.Value})");
        var binary = new byte[descriptor.BinaryLength];
        descriptor.GetBinaryForm(binary, 0);
        var memory = Marshal.AllocHGlobal(binary.Length);
        try
        {
            Marshal.Copy(binary, 0, memory, binary.Length);
            var security = new SecurityAttributes
            {
                Length = Marshal.SizeOf<SecurityAttributes>(),
                Descriptor = memory
            };
            const uint duplex = 3, overlapped = 0x40000000, firstInstance = 0x00080000;
            const uint rejectRemoteClients = 8;
            var handle = CreateNamedPipe($@"\\.\pipe\{name}", duplex | overlapped | (first ? firstInstance : 0),
                rejectRemoteClients, instances, 4096, 4096, 0, ref security);
            if (handle.IsInvalid)
            {
                var error = Marshal.GetLastPInvokeError();
                handle.Dispose();
                throw new Win32Exception(error);
            }
            try { return new NamedPipeServerStream(PipeDirection.InOut, true, false, handle); }
            catch { handle.Dispose(); throw; }
        }
        finally { Marshal.FreeHGlobal(memory); }
    }

    internal static void ResetAbandonedConnection(NamedPipeServerStream pipe)
    {
        // A client can connect and close before the server calls ConnectNamedPipe.
        // Reset the kernel instance without changing the managed waiting state.
        if (!DisconnectNamedPipe(pipe.SafePipeHandle))
        {
            int error = Marshal.GetLastPInvokeError();
            const int pipeNotConnected = 233;
            if (error != pipeNotConnected) throw new Win32Exception(error);
        }
    }

    [DllImport("kernel32.dll", ExactSpelling = true, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DisconnectNamedPipe(SafePipeHandle pipe);

    [StructLayout(LayoutKind.Sequential)]
    private struct SecurityAttributes
    {
        internal int Length;
        internal nint Descriptor;
        internal int InheritHandle;
    }

    [DllImport("kernel32.dll", EntryPoint = "CreateNamedPipeW", CharSet = CharSet.Unicode, SetLastError = true,
        ExactSpelling = true)]
    private static extern SafePipeHandle CreateNamedPipe(string name, uint openMode, uint pipeMode,
        uint maxInstances, uint outputBuffer, uint inputBuffer, uint defaultTimeout, ref SecurityAttributes security);
}
