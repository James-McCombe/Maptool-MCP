// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Globalization;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using Maptool;

namespace MapTool.ConsoleApp;

/// <summary>Local Windows owner approval, independent of the MCP transport and its streams.</summary>
internal static class NativeOwnerPrompt
{
    private const string Title = "MapTool MCP - local owner approval";
    private const string Warning = "Approval attests a controlled vanilla single-writer campaign. " +
        "Native campaign callbacks and movement fog effects are bypassed.";
    private const ushort PreviewId = 100;
    private const ushort ApproveId = 101;
    private const ushort DenyId = 102;
    private static int activePrompt;

    internal static bool IsAvailable()
    {
        if (!OperatingSystem.IsWindows() || !Environment.UserInteractive) return false;
        try
        {
            // The application's interactive Windows session must be connected and active.
            if (!WTSQuerySessionInformationW(0, uint.MaxValue, 8, out var state, out var length)) return false;
            try
            {
                if (state == 0 || length < sizeof(int) || Marshal.ReadInt32(state) != 0) return false;
            }
            finally { WTSFreeMemory(state); }

            // A locked desktop, or an application associated with a different desktop, is ineligible.
            var inputDesktop = OpenInputDesktop(0, false, 1); // DESKTOP_READOBJECTS
            if (inputDesktop == 0) return false;
            try
            {
                var threadDesktop = GetThreadDesktop(GetCurrentThreadId());
                var inputName = DesktopName(inputDesktop);
                return inputName is not null && inputName == DesktopName(threadDesktop);
            }
            finally { CloseDesktop(inputDesktop); }
        }
        catch (Exception)
        {
            // Owner approval unavailable. Never substitute an MCP-provided answer or console stdin.
            return false;
        }
    }

    private static string? DesktopName(nint desktop)
    {
        if (desktop == 0) return null;
        var name = new StringBuilder(256);
        return GetUserObjectInformationW(desktop, 2, name, name.Capacity * sizeof(char), out _)
            ? name.ToString() : null;
    }

    internal static Task<bool> RequestAsync(NativeMutationProposal proposal, CancellationToken cancellationToken) =>
        Task.Run(() =>
        {
            if (Interlocked.CompareExchange(ref activePrompt, 1, 0) != 0) return false;
            try { return Request(proposal, cancellationToken, IsAvailable, ShowDialog, TimeProvider.System); }
            finally { Interlocked.Exchange(ref activePrompt, 0); }
        });

    // Internal test seam only. The production entry point above constructs the trusted dialog itself.
    internal static bool Request(NativeMutationProposal proposal, CancellationToken cancellationToken,
        Func<bool> isAvailable, Func<string, Func<bool>, bool> showDialog, TimeProvider clock)
    {
        try
        {
            bool CanApprove() => !cancellationToken.IsCancellationRequested &&
                clock.GetUtcNow().ToUnixTimeMilliseconds() < proposal.ExpiresAtEpochMillis && isAvailable();

            var now = clock.GetUtcNow().ToUnixTimeMilliseconds();
            if (proposal.ExpiresAtEpochMillis <= now || proposal.ExpiresAtEpochMillis - now > 120_000 || !CanApprove())
                return false;
            var preview = CreateText(proposal);
            return CanApprove() && showDialog(preview, CanApprove) && CanApprove();
        }
        catch (Exception)
        {
            // A malformed preview, missing interactive desktop or dialog failure grants no approval.
            return false;
        }
    }

    internal static string CreateText(NativeMutationProposal proposal)
    {
        var scope = proposal.Scope;
        var preview = NativeMutationBridge.CreatePreview(proposal);
        var text = new StringBuilder();
        var before = preview.GetProperty("before");
        var after = preview.GetProperty("after");
        switch (proposal.Operation)
        {
            case "advance_initiative":
                text.AppendLine("Operation: Advance initiative once");
                text.AppendLine($"Before: {InitiativeState(before)}");
                text.AppendLine($"After:  {InitiativeState(after)}");
                text.AppendLine($"Entry count: {preview.GetProperty("entryCount").GetInt32()}");
                break;
            case "move_token":
                text.AppendLine("Operation: Move one token");
                text.AppendLine($"Origin:      {Position(before)}");
                text.AppendLine($"Destination: {Position(after)}");
                text.AppendLine($"Route step count: {preview.GetProperty("stepCount").GetInt32()}");
                break;
            default:
                throw new InvalidOperationException("Unsupported owner approval operation.");
        }
        text.AppendLine();
        text.AppendLine($"Campaign: {Quote(scope.CampaignId)} (generation {scope.CampaignGeneration})");
        text.AppendLine($"Map: {Quote(scope.MapId)}");
        text.AppendLine($"GM: {Quote(scope.PlayerName)}");
        text.AppendLine($"Target: {Quote(proposal.Target)}");
        text.AppendLine($"Proposal: {proposal.Id:D}");
        text.AppendLine($"Session: {proposal.SessionId:D}");
        text.AppendLine($"Expires: {DateTimeOffset.FromUnixTimeMilliseconds(proposal.ExpiresAtEpochMillis).ToString("yyyy-MM-dd HH:mm:ss.fff 'UTC'", CultureInfo.InvariantCulture)}");
        text.AppendLine();
        text.AppendLine(Warning);
        text.AppendLine("A full native update can overwrite concurrent changes. Verification follows the send.");
        text.AppendLine("Approve once authorizes the exact proposed change only. Close or Deny rejects it.");
        if (proposal.Operation == "move_token")
        {
            // The bridge has already validated the complete native DTOs. Show every path point
            // locally without expanding the compact route summary returned through MCP.
            var route = TokenDto.Parser.ParseFrom(proposal.Proposed).LastPath;
            var grid = proposal.Grid ?? throw new InvalidOperationException("Missing movement grid.");
            text.AppendLine();
            text.AppendLine($"Grid cell size: {grid.Size} pixels, offset ({grid.OffsetX}, {grid.OffsetY})");
            text.AppendLine($"Route SHA-256: {Quote(preview.GetProperty("routeSha256").GetString())}");
            text.AppendLine($"Complete ordered route ({route.Cells.Count} cells):");
            foreach (var row in route.Cells.Chunk(6))
                text.AppendLine(string.Join(", ", row.Select(point => $"({point.X}, {point.Y})")));
        }
        return text.ToString();
    }

    // Quote and escape all identifiers, including control characters, bidi controls and line breaks.
    private static string Quote(string? value)
    {
        if (value?.Length > 128) throw new InvalidOperationException("Owner preview identifier exceeds limit.");
        return JsonSerializer.Serialize(value);
    }

    private static string InitiativeState(JsonElement state) =>
        $"round {state.GetProperty("round").GetInt32()}, index {state.GetProperty("index").GetInt32()}, " +
        $"active token {Quote(state.GetProperty("tokenId").GetString())}";

    private static string Cell(JsonElement cell) =>
        $"({cell.GetProperty("cellX").GetInt32()}, {cell.GetProperty("cellY").GetInt32()})";

    private static string Position(JsonElement state) =>
        $"pixel ({state.GetProperty("x").GetInt32()}, {state.GetProperty("y").GetInt32()}), cell {Cell(state)}";

    private static bool ShowDialog(string preview, Func<bool> canApprove)
    {
        var template = DialogTemplate();
        var pointer = Marshal.AllocHGlobal(template.Length);
        try
        {
            Marshal.Copy(template, 0, pointer, template.Length);
            // The dialog procedure handles only this explicitly created dialog. No hooks or other
            // windows are involved. The dialog-local timer closes it even when it has lost focus.
            nint DialogProcedure(nint dialog, uint message, nuint wParam, nint lParam)
            {
                try
                {
                    switch (message)
                    {
                        case 0x0110: // WM_INITDIALOG
                            if (!canApprove() || !SetDlgItemTextW(dialog, PreviewId, preview) ||
                                SetTimer(dialog, 1, 200, 0) == 0)
                            {
                                EndDialog(dialog, 0);
                                return 1;
                            }
                            var denyButton = GetDlgItem(dialog, DenyId);
                            if (denyButton == 0)
                            {
                                EndDialog(dialog, 0);
                                return 1;
                            }
                            SetFocus(denyButton);
                            return 0;
                        case 0x0111: // WM_COMMAND
                            var command = (ushort)(wParam & 0xffff);
                            if (command == ApproveId && lParam != 0 &&
                                lParam == GetDlgItem(dialog, ApproveId) && (wParam >> 16) == 0)
                            {
                                EndDialog(dialog, canApprove() ? 1 : 0);
                                return 1;
                            }
                            if (command is DenyId or 2) // IDCANCEL, including Escape
                            {
                                EndDialog(dialog, 0);
                                return 1;
                            }
                            break;
                        case 0x0113: // WM_TIMER
                            if (wParam == 1 && !canApprove()) EndDialog(dialog, 0);
                            return 1;
                        case 0x0010: // WM_CLOSE
                            EndDialog(dialog, 0);
                            return 1;
                    }
                    return 0;
                }
                catch (Exception)
                {
                    EndDialog(dialog, 0);
                    return 1;
                }
            }

            return DialogBoxIndirectParamW(GetModuleHandleW(null), pointer, 0, DialogProcedure, 0) == 1;
        }
        finally { Marshal.FreeHGlobal(pointer); }
    }

    // Standard Win32 DLGTEMPLATE (dialog units) with a scrollable read-only EDIT control.
    // Explicitly default and focus Deny; the approval button requires its own affirmative click/action.
    internal static byte[] DialogTemplate()
    {
        const uint visibleChild = 0x50000000; // WS_VISIBLE | WS_CHILD
        const uint tab = 0x00010000; // WS_TABSTOP
        using var stream = new MemoryStream();
        using var writer = new BinaryWriter(stream, Encoding.Unicode);
        void WriteString(string value) => writer.Write(Encoding.Unicode.GetBytes(value + '\0'));
        void Bounds(short x, short y, short width, short height)
        {
            writer.Write(x); writer.Write(y); writer.Write(width); writer.Write(height);
        }
        void Control(uint style, short x, short y, short width, short height, ushort id, ushort kind, string text)
        {
            // Each DLGITEMTEMPLATE must start at a DWORD boundary.
            while (stream.Position % 4 != 0) writer.Write((byte)0);
            writer.Write(style);
            writer.Write(0u);
            Bounds(x, y, width, height);
            writer.Write(id);
            writer.Write(ushort.MaxValue);
            writer.Write(kind);
            WriteString(text);
            writer.Write((ushort)0); // No creation data.
        }

        writer.Write(0x80c808c0u); // WS_POPUP | WS_CAPTION | WS_SYSMENU | DS_CENTER | DS_MODALFRAME | DS_SETFONT
        writer.Write(0u);
        writer.Write((ushort)4);
        Bounds(0, 0, 330, 204);
        writer.Write((ushort)0); // No menu.
        writer.Write((ushort)0); // Standard dialog class.
        WriteString(Title);
        writer.Write((ushort)9);
        WriteString("Segoe UI");

        Control(visibleChild, 8, 7, 314, 29, ushort.MaxValue, 0x0082, Warning + " Review the exact change below.");
        // WS_BORDER | WS_VSCROLL | ES_MULTILINE | ES_AUTOVSCROLL | ES_READONLY
        Control(visibleChild | tab | 0x00a00844, 8, 39, 314, 133, PreviewId, 0x0081, "");
        Control(visibleChild | tab, 166, 179, 75, 17, ApproveId, 0x0080, "Approve once");
        Control(visibleChild | tab | 1, 247, 179, 75, 17, DenyId, 0x0080, "Deny"); // BS_DEFPUSHBUTTON
        return stream.ToArray();
    }

    private delegate nint DialogCallback(nint dialog, uint message, nuint wParam, nint lParam);

    [DllImport("kernel32.dll")]
    private static extern uint GetCurrentThreadId();
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern nint GetModuleHandleW(string? moduleName);
    [DllImport("user32.dll")]
    private static extern nint OpenInputDesktop(uint flags, [MarshalAs(UnmanagedType.Bool)] bool inherit, uint access);
    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseDesktop(nint desktop);
    [DllImport("user32.dll")]
    private static extern nint GetThreadDesktop(uint threadId);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetUserObjectInformationW(nint handle, int index, StringBuilder buffer, int length, out int needed);
    [DllImport("wtsapi32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool WTSQuerySessionInformationW(nint server, uint session, int informationClass, out nint buffer, out uint length);
    [DllImport("wtsapi32.dll")]
    private static extern void WTSFreeMemory(nint memory);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern nint DialogBoxIndirectParamW(nint instance, nint template, nint parent, DialogCallback procedure, nint parameter);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetDlgItemTextW(nint dialog, int id, string text);
    [DllImport("user32.dll")]
    private static extern nint GetDlgItem(nint dialog, int id);
    [DllImport("user32.dll")]
    private static extern nint SetFocus(nint window);
    [DllImport("user32.dll")]
    private static extern nuint SetTimer(nint window, nuint id, uint interval, nint callback);
    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool EndDialog(nint dialog, nint result);
}
