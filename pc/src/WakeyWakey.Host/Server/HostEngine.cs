using WakeyWakey.Core.Devices;
using WakeyWakey.Core.Pairing;
using WakeyWakey.Core.Protocol;
using WakeyWakey.Host.Session;
using WakeyWakey.Host.Tray;

namespace WakeyWakey.Host.Server;

/// <param name="DataDirectory">Identidad de la PC y celulares vinculados.</param>
/// <param name="MachineScope">Servicio (true) o modo de desarrollo con el usuario actual (false).</param>
/// <param name="AllowLoopback">Solo en desarrollo: acepta conexiones desde la misma PC.</param>
/// <param name="Problem">Aviso para la bandeja, por ejemplo si falta FFmpeg.</param>
internal sealed record HostOptions(
    string DataDirectory,
    bool MachineScope,
    bool AllowLoopback,
    Func<ISessionBackend> CreateBackend,
    string? Problem);

/// <summary>Arma y corre todas las piezas del lado de la PC.</summary>
internal sealed class HostEngine : IAsyncDisposable
{
    public static readonly string Version =
        typeof(HostEngine).Assembly.GetName().Version?.ToString(3) ?? "0.0.0";

    private readonly HostOptions _options;
    private readonly HostIdentity _identity;
    private readonly DeviceStore _devices;
    private readonly PairingWindow _window = new();
    private readonly ISessionBackend _backend;
    private readonly PairingListener _pairing;
    private readonly DiscoveryResponder _discovery;
    private readonly ControlServer _control;

    public HostEngine(HostOptions options)
    {
        _options = options;
        Directory.CreateDirectory(options.DataDirectory);
        _identity = HostIdentity.LoadOrCreate(Path.Combine(options.DataDirectory, "identidad.bin"), options.MachineScope);
        _devices = new DeviceStore(Path.Combine(options.DataDirectory, "celulares.json"));
        _backend = options.CreateBackend();
        var handler = new PairingServerHandler(_window, _identity.ToPairingIdentity, OnPairedAsync);
        _pairing = new PairingListener(_window, handler, options.AllowLoopback);
        _discovery = new DiscoveryResponder(Describe);
        _control = new ControlServer(_identity, _devices, _backend, options.AllowLoopback);
    }

    public async Task RunAsync(CancellationToken ct)
    {
        Log.Info($"Wakey-Wakey {Version} iniciado en {HostIdentity.PcName}. " +
            $"Celulares vinculados: {_devices.All.Count}.");
        if (_options.Problem is { } problem)
        {
            Log.Warn(problem);
        }

        await Task.WhenAll(
            KeepRunningAsync("el descubrimiento", _discovery.RunAsync, ct),
            KeepRunningAsync("el puerto de control", _control.RunAsync, ct),
            KeepRunningAsync("la tubería de la bandeja", token => TrayIpc.ServeAsync(Handle, token), ct),
            ExpirePairingAsync(ct)).ConfigureAwait(false);
    }

    /// <summary>Atiende un pedido de la bandeja (o de la consola en modo de desarrollo).</summary>
    public TrayStatus Handle(TrayRequest request)
    {
        switch (request.Command)
        {
            case TrayCommands.StartPairing:
                _window.Open();
                Log.Info("Se abrió la vinculación desde la PC.");
                break;
            case TrayCommands.CancelPairing:
                if (_window.Status.Open)
                {
                    _window.Close("Vinculación cancelada.");
                }

                break;
            case TrayCommands.Unpair when request.DeviceId is { } id:
                var device = _devices.All.FirstOrDefault(d => d.Id == id);
                if (device is not null && _devices.Remove(id))
                {
                    Log.Info($"{device.Name} se desvinculó desde la PC.");
                }

                break;
            case TrayCommands.Kick:
                _control.Kick();
                break;
        }

        return Status();
    }

    public async ValueTask DisposeAsync()
    {
        _control.Dispose();
        _pairing.Dispose();
        _discovery.Dispose();
        await _backend.DisposeAsync().ConfigureAwait(false);
        _identity.Dispose();
    }

    private TrayStatus Status()
    {
        var pairing = _window.Status;
        return new TrayStatus(
            HostIdentity.PcName,
            Version,
            pairing.Open,
            pairing.Pin,
            pairing.ExpiresAt,
            pairing.AttemptsLeft,
            pairing.LastEvent,
            [.. _devices.All.Select(d => new TrayDevice(d.Id, d.Name, d.PairedAt, d.LastConnectedAt))],
            _control.ActiveSession,
            _options.Problem);
    }

    private DiscoveryResponse Describe() => new(
        ProtocolConstants.Version,
        _identity.PcId,
        HostIdentity.PcName,
        _window.Status.Open,
        ProtocolConstants.PairingPort,
        ProtocolConstants.ControlPort);

    private ValueTask OnPairedAsync(PairedPhone phone)
    {
        _devices.Add(new PairedDevice(
            phone.Identity.PhoneId, phone.Identity.PhoneName, phone.CertificateFingerprint, DateTimeOffset.UtcNow, null));
        Log.Info($"Celular vinculado: {phone.Identity.PhoneName}.");
        return ValueTask.CompletedTask;
    }

    /// <summary>El PIN vence solo; aquí se cierra el puerto de vinculación cuando eso pasa.</summary>
    private async Task ExpirePairingAsync(CancellationToken ct)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(1));
        try
        {
            while (await timer.WaitForNextTickAsync(ct).ConfigureAwait(false))
            {
                if (_pairing.IsListening && !_window.Status.Open)
                {
                    _window.Close();
                }
            }
        }
        catch (OperationCanceledException)
        {
        }
    }

    /// <summary>Si una pieza falla (por ejemplo, el puerto está ocupado), se reintenta cada 5 segundos.</summary>
    private static async Task KeepRunningAsync(string name, Func<CancellationToken, Task> run, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                await run(ct).ConfigureAwait(false);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                return;
            }
            catch (Exception e) when (e is not OutOfMemoryException)
            {
                Log.Error($"Falló {name}; se reintenta en 5 segundos.", e);
            }

            try
            {
                await Task.Delay(TimeSpan.FromSeconds(5), ct).ConfigureAwait(false);
            }
            catch (OperationCanceledException)
            {
                return;
            }
        }
    }
}
