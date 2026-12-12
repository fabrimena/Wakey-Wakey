using System.ServiceProcess;
using WakeyWakey.Host.Agent;
using WakeyWakey.Host.Native;
using WakeyWakey.Host.Server;
using WakeyWakey.Host.Session;
using WakeyWakey.Host.Tray;

namespace WakeyWakey.Host;

/// <summary>
/// Un solo ejecutable con varios modos:
/// <list type="bullet">
/// <item><c>service</c>: el servicio de Windows (lo inicia el sistema).</item>
/// <item><c>agent</c>: captura y entrada en la sesión visible (lo inicia el servicio).</item>
/// <item><c>tray</c>: ícono de la bandeja (al iniciar sesión).</item>
/// <item><c>install</c> / <c>uninstall</c>.</item>
/// <item><c>console</c>: modo de desarrollo, todo en un proceso y con una consola.</item>
/// </list>
/// Sin argumentos: instala si hace falta, o abre la bandeja.
/// </summary>
internal static class Program
{
    [STAThread]
    public static int Main(string[] args)
    {
        // Coordenadas reales de cada pantalla (sin la escala de Windows) para capturar e inyectar bien.
        Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
        var mode = args.Length > 0 ? args[0].ToLowerInvariant() : string.Empty;
        return mode switch
        {
            "service" => RunService(),
            "agent" => RunAgent(args),
            "tray" => TrayApp.Run(),
            "install" => Installer.Install(args),
            "uninstall" => Installer.Uninstall(args),
            "console" => RunConsole(),
            _ => RunDefault(),
        };
    }

    private static int RunService()
    {
        Log.Configure(AppPaths.ServiceLogDirectory, "servicio", console: false);
        ServiceBase.Run(new WakeyService());
        return 0;
    }

    private static int RunAgent(string[] args)
    {
        Log.Configure(AppPaths.ServiceLogDirectory, "agente", console: false);
        var pipe = Option(args, "--pipe");
        var token = Option(args, "--token");
        var ffmpeg = Option(args, "--ffmpeg");
        if (pipe is null || token is null || ffmpeg is null)
        {
            return 2;
        }

        try
        {
            return AgentMain.RunAsync(pipe, token, ffmpeg).GetAwaiter().GetResult();
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            Log.Error("El agente terminó por un error.", e);
            return 1;
        }
    }

    private static int RunDefault()
    {
        if (Installer.IsInstalled())
        {
            return TrayApp.Run();
        }

        var answer = MessageBox.Show(
            "Wakey-Wakey no está instalado en esta PC. ¿Instalarlo ahora?\n\nSe instalará un servicio de Windows " +
            "y se abrirán en el firewall los puertos 47800-47802 solo para la red local y Tailscale.",
            "Wakey-Wakey", MessageBoxButtons.YesNo, MessageBoxIcon.Question);
        return answer == DialogResult.Yes ? Installer.Install([]) : 0;
    }

    /// <summary>
    /// Modo de desarrollo: corre todo en este proceso con el usuario actual (sin pantalla de inicio de
    /// sesión) y acepta conexiones desde la misma PC. Usa su propia identidad y sus propias vinculaciones.
    /// </summary>
    private static int RunConsole()
    {
        Win32.AllocConsole();
        Console.SetOut(new StreamWriter(Console.OpenStandardOutput()) { AutoFlush = true });
        Console.SetIn(new StreamReader(Console.OpenStandardInput()));
        Log.Configure(Path.Combine(AppPaths.DevelopmentDataDirectory, "logs"), "consola", console: true);

        var ffmpeg = AppPaths.FindFfmpeg(development: true);
        using var cts = new CancellationTokenSource();
        var engine = new HostEngine(new HostOptions(
            AppPaths.DevelopmentDataDirectory,
            MachineScope: false,
            AllowLoopback: true,
            () => new LocalSessionBackend(ffmpeg ?? "ffmpeg.exe", followInputDesktop: false),
            ffmpeg is null ? "No se encontró ffmpeg.exe (define WAKEY_FFMPEG o agrégalo al PATH)." : null));
        var run = Task.Run(() => engine.RunAsync(cts.Token));

        Console.WriteLine("Modo de desarrollo. Comandos: p = vincular, c = cancelar, l = celulares, " +
            "u N = desvincular el N, k = terminar sesión, q = salir.");
        while (Console.ReadLine() is { } line)
        {
            var parts = line.Trim().Split(' ', 2, StringSplitOptions.RemoveEmptyEntries);
            if (parts.Length == 0)
            {
                continue;
            }

            var status = parts[0] switch
            {
                "p" => engine.Handle(new TrayRequest(TrayCommands.StartPairing)),
                "c" => engine.Handle(new TrayRequest(TrayCommands.CancelPairing)),
                "k" => engine.Handle(new TrayRequest(TrayCommands.Kick)),
                "u" when parts.Length == 2 && int.TryParse(parts[1], out var n) =>
                    UnpairByIndex(engine, n),
                "q" => null,
                _ => engine.Handle(new TrayRequest(TrayCommands.Status)),
            };
            if (status is null)
            {
                break;
            }

            Print(status);
        }

        cts.Cancel();
        try
        {
            run.Wait(TimeSpan.FromSeconds(5));
        }
        catch (AggregateException)
        {
        }

        engine.DisposeAsync().AsTask().Wait(TimeSpan.FromSeconds(5));
        return 0;
    }

    private static TrayStatus UnpairByIndex(HostEngine engine, int index)
    {
        var devices = engine.Handle(new TrayRequest(TrayCommands.Status)).Devices;
        return index >= 1 && index <= devices.Count
            ? engine.Handle(new TrayRequest(TrayCommands.Unpair, devices[index - 1].Id))
            : engine.Handle(new TrayRequest(TrayCommands.Status));
    }

    private static void Print(TrayStatus status)
    {
        if (status.PairingOpen)
        {
            Console.WriteLine($"PIN: {status.Pin} (vence {status.PairingExpiresAt?.ToLocalTime():HH:mm:ss}, " +
                $"intentos: {status.AttemptsLeft})");
        }
        else if (status.LastEvent is { } last)
        {
            Console.WriteLine(last);
        }

        for (var i = 0; i < status.Devices.Count; i++)
        {
            Console.WriteLine($"  {i + 1}. {status.Devices[i].Name}");
        }

        if (status.Session is { } session)
        {
            Console.WriteLine($"Sesión activa: {session.DeviceName}");
        }
    }

    private static string? Option(string[] args, string name)
    {
        var index = Array.IndexOf(args, name);
        return index >= 0 && index + 1 < args.Length ? args[index + 1] : null;
    }
}
