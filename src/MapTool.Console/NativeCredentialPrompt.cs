// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Runtime.InteropServices;
using System.Text;

namespace MapTool.ConsoleApp;

/// <summary>Local Windows password entry, independent of MCP and its streams.</summary>
internal static class NativeCredentialPrompt
{
    private const ushort AcceptId = 1; // IDOK
    private const ushort CancelId = 2; // IDCANCEL
    private const ushort PasswordId = 100;

    internal static Task<string?> RequestAsync(CancellationToken cancellationToken) =>
        Task.Run(() => Show(cancellationToken));

    private static string? Show(CancellationToken cancellationToken)
    {
        bool CanPrompt() => !cancellationToken.IsCancellationRequested && NativeOwnerPrompt.IsAvailable();
        if (!CanPrompt()) return null;

        string? password = null;
        bool failed = false;
        var template = DialogTemplate();
        var pointer = Marshal.AllocHGlobal(template.Length);
        try
        {
            Marshal.Copy(template, 0, pointer, template.Length);

            void Finish(nint dialog, bool accepted)
            {
                // Clear the edit control and its undo state before closing the dialog.
                SetDlgItemTextW(dialog, PasswordId, string.Empty);
                EndDialog(dialog, accepted ? 1 : 0);
            }

            nint DialogProcedure(nint dialog, uint message, nuint wParam, nint lParam)
            {
                try
                {
                    switch (message)
                    {
                        case 0x0110: // WM_INITDIALOG. The edit control is first in the tab order.
                            if (!CanPrompt())
                                Finish(dialog, false);
                            else if (SetTimer(dialog, 1, 200, 0) == 0)
                            {
                                failed = true;
                                Finish(dialog, false);
                            }
                            return 1;
                        case 0x0111: // WM_COMMAND
                            var command = (ushort)(wParam & 0xffff);
                            if (command == AcceptId && (wParam >> 16) == 0)
                            {
                                if (CanPrompt()) password = ReadPassword(dialog);
                                Finish(dialog, password is not null);
                                return 1;
                            }
                            if (command == CancelId)
                            {
                                Finish(dialog, false);
                                return 1;
                            }
                            break;
                        case 0x0113: // WM_TIMER
                            if (wParam == 1 && !CanPrompt()) Finish(dialog, false);
                            return 1;
                        case 0x0010: // WM_CLOSE
                            Finish(dialog, false);
                            return 1;
                    }
                    return 0;
                }
                catch (Exception)
                {
                    failed = true;
                    password = null;
                    Finish(dialog, false);
                    return 1;
                }
            }

            var result = DialogBoxIndirectParamW(GetModuleHandleW(null), pointer, 0, DialogProcedure, 0);
            if (result == -1) failed = true;
            if (failed) throw new InvalidOperationException("Credential prompt failed.");
            return result == 1 && CanPrompt() ? password : null;
        }
        finally { Marshal.FreeHGlobal(pointer); }
    }

    private static string? ReadPassword(nint dialog)
    {
        var edit = GetDlgItem(dialog, PasswordId);
        int length = GetWindowTextLengthW(edit);
        if (length <= 0) return null;

        int capacity = checked(length + 1);
        var buffer = Marshal.AllocHGlobal(checked(capacity * sizeof(char)));
        try
        {
            int copied = GetDlgItemTextW(dialog, PasswordId, buffer, capacity);
            return copied > 0 ? Marshal.PtrToStringUni(buffer, copied) : null;
        }
        finally
        {
            for (int i = 0; i < capacity; i++) Marshal.WriteInt16(buffer, i * sizeof(char), 0);
            Marshal.FreeHGlobal(buffer);
        }
    }

    private static byte[] DialogTemplate()
    {
        const uint visibleChild = 0x50000000; // WS_CHILD | WS_VISIBLE
        const uint tab = 0x00010000; // WS_TABSTOP
        const uint passwordEdit = 0x008000a0; // WS_BORDER | ES_AUTOHSCROLL | ES_PASSWORD
        using var stream = new MemoryStream();
        using var writer = new BinaryWriter(stream, Encoding.Unicode);
        void WriteString(string value) => writer.Write(Encoding.Unicode.GetBytes(value + '\0'));
        void Bounds(short x, short y, short width, short height)
        {
            writer.Write(x);
            writer.Write(y);
            writer.Write(width);
            writer.Write(height);
        }
        void Control(uint style, short x, short y, short width, short height, ushort id, ushort kind, string text)
        {
            while (stream.Position % 4 != 0) writer.Write((byte)0);
            writer.Write(style);
            writer.Write(0u);
            Bounds(x, y, width, height);
            writer.Write(id);
            writer.Write(ushort.MaxValue);
            writer.Write(kind);
            WriteString(text);
            writer.Write((ushort)0);
        }

        writer.Write(0x80c808c0u); // WS_POPUP | WS_CAPTION | WS_SYSMENU | DS_CENTER | DS_MODALFRAME | DS_SETFONT
        writer.Write(0u);
        writer.Write((ushort)4);
        Bounds(0, 0, 210, 75);
        writer.Write((ushort)0); // No menu.
        writer.Write((ushort)0); // Standard dialog class.
        WriteString("MapTool MCP - GM password");
        writer.Write((ushort)9);
        WriteString("Segoe UI");

        Control(visibleChild, 8, 8, 194, 10, ushort.MaxValue, 0x0082, "&GM password for the configured MapTool server:");
        Control(visibleChild | tab | passwordEdit, 8, 23, 194, 14, PasswordId, 0x0081, "");
        Control(visibleChild | tab | 1, 86, 51, 56, 15, AcceptId, 0x0080, "Connect"); // BS_DEFPUSHBUTTON
        Control(visibleChild | tab, 146, 51, 56, 15, CancelId, 0x0080, "Cancel");
        return stream.ToArray();
    }

    private delegate nint DialogCallback(nint dialog, uint message, nuint wParam, nint lParam);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern nint GetModuleHandleW(string? moduleName);
    [DllImport("user32.dll", ExactSpelling = true)]
    private static extern nint DialogBoxIndirectParamW(nint instance, nint template, nint parent, DialogCallback procedure, nint parameter);
    [DllImport("user32.dll")]
    private static extern nint GetDlgItem(nint dialog, int id);
    [DllImport("user32.dll", ExactSpelling = true)]
    private static extern int GetWindowTextLengthW(nint window);
    [DllImport("user32.dll", ExactSpelling = true)]
    private static extern int GetDlgItemTextW(nint dialog, int id, nint text, int capacity);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetDlgItemTextW(nint dialog, int id, string text);
    [DllImport("user32.dll")]
    private static extern nuint SetTimer(nint window, nuint id, uint interval, nint callback);
    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool EndDialog(nint dialog, nint result);
}
