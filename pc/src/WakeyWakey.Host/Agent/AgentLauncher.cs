using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;
using WakeyWakey.Host.Native;

namespace WakeyWakey.Host.Agent;

/// <summary>
/// Inicia el agente dentro de la sesión de consola (la que se ve en el monitor) con el token de SYSTEM
/// del servicio. Así el agente puede capturar e interactuar también con la pantalla de inicio de
/// sesión y los avisos de UAC, que pertenecen a SYSTEM.
/// </summary>
internal static class AgentLauncher
{
    /// <returns>El id del proceso, o null si no hay una sesión de consola activa todavía.</returns>
    public static int? Launch(string executable, string arguments)
    {
        var session = Win32.WTSGetActiveConsoleSessionId();
        if (session == Win32.NoActiveSession)
        {
            return null;
        }

        if (!Win32.OpenProcessToken(Win32.GetCurrentProcess(), Win32.TokenAllAccess, out var own))
        {
            throw new Win32Exception(Marshal.GetLastWin32Error(), "No se pudo abrir el token del servicio.");
        }

        using (own)
        {
            if (!Win32.DuplicateTokenEx(own, Win32.TokenAllAccess, 0, Win32.SecurityImpersonation, Win32.TokenPrimary,
                    out var token))
            {
                throw new Win32Exception(Marshal.GetLastWin32Error(), "No se pudo duplicar el token.");
            }

            using (token)
            {
                if (!Win32.SetTokenInformation(token, Win32.TokenSessionIdClass, ref session, sizeof(uint)))
                {
                    throw new Win32Exception(Marshal.GetLastWin32Error(), "No se pudo asignar la sesión al token.");
                }

                var startup = new Win32.StartupInfo
                {
                    Size = Marshal.SizeOf<Win32.StartupInfo>(),
                    Desktop = @"winsta0\default",
                };
                var command = new StringBuilder($"\"{executable}\" {arguments}");
                if (!Win32.CreateProcessAsUserW(token, null, command, 0, 0, false,
                        Win32.CreateNoWindow | Win32.CreateUnicodeEnvironment, 0,
                        Path.GetDirectoryName(executable), ref startup, out var info))
                {
                    throw new Win32Exception(Marshal.GetLastWin32Error(), "No se pudo iniciar el agente.");
                }

                Win32.CloseHandle(info.Thread);
                Win32.CloseHandle(info.Process);
                Log.Info($"Agente iniciado en la sesión {session} (proceso {info.ProcessId}).");
                return info.ProcessId;
            }
        }
    }
}
