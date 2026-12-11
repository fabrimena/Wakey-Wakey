using System.ServiceProcess;
using WakeyWakey.Host.Server;
using WakeyWakey.Host.Session;

namespace WakeyWakey.Host;

/// <summary>
/// Servicio de Windows (LocalSystem). Arranca con la PC, antes de iniciar sesión, para que se pueda
/// usar desde la pantalla de bloqueo. La captura y la entrada las hace el agente en la sesión visible.
/// </summary>
internal sealed class WakeyService : ServiceBase
{
    private CancellationTokenSource? _cts;
    private Task? _run;

    public WakeyService()
    {
        ServiceName = AppPaths.ServiceName;
        CanStop = true;
        CanShutdown = true;
        AutoLog = false;
    }

    protected override void OnStart(string[] args)
    {
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;
        _run = Task.Run(() => RunAsync(ct), CancellationToken.None);
    }

    protected override void OnStop() => Shutdown();

    protected override void OnShutdown() => Shutdown();

    private void Shutdown()
    {
        _cts?.Cancel();
        _run?.Wait(TimeSpan.FromSeconds(8));
        Log.Info("Servicio detenido.");
    }

    private async Task RunAsync(CancellationToken ct)
    {
        try
        {
            AppPaths.SecureServiceDataDirectory();
            var ffmpeg = AppPaths.FindFfmpeg(development: false);
            var executable = Environment.ProcessPath ?? AppPaths.InstalledExecutable;
            await using var engine = new HostEngine(new HostOptions(
                AppPaths.ServiceDataDirectory,
                MachineScope: true,
                AllowLoopback: false,
                () => new AgentSessionBackend(executable, ffmpeg ?? string.Empty),
                ffmpeg is null ? "Falta ffmpeg\\ffmpeg.exe junto al programa: no se puede transmitir la pantalla." : null));
            await engine.RunAsync(ct).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            Log.Error("El servicio se detuvo por un error.", e);
            // Terminar el proceso cuenta como falla: Windows lo reinicia (lo configura el instalador).
            Environment.Exit(1);
        }
    }
}
