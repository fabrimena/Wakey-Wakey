using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography.X509Certificates;
using WakeyWakey.Core.Devices;
using WakeyWakey.Core.Network;
using WakeyWakey.Core.Pairing;
using WakeyWakey.Core.Protocol;
using WakeyWakey.Core.Video;
using WakeyWakey.Host.Session;
using WakeyWakey.Host.Tray;

namespace WakeyWakey.Host.Server;

/// <summary>
/// Puerto de control: TLS 1.3 con autenticación mutua. La PC solo acepta certificados de celulares
/// vinculados (comparando su huella SHA-256) y solo desde la red local o Tailscale. Hay una sesión
/// de control remoto a la vez; las conexiones de comando (desvincular, despertar) pueden convivir.
/// </summary>
internal sealed class ControlServer : IDisposable
{
    private const int MaxConnections = 16;
    private const int DefaultFps = 60;
    private const int LanBitrateKbps = 20_000;
    private const int RemoteBitrateKbps = 6_000;
    private static readonly TimeSpan HandshakeTimeout = TimeSpan.FromSeconds(8);
    private static readonly TimeSpan ReadTimeout = TimeSpan.FromSeconds(10);

    private readonly HostIdentity _identity;
    private readonly DeviceStore _devices;
    private readonly ISessionBackend _backend;
    private readonly bool _allowLoopback;
    private readonly SslStreamCertificateContext _certificate;
    private readonly Lock _lock = new();
    private readonly List<ServerConnection> _connections = [];
    private readonly SemaphoreSlim _videoLock = new(1, 1);
    private ServerConnection? _session;
    private TcpListener? _listener;
    private int _open;
    private long _lastWakeAt = -10_000;

    public ControlServer(HostIdentity identity, DeviceStore devices, ISessionBackend backend, bool allowLoopback)
    {
        _identity = identity;
        _devices = devices;
        _backend = backend;
        _allowLoopback = allowLoopback;
        _certificate = SslStreamCertificateContext.Create(identity.Certificate, additionalCertificates: null);
        _devices.Changed += DisconnectUnpaired;
        _backend.FrameReady += OnFrame;
        _backend.CursorMoved += OnCursor;
        _backend.VideoConfigChanged += OnVideoConfig;
    }

    /// <summary>Cambió la sesión de control remoto (para la bandeja).</summary>
    public event Action? SessionChanged;

    public TraySession? ActiveSession
    {
        get
        {
            var session = Volatile.Read(ref _session);
            return session is null
                ? null
                : new TraySession(session.Device.Id, session.Device.Name, session.StartedAt, session.Remote);
        }
    }

    public async Task RunAsync(CancellationToken ct)
    {
        // Doble pila: acepta IPv4 (red local y Tailscale) e IPv6.
        var listener = new TcpListener(IPAddress.IPv6Any, ProtocolConstants.ControlPort) { ExclusiveAddressUse = true };
        listener.Server.DualMode = true;
        listener.Start(backlog: 16);
        _listener = listener;
        Log.Info($"Control escuchando en TCP {ProtocolConstants.ControlPort}.");

        try
        {
            while (!ct.IsCancellationRequested)
            {
                var client = await listener.AcceptTcpClientAsync(ct).ConfigureAwait(false);
                _ = Task.Run(() => HandleClientAsync(client, ct), CancellationToken.None);
            }
        }
        finally
        {
            listener.Stop();
        }
    }

    /// <summary>Termina la sesión de control remoto (botón de la bandeja).</summary>
    public void Kick() => Volatile.Read(ref _session)?.Close(ByeReasons.Kicked);

    public void Dispose()
    {
        _devices.Changed -= DisconnectUnpaired;
        _backend.FrameReady -= OnFrame;
        _backend.CursorMoved -= OnCursor;
        _backend.VideoConfigChanged -= OnVideoConfig;
        lock (_lock)
        {
            foreach (var connection in _connections)
            {
                connection.Close(ByeReasons.Shutdown);
            }
        }

        _listener?.Stop();
    }

    private async Task HandleClientAsync(TcpClient client, CancellationToken serverToken)
    {
        using (client)
        {
            var remote = AddressPolicy.Normalize(((IPEndPoint)client.Client.RemoteEndPoint!).Address);
            if (!AddressPolicy.IsAllowedControlPeer(remote, LanState.Subnets, _allowLoopback))
            {
                // Ni siquiera se empieza TLS con direcciones que no son de la red local ni de Tailscale.
                return;
            }

            if (Interlocked.Increment(ref _open) > MaxConnections)
            {
                Interlocked.Decrement(ref _open);
                return;
            }

            try
            {
                client.NoDelay = true;
                // Un búfer de envío acotado evita que el video se acumule en el sistema operativo.
                client.SendBufferSize = 256 * 1024;
                await using var ssl = new SslStream(client.GetStream(), leaveInnerStreamOpen: false);
                var device = await AuthenticateAsync(ssl, serverToken).ConfigureAwait(false);
                if (device is null)
                {
                    return;
                }

                using var helloTimeout = CancellationTokenSource.CreateLinkedTokenSource(serverToken);
                helloTimeout.CancelAfter(HandshakeTimeout);
                var helloFrame = await FrameCodec.ReadAsync(ssl, ProtocolConstants.MaxClientPayload, helloTimeout.Token)
                    .ConfigureAwait(false);
                if (helloFrame is not { Type: MessageType.Hello } helloMessage)
                {
                    return;
                }

                var hello = ProtocolJson.Deserialize<HelloMessage>(helloMessage.Payload.Span);
                if (hello.Version != ProtocolConstants.Version ||
                    hello.Mode is not (SessionModes.Session or SessionModes.Command))
                {
                    return;
                }

                using var connection = new ServerConnection(device, AddressPolicy.IsTailscale(remote), serverToken);
                Register(connection);
                try
                {
                    await RunConnectionAsync(connection, ssl, hello).ConfigureAwait(false);
                }
                finally
                {
                    Unregister(connection);
                }
            }
            catch (Exception e) when (e is IOException or OperationCanceledException or InvalidDataException
                or EndOfStreamException or AuthenticationException or SocketException or ObjectDisposedException)
            {
                // Conexión cortada, tiempo agotado o un sondeo TCP del celular para saber si la PC está encendida.
            }
            finally
            {
                Interlocked.Decrement(ref _open);
            }
        }
    }

    /// <summary>Handshake TLS: devuelve el celular vinculado dueño del certificado, o null.</summary>
    private async Task<PairedDevice?> AuthenticateAsync(SslStream ssl, CancellationToken serverToken)
    {
        PairedDevice? device = null;
        var options = new SslServerAuthenticationOptions
        {
            ServerCertificateContext = _certificate,
            ClientCertificateRequired = true,
            EnabledSslProtocols = SslProtocols.Tls13,
            CertificateRevocationCheckMode = X509RevocationMode.NoCheck,
            // Los certificados son autofirmados: no hay cadena que validar. Vale solo si su huella es la
            // de un celular vinculado.
            RemoteCertificateValidationCallback = (_, certificate, _, _) =>
            {
                if (certificate is null)
                {
                    return false;
                }

                device = _devices.FindByFingerprint(PairingCrypto.Fingerprint(certificate.GetRawCertData()));
                return device is not null;
            },
        };

        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(serverToken);
        timeout.CancelAfter(HandshakeTimeout);
        await ssl.AuthenticateAsServerAsync(options, timeout.Token).ConfigureAwait(false);
        if (device is null || ssl.RemoteCertificate is null)
        {
            return null;
        }

        // Se vuelve a comprobar con el certificado final de la conexión.
        var fingerprint = PairingCrypto.Fingerprint(ssl.RemoteCertificate.GetRawCertData());
        return string.Equals(fingerprint, device.CertificateSha256, StringComparison.OrdinalIgnoreCase)
            ? device
            : null;
    }

    private async Task RunConnectionAsync(ServerConnection connection, SslStream ssl, HelloMessage hello)
    {
        var ct = connection.Token;
        var writer = Task.Run(() => connection.Queue.RunAsync(ssl, ct), CancellationToken.None);
        var session = hello.Mode == SessionModes.Session;
        try
        {
            IReadOnlyList<MonitorInfo> monitors = [];
            var monitor = 0;
            if (session)
            {
                monitors = await _backend.GetMonitorsAsync(ct).ConfigureAwait(false);
                monitor = monitors.FirstOrDefault(m => m.Primary)?.Index ?? monitors.FirstOrDefault()?.Index ?? 0;
            }

            connection.Queue.EnqueueControl(MessageType.Welcome, ProtocolJson.Serialize(new WelcomeMessage(
                ProtocolConstants.Version, HostIdentity.PcName, monitors, monitor,
                NetworkInventory.GetLanEndpoints(), NetworkInventory.GetTailscaleAddress())));
            _devices.MarkConnected(connection.Device.Id, DateTimeOffset.UtcNow);

            if (session)
            {
                connection.Monitor = monitor;
                connection.BitrateKbps = hello.BitrateKbps > 0
                    ? hello.BitrateKbps
                    : connection.Remote ? RemoteBitrateKbps : LanBitrateKbps;
                connection.Fps = hello.Fps > 0 ? hello.Fps : DefaultFps;
                await BeginSessionAsync(connection).ConfigureAwait(false);
            }

            await ReadLoopAsync(connection, ssl, session).ConfigureAwait(false);
        }
        finally
        {
            if (session)
            {
                await EndSessionAsync(connection).ConfigureAwait(false);
            }

            // Se deja salir el BYE pendiente (si lo hay) antes de cortar.
            await Task.WhenAny(writer, Task.Delay(1000, CancellationToken.None)).ConfigureAwait(false);
            connection.Cancel();
            await Task.WhenAny(writer, Task.Delay(1000, CancellationToken.None)).ConfigureAwait(false);
        }
    }

    private async Task ReadLoopAsync(ServerConnection connection, SslStream ssl, bool session)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(connection.Token);
        while (true)
        {
            // El celular manda un ping por segundo: 10 s de silencio significan que la conexión murió.
            timeout.CancelAfter(ReadTimeout);
            var frame = await FrameCodec.ReadAsync(ssl, ProtocolConstants.MaxClientPayload, timeout.Token)
                .ConfigureAwait(false);
            if (frame is null)
            {
                return;
            }

            var (type, payload) = (frame.Value.Type, frame.Value.Payload);
            if (session && InputCodec.TryDecode(type, payload.Span, out var input) && input is not null)
            {
                _backend.Inject(input);
                continue;
            }

            switch (type)
            {
                case MessageType.Ping when payload.Length == 8:
                    connection.Queue.EnqueueControl(MessageType.Pong, payload.ToArray());
                    break;
                case MessageType.RequestKeyFrame when session:
                    _backend.RequestKeyFrame();
                    break;
                case MessageType.SelectMonitor when session && payload.Length == 1:
                    connection.Monitor = payload.Span[0];
                    await RestartVideoAsync(connection).ConfigureAwait(false);
                    break;
                case MessageType.SetQuality when session:
                    var quality = ProtocolJson.Deserialize<QualityMessage>(payload.Span);
                    connection.BitrateKbps = quality.BitrateKbps > 0 ? quality.BitrateKbps : connection.BitrateKbps;
                    connection.Fps = quality.Fps > 0 ? quality.Fps : connection.Fps;
                    await RestartVideoAsync(connection).ConfigureAwait(false);
                    break;
                case MessageType.Wake:
                    await WakeAsync(ProtocolJson.Deserialize<WakeMessage>(payload.Span), connection.Token)
                        .ConfigureAwait(false);
                    break;
                case MessageType.Unpair:
                    Log.Info($"{connection.Device.Name} se desvinculó desde el celular.");
                    // Al quitarlo del registro se cierran todas sus conexiones con BYE "unpaired".
                    if (!_devices.Remove(connection.Device.Id))
                    {
                        connection.Close(ByeReasons.Unpaired);
                    }

                    return;
                case MessageType.Bye:
                    return;
            }
        }
    }

    private async Task BeginSessionAsync(ServerConnection connection)
    {
        await _videoLock.WaitAsync(connection.Token).ConfigureAwait(false);
        try
        {
            var previous = Interlocked.Exchange(ref _session, connection);
            previous?.Close(ByeReasons.Replaced);
            Log.Info($"Sesión de control iniciada desde {connection.Device.Name} " +
                $"({(connection.Remote ? "Tailscale" : "red local")}).");
            await StartVideoLockedAsync(connection).ConfigureAwait(false);
        }
        finally
        {
            _videoLock.Release();
        }

        SessionChanged?.Invoke();
    }

    private async Task RestartVideoAsync(ServerConnection connection)
    {
        await _videoLock.WaitAsync(connection.Token).ConfigureAwait(false);
        try
        {
            if (Volatile.Read(ref _session) == connection)
            {
                await StartVideoLockedAsync(connection).ConfigureAwait(false);
            }
        }
        finally
        {
            _videoLock.Release();
        }
    }

    private async Task StartVideoLockedAsync(ServerConnection connection)
    {
        connection.Queue.ResetVideo();
        // StartVideoAsync siempre (re)inicia FFmpeg, así que el primer fotograma ya es clave.
        await _backend.StartVideoAsync(connection.Monitor, connection.BitrateKbps, connection.Fps, connection.Token)
            .ConfigureAwait(false);
    }

    private async Task EndSessionAsync(ServerConnection connection)
    {
        await _videoLock.WaitAsync(CancellationToken.None).ConfigureAwait(false);
        try
        {
            // Si otra conexión ya tomó el control, el video sigue para ella.
            if (Interlocked.CompareExchange(ref _session, null, connection) != connection)
            {
                return;
            }

            await _backend.StopVideoAsync().ConfigureAwait(false);
            Log.Info($"Sesión de control terminada ({connection.Device.Name}).");
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            Log.Warn("No se pudo detener el video.", e);
        }
        finally
        {
            _videoLock.Release();
        }

        SessionChanged?.Invoke();
    }

    /// <summary>
    /// Paquete mágico para otra PC de la misma red (el celular lo pide cuando está fuera de casa y esta
    /// PC está encendida). Como máximo uno cada 2 segundos.
    /// </summary>
    private async Task WakeAsync(WakeMessage message, CancellationToken ct)
    {
        var now = Environment.TickCount64;
        if (now - Interlocked.Read(ref _lastWakeAt) < 2000 || !WakeOnLan.TryParseMac(message.Mac, out var mac))
        {
            return;
        }

        Interlocked.Exchange(ref _lastWakeAt, now);
        await WakeOnLan.SendAsync(mac, LanState.Subnets.Select(s => s.Broadcast), ct).ConfigureAwait(false);
        Log.Info("Se envió un paquete de encendido a pedido de un celular vinculado.");
    }

    private void OnFrame(VideoAccessUnit unit)
    {
        if (Volatile.Read(ref _session) is { } session && session.Queue.EnqueueVideo(unit))
        {
            _backend.RequestKeyFrame();
        }
    }

    private void OnCursor(int x, int y, bool visible) =>
        Volatile.Read(ref _session)?.Queue.EnqueueCursor(SessionPayloads.Cursor(x, y, visible));

    private void OnVideoConfig(VideoConfigMessage config) =>
        Volatile.Read(ref _session)?.Queue.EnqueueControl(MessageType.VideoConfig, ProtocolJson.Serialize(config));

    /// <summary>Corta las conexiones de celulares que ya no están vinculados.</summary>
    private void DisconnectUnpaired()
    {
        lock (_lock)
        {
            foreach (var connection in _connections)
            {
                if (_devices.FindByFingerprint(connection.Device.CertificateSha256) is null)
                {
                    connection.Close(ByeReasons.Unpaired);
                }
            }
        }
    }

    private void Register(ServerConnection connection)
    {
        lock (_lock)
        {
            _connections.Add(connection);
        }
    }

    private void Unregister(ServerConnection connection)
    {
        lock (_lock)
        {
            _connections.Remove(connection);
        }
    }

    private sealed class ServerConnection(PairedDevice device, bool remote, CancellationToken serverToken) : IDisposable
    {
        private readonly CancellationTokenSource _cts = CancellationTokenSource.CreateLinkedTokenSource(serverToken);

        public PairedDevice Device { get; } = device;

        public bool Remote { get; } = remote;

        public DateTimeOffset StartedAt { get; } = DateTimeOffset.UtcNow;

        public OutgoingQueue Queue { get; } = new();

        public CancellationToken Token => _cts.Token;

        public int Monitor { get; set; }

        public int BitrateKbps { get; set; }

        public int Fps { get; set; }

        /// <summary>Manda BYE con el motivo y corta la conexión poco después.</summary>
        public void Close(string reason)
        {
            Queue.EnqueueControl(MessageType.Bye, ProtocolJson.Serialize(new ByeMessage(reason)));
            try
            {
                _cts.CancelAfter(TimeSpan.FromSeconds(1));
            }
            catch (ObjectDisposedException)
            {
            }
        }

        public void Cancel()
        {
            try
            {
                _cts.Cancel();
            }
            catch (ObjectDisposedException)
            {
            }
        }

        public void Dispose() => _cts.Dispose();
    }
}
