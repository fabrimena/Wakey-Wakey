using System.Net;
using System.Net.Sockets;
using WakeyWakey.Core.Network;
using WakeyWakey.Core.Pairing;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Host.Server;

/// <summary>
/// Puerto de vinculación. Solo está abierto mientras la PC muestra un PIN y solo atiende a celulares
/// de la misma red local (nunca por Tailscale ni desde internet).
/// </summary>
internal sealed class PairingListener : IDisposable
{
    private static readonly TimeSpan ConnectionTimeout = TimeSpan.FromSeconds(30);

    private readonly PairingWindow _window;
    private readonly PairingServerHandler _handler;
    private readonly bool _allowLoopback;
    private readonly Lock _lock = new();
    private TcpListener? _listener;
    private CancellationTokenSource? _cts;

    public PairingListener(PairingWindow window, PairingServerHandler handler, bool allowLoopback)
    {
        _window = window;
        _handler = handler;
        _allowLoopback = allowLoopback;
        _window.Changed += OnWindowChanged;
    }

    public bool IsListening
    {
        get
        {
            lock (_lock)
            {
                return _listener is not null;
            }
        }
    }

    public void Dispose()
    {
        _window.Changed -= OnWindowChanged;
        Stop();
    }

    private void OnWindowChanged(PairingStatus status)
    {
        if (status.Open)
        {
            Start();
        }
        else
        {
            Stop();
        }
    }

    private void Start()
    {
        lock (_lock)
        {
            if (_listener is not null)
            {
                return;
            }

            var listener = new TcpListener(IPAddress.Any, ProtocolConstants.PairingPort) { ExclusiveAddressUse = true };
            try
            {
                listener.Start(backlog: 4);
            }
            catch (SocketException e)
            {
                Log.Error($"No se pudo abrir el puerto de vinculación {ProtocolConstants.PairingPort}.", e);
                _window.Close("No se pudo abrir el puerto de vinculación.");
                return;
            }

            _listener = listener;
            _cts = new CancellationTokenSource();
            _ = AcceptLoopAsync(listener, _cts.Token);
            Log.Info("Vinculación abierta.");
        }
    }

    private void Stop()
    {
        lock (_lock)
        {
            if (_listener is null)
            {
                return;
            }

            _cts?.Cancel();
            _cts?.Dispose();
            _cts = null;
            _listener.Stop();
            _listener = null;
            Log.Info("Vinculación cerrada.");
        }
    }

    private async Task AcceptLoopAsync(TcpListener listener, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            TcpClient client;
            try
            {
                client = await listener.AcceptTcpClientAsync(ct).ConfigureAwait(false);
            }
            catch (Exception e) when (e is OperationCanceledException or ObjectDisposedException or SocketException)
            {
                return;
            }

            _ = Task.Run(() => HandleAsync(client, ct), CancellationToken.None);
        }
    }

    private async Task HandleAsync(TcpClient client, CancellationToken listenerToken)
    {
        using (client)
        {
            client.NoDelay = true;
            var remote = ((IPEndPoint)client.Client.RemoteEndPoint!).Address;
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(listenerToken);
            timeout.CancelAfter(ConnectionTimeout);
            var ct = timeout.Token;
            var stream = client.GetStream();
            try
            {
                if (!IsAllowed(remote))
                {
                    Log.Warn($"Intento de vinculación desde fuera de la red local ({Mask(remote)}); rechazado.");
                    // Se lee el saludo antes de responder para que el rechazo llegue antes del cierre.
                    await FrameCodec.ReadAsync(stream, 1024, ct).ConfigureAwait(false);
                    await FrameCodec.WriteAsync(stream, MessageType.PairReject,
                        ProtocolJson.Serialize(new PairReject(PairRejectReasons.NotLan, 0)), ct).ConfigureAwait(false);
                    return;
                }

                var outcome = await _handler.HandleAsync(stream, ct).ConfigureAwait(false);
                Log.Info($"Vinculación desde {Mask(remote)}: {outcome}.");
            }
            catch (Exception e) when (e is IOException or OperationCanceledException or InvalidDataException
                or EndOfStreamException or PairingException or SocketException
                or System.Security.Cryptography.CryptographicException)
            {
                Log.Info($"Vinculación interrumpida ({e.GetType().Name}).");
            }
        }
    }

    private bool IsAllowed(IPAddress remote)
    {
        var address = AddressPolicy.Normalize(remote);
        if (IPAddress.IsLoopback(address))
        {
            return _allowLoopback;
        }

        return !AddressPolicy.IsTailscale(address) && AddressPolicy.IsSameLan(address, NetworkInventory.GetLanSubnets());
    }

    /// <summary>En el registro no se guardan direcciones completas.</summary>
    internal static string Mask(IPAddress address)
    {
        var bytes = AddressPolicy.Normalize(address).GetAddressBytes();
        return bytes.Length == 4 ? $"{bytes[0]}.{bytes[1]}.x.{bytes[3]}" : "IPv6";
    }
}
