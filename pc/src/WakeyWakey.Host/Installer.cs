using System.Diagnostics;
using System.Security.Principal;
using System.ServiceProcess;
using Microsoft.Win32;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Host;

/// <summary>
/// Instala o desinstala: copia el programa a Archivos de programa, registra el servicio, abre los
/// puertos en el firewall (solo red local; el de control también para Tailscale) y agrega el ícono de la
/// bandeja al inicio de sesión. Pide permisos de administrador con UAC.
/// </summary>
internal static class Installer
{
    private const string Title = "Wakey-Wakey";
    private const string RunKey = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Run";
    private const string ElevatedFlag = "--elevated";
    private const string TailscaleRange = "100.64.0.0/10";

    // Rutas completas: un sc.exe falso junto al instalador (por ejemplo en Descargas) no se ejecuta.
    private static readonly string Sc = SystemTool("sc.exe");
    private static readonly string Netsh = SystemTool("netsh.exe");

    private static readonly (string Name, string Protocol, int Port, string Remote)[] FirewallRules =
    [
        ("WakeyWakey-Descubrimiento", "UDP", ProtocolConstants.DiscoveryPort, "localsubnet"),
        ("WakeyWakey-Vinculacion", "TCP", ProtocolConstants.PairingPort, "localsubnet"),
        ("WakeyWakey-Control", "TCP", ProtocolConstants.ControlPort, "localsubnet," + TailscaleRange),
    ];

    public static int Install(string[] args)
    {
        if (!IsAdministrator())
        {
            var code = RunElevated("install");
            if (code == 0)
            {
                // La bandeja se abre con el usuario normal, no como administrador.
                StartTray();
            }

            return code;
        }

        try
        {
            StopService();
            StopOtherInstances();
            CopyFiles();
            AppPaths.SecureServiceDataDirectory();
            RegisterService();
            ConfigureFirewall();
            using (var run = Registry.LocalMachine.CreateSubKey(RunKey))
            {
                run.SetValue(Title, $"\"{AppPaths.InstalledExecutable}\" tray");
            }

            OfferToDisableFastStartup();
            using (var service = new ServiceController(AppPaths.ServiceName))
            {
                service.Start();
                service.WaitForStatus(ServiceControllerStatus.Running, TimeSpan.FromSeconds(20));
            }

            if (!args.Contains(ElevatedFlag))
            {
                StartTray();
            }

            MessageBox.Show(
                "Wakey-Wakey quedó instalado y corriendo.\n\nPara vincular un celular, haz clic derecho en el ícono " +
                "de la bandeja (junto al reloj) y elige \"Vincular un celular\".",
                Title, MessageBoxButtons.OK, MessageBoxIcon.Information);
            return 0;
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            MessageBox.Show($"No se pudo instalar: {e.Message}", Title, MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }

    public static int Uninstall(string[] args)
    {
        if (!IsAdministrator())
        {
            return RunElevated("uninstall");
        }

        var answer = MessageBox.Show(
            "¿Desinstalar Wakey-Wakey?\n\nLos celulares vinculados dejarán de poder encender y controlar esta PC.",
            Title, MessageBoxButtons.YesNo, MessageBoxIcon.Question, MessageBoxDefaultButton.Button2);
        if (answer != DialogResult.Yes)
        {
            return 1;
        }

        try
        {
            StopService();
            StopOtherInstances();
            Run(Sc, "delete", AppPaths.ServiceName);
            foreach (var rule in FirewallRules)
            {
                Run(Netsh, "advfirewall", "firewall", "delete", "rule", $"name={rule.Name}");
            }

            using (var run = Registry.LocalMachine.OpenSubKey(RunKey, writable: true))
            {
                run?.DeleteValue(Title, throwOnMissingValue: false);
            }

            // La identidad de la PC y los celulares vinculados se borran: sin servicio ya no sirven.
            if (Directory.Exists(AppPaths.ServiceDataDirectory))
            {
                Directory.Delete(AppPaths.ServiceDataDirectory, recursive: true);
            }

            ScheduleInstallDirectoryRemoval();
            MessageBox.Show("Wakey-Wakey se desinstaló.", Title, MessageBoxButtons.OK, MessageBoxIcon.Information);
            return 0;
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            MessageBox.Show($"No se pudo desinstalar: {e.Message}", Title, MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }

    public static bool IsInstalled()
    {
        try
        {
            using var service = new ServiceController(AppPaths.ServiceName);
            _ = service.Status;
            return true;
        }
        catch (InvalidOperationException)
        {
            return false;
        }
    }

    private static bool IsAdministrator()
    {
        using var identity = WindowsIdentity.GetCurrent();
        return new WindowsPrincipal(identity).IsInRole(WindowsBuiltInRole.Administrator);
    }

    private static int RunElevated(string command)
    {
        try
        {
            using var process = Process.Start(new ProcessStartInfo(Environment.ProcessPath!)
            {
                UseShellExecute = true,
                Verb = "runas",
                ArgumentList = { command, ElevatedFlag },
            });
            process!.WaitForExit();
            return process.ExitCode;
        }
        catch (System.ComponentModel.Win32Exception)
        {
            // Se rechazó el aviso de UAC.
            return 1;
        }
    }

    private static void StartTray()
    {
        if (File.Exists(AppPaths.InstalledExecutable))
        {
            Process.Start(new ProcessStartInfo(AppPaths.InstalledExecutable) { ArgumentList = { "tray" } })?.Dispose();
        }
    }

    private static void StopService()
    {
        if (!IsInstalled())
        {
            return;
        }

        using var service = new ServiceController(AppPaths.ServiceName);
        if (service.Status is not (ServiceControllerStatus.Stopped or ServiceControllerStatus.StopPending))
        {
            service.Stop();
        }

        service.WaitForStatus(ServiceControllerStatus.Stopped, TimeSpan.FromSeconds(20));
    }

    /// <summary>Cierra la bandeja y agentes que sigan abiertos desde la carpeta instalada.</summary>
    private static void StopOtherInstances()
    {
        var self = Environment.ProcessId;
        foreach (var process in Process.GetProcessesByName("WakeyWakey"))
        {
            using (process)
            {
                try
                {
                    if (process.Id != self &&
                        string.Equals(process.MainModule?.FileName, AppPaths.InstalledExecutable,
                            StringComparison.OrdinalIgnoreCase))
                    {
                        process.Kill();
                        process.WaitForExit(5000);
                    }
                }
                catch (Exception e) when (e is System.ComponentModel.Win32Exception or InvalidOperationException)
                {
                }
            }
        }
    }

    private static void CopyFiles()
    {
        var source = Path.GetFullPath(AppContext.BaseDirectory).TrimEnd(Path.DirectorySeparatorChar);
        var target = AppPaths.InstallDirectory;
        if (string.Equals(source, target, StringComparison.OrdinalIgnoreCase))
        {
            return;
        }

        if (!File.Exists(Path.Combine(source, "ffmpeg", "ffmpeg.exe")))
        {
            throw new InvalidOperationException("Falta la carpeta ffmpeg junto al programa. Descomprime el .zip completo.");
        }

        foreach (var file in Directory.EnumerateFiles(source, "*", SearchOption.AllDirectories))
        {
            var relative = Path.GetRelativePath(source, file);
            var destination = Path.Combine(target, relative);
            Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
            File.Copy(file, destination, overwrite: true);
        }
    }

    private static void RegisterService()
    {
        var binary = $"\"{AppPaths.InstalledExecutable}\" service";
        var verb = IsInstalled() ? "config" : "create";
        Run(Sc, verb, AppPaths.ServiceName, "binPath=", binary, "start=", "auto", "obj=", "LocalSystem",
            "DisplayName=", "Wakey-Wakey");
        Run(Sc, "description", AppPaths.ServiceName,
            "Encendido y control remoto desde el celular vinculado (Wakey-Wakey).");
        // Si el servicio se cae, Windows lo vuelve a iniciar.
        Run(Sc, "failure", AppPaths.ServiceName, "reset=", "86400", "actions=",
            "restart/5000/restart/10000/restart/60000");
    }

    private static void ConfigureFirewall()
    {
        foreach (var rule in FirewallRules)
        {
            Run(Netsh, "advfirewall", "firewall", "delete", "rule", $"name={rule.Name}");
            Run(Netsh, "advfirewall", "firewall", "add", "rule", $"name={rule.Name}", "dir=in", "action=allow",
                $"protocol={rule.Protocol}", $"localport={rule.Port}", $"remoteip={rule.Remote}",
                $"program={AppPaths.InstalledExecutable}", "profile=any", "enable=yes");
        }
    }

    /// <summary>
    /// Con el inicio rápido, "apagar" en realidad hiberna el núcleo y muchas tarjetas de red no quedan
    /// listas para Wake-on-LAN.
    /// </summary>
    private static void OfferToDisableFastStartup()
    {
        const string powerKey = @"SYSTEM\CurrentControlSet\Control\Session Manager\Power";
        using var power = Registry.LocalMachine.OpenSubKey(powerKey, writable: true);
        if (power?.GetValue("HiberbootEnabled") is not int enabled || enabled == 0)
        {
            return;
        }

        var answer = MessageBox.Show(
            "El inicio rápido de Windows está activado y puede impedir que la PC se encienda desde el celular " +
            "después de apagarla.\n\n¿Desactivarlo? (El arranque puede tardar unos segundos más.)",
            Title, MessageBoxButtons.YesNo, MessageBoxIcon.Question);
        if (answer == DialogResult.Yes)
        {
            power.SetValue("HiberbootEnabled", 0, RegistryValueKind.DWord);
        }
    }

    /// <summary>El ejecutable no se puede borrar a sí mismo mientras corre: lo hace cmd unos segundos después.</summary>
    private static void ScheduleInstallDirectoryRemoval()
    {
        var directory = AppPaths.InstallDirectory;
        if (!Directory.Exists(directory))
        {
            return;
        }

        Process.Start(new ProcessStartInfo(SystemTool("cmd.exe"))
        {
            Arguments = $"/c ping -n 4 127.0.0.1 >nul & rmdir /s /q \"{directory}\"",
            CreateNoWindow = true,
            UseShellExecute = false,
        })?.Dispose();
    }

    private static string SystemTool(string name) => Path.Combine(Environment.SystemDirectory, name);

    private static void Run(string program, params string[] arguments)
    {
        var info = new ProcessStartInfo(program)
        {
            CreateNoWindow = true,
            UseShellExecute = false,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        foreach (var argument in arguments)
        {
            info.ArgumentList.Add(argument);
        }

        using var process = Process.Start(info)!;
        var output = process.StandardOutput.ReadToEnd() + process.StandardError.ReadToEnd();
        process.WaitForExit();
        var deleting = arguments.Contains("delete");
        if (process.ExitCode != 0 && !deleting)
        {
            throw new InvalidOperationException($"{Path.GetFileName(program)} {arguments[0]} falló: {output.Trim()}");
        }
    }
}
