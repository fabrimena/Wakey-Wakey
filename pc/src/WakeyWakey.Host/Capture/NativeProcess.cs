using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;
using WakeyWakey.Host.Native;

namespace WakeyWakey.Host.Capture;

/// <summary>
/// Inicia un proceso en un escritorio concreto (por ejemplo "winsta0\Winlogon", la pantalla de inicio
/// de sesión) con su salida estándar y de error conectadas a tuberías. Process.Start no permite elegir
/// el escritorio.
/// </summary>
internal sealed class NativeProcess : IDisposable
{
    private NativeProcess(Process process, FileStream output, FileStream error)
    {
        Process = process;
        Output = output;
        Error = error;
    }

    public Process Process { get; }

    public Stream Output { get; }

    public Stream Error { get; }

    public static NativeProcess Start(string commandLine, string? desktop)
    {
        var attributes = new Win32.SecurityAttributes
        {
            Length = Marshal.SizeOf<Win32.SecurityAttributes>(),
            InheritHandle = true,
        };
        if (!Win32.CreatePipe(out var outRead, out var outWrite, ref attributes, 1 << 20) ||
            !Win32.CreatePipe(out var errRead, out var errWrite, ref attributes, 64 * 1024))
        {
            throw new Win32Exception(Marshal.GetLastWin32Error(), "No se pudo crear la tubería.");
        }

        // Solo los extremos de escritura se heredan al hijo.
        Win32.SetHandleInformation(outRead, Win32.HandleFlagInherit, 0);
        Win32.SetHandleInformation(errRead, Win32.HandleFlagInherit, 0);

        var startup = new Win32.StartupInfo
        {
            Size = Marshal.SizeOf<Win32.StartupInfo>(),
            Desktop = desktop,
            Flags = Win32.StartfUseStdHandles,
            StdOutput = outWrite.DangerousGetHandle(),
            StdError = errWrite.DangerousGetHandle(),
        };

        var command = new StringBuilder(commandLine);
        var ok = Win32.CreateProcessW(
            null, command, 0, 0, true, Win32.CreateNoWindow, 0, null, ref startup, out var info);
        var lastError = Marshal.GetLastWin32Error();
        outWrite.Dispose();
        errWrite.Dispose();
        if (!ok)
        {
            outRead.Dispose();
            errRead.Dispose();
            throw new Win32Exception(lastError, "No se pudo iniciar FFmpeg.");
        }

        Win32.CloseHandle(info.Thread);
        Process process;
        try
        {
            process = Process.GetProcessById(info.ProcessId);
        }
        finally
        {
            Win32.CloseHandle(info.Process);
        }

        return new NativeProcess(
            process,
            new FileStream(outRead, FileAccess.Read, 64 * 1024, false),
            new FileStream(errRead, FileAccess.Read, 4096, false));
    }

    public void Kill()
    {
        try
        {
            if (!Process.HasExited)
            {
                Process.Kill();
            }
        }
        catch (InvalidOperationException)
        {
        }
        catch (Win32Exception)
        {
        }
    }

    public void Dispose()
    {
        Kill();
        Output.Dispose();
        Error.Dispose();
        Process.Dispose();
    }
}
