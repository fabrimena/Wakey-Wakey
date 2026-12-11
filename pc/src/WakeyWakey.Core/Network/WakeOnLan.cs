using System.Globalization;
using System.Net;
using System.Net.Sockets;

namespace WakeyWakey.Core.Network;

/// <summary>Paquete mágico de Wake-on-LAN: 6 bytes 0xFF seguidos de la MAC repetida 16 veces.</summary>
public static class WakeOnLan
{
    public const int PacketLength = 102;

    public static byte[] BuildPacket(ReadOnlySpan<byte> mac)
    {
        if (mac.Length != 6)
        {
            throw new ArgumentException("La MAC debe tener 6 bytes.", nameof(mac));
        }

        var packet = new byte[PacketLength];
        packet.AsSpan(0, 6).Fill(0xFF);
        for (var i = 0; i < 16; i++)
        {
            mac.CopyTo(packet.AsSpan(6 + (i * 6)));
        }

        return packet;
    }

    /// <summary>Acepta AA:BB:CC:DD:EE:FF, AA-BB-CC-DD-EE-FF o AABBCCDDEEFF.</summary>
    public static bool TryParseMac(string? text, out byte[] mac)
    {
        mac = [];
        if (string.IsNullOrWhiteSpace(text))
        {
            return false;
        }

        var hex = text.Replace(":", string.Empty).Replace("-", string.Empty).Trim();
        if (hex.Length != 12)
        {
            return false;
        }

        var bytes = new byte[6];
        for (var i = 0; i < 6; i++)
        {
            if (!byte.TryParse(hex.AsSpan(i * 2, 2), NumberStyles.HexNumber, CultureInfo.InvariantCulture, out bytes[i]))
            {
                return false;
            }
        }

        mac = bytes;
        return true;
    }

    public static string FormatMac(ReadOnlySpan<byte> mac) =>
        string.Join(':', mac.ToArray().Select(b => b.ToString("X2", CultureInfo.InvariantCulture)));

    /// <summary>Envía el paquete a la difusión general y a las difusiones indicadas.</summary>
    public static async Task SendAsync(ReadOnlyMemory<byte> mac, IEnumerable<IPAddress> broadcasts, CancellationToken ct)
    {
        var packet = BuildPacket(mac.Span);
        using var socket = new UdpClient(AddressFamily.InterNetwork) { EnableBroadcast = true };
        var targets = broadcasts.Append(IPAddress.Broadcast).Distinct();
        foreach (var target in targets)
        {
            // Se repite porque UDP no garantiza la entrega y el paquete es inofensivo.
            for (var i = 0; i < 3; i++)
            {
                await socket.SendAsync(packet, new IPEndPoint(target, 9), ct).ConfigureAwait(false);
                await socket.SendAsync(packet, new IPEndPoint(target, 7), ct).ConfigureAwait(false);
            }
        }
    }
}
