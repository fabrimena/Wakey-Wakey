using System.Net;
using System.Net.Sockets;
using WakeyWakey.Core.Network;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Host.Server;

/// <summary>
/// Responde a la pregunta por difusión "¿qué PCs hay?" del celular. Solo responde a direcciones de
/// la misma red local y con un límite de respuestas por segundo, para no servir de amplificador.
/// </summary>
internal sealed class DiscoveryResponder(Func<DiscoveryResponse> describe) : IDisposable
{
    private const int MaxRepliesPerSecond = 20;
    private UdpClient? _udp;
    private long _windowStart;
    private int _repliesInWindow;

    public async Task RunAsync(CancellationToken ct)
    {
        using var udp = new UdpClient(AddressFamily.InterNetwork);
        _udp = udp;
        // Uso exclusivo: otro programa no puede escuchar en el mismo puerto y responder por esta PC.
        udp.ExclusiveAddressUse = true;
        udp.Client.Bind(new IPEndPoint(IPAddress.Any, ProtocolConstants.DiscoveryPort));
        Log.Info($"Descubrimiento escuchando en UDP {ProtocolConstants.DiscoveryPort}.");

        while (!ct.IsCancellationRequested)
        {
            UdpReceiveResult received;
            try
            {
                received = await udp.ReceiveAsync(ct).ConfigureAwait(false);
            }
            catch (SocketException)
            {
                // ICMP "puerto inalcanzable" de una respuesta anterior: se ignora.
                continue;
            }

            if (!received.Buffer.AsSpan().SequenceEqual(ProtocolConstants.DiscoveryRequest) ||
                !AddressPolicy.IsSameLan(received.RemoteEndPoint.Address, LanState.Subnets) ||
                !TakeReplySlot())
            {
                continue;
            }

            var json = ProtocolJson.Serialize(describe());
            var reply = new byte[ProtocolConstants.DiscoveryResponsePrefix.Length + json.Length];
            ProtocolConstants.DiscoveryResponsePrefix.CopyTo(reply);
            json.CopyTo(reply.AsSpan(ProtocolConstants.DiscoveryResponsePrefix.Length));
            try
            {
                await udp.SendAsync(reply, received.RemoteEndPoint, ct).ConfigureAwait(false);
            }
            catch (SocketException)
            {
            }
        }
    }

    public void Dispose() => _udp?.Dispose();

    private bool TakeReplySlot()
    {
        var now = Environment.TickCount64;
        if (now - _windowStart >= 1000)
        {
            _windowStart = now;
            _repliesInWindow = 0;
        }

        return ++_repliesInWindow <= MaxRepliesPerSecond;
    }
}
