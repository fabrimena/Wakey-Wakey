using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Core.Network;

/// <summary>Una subred IPv4 local: dirección de la interfaz y su prefijo.</summary>
public readonly record struct LocalSubnet(IPAddress Address, int PrefixLength)
{
    public IPAddress Broadcast => AddressPolicy.BroadcastOf(Address, PrefixLength);

    public bool Contains(IPAddress other) => AddressPolicy.InSubnet(other, Address, PrefixLength);
}

/// <summary>Reglas sobre direcciones: qué cuenta como red local y qué es Tailscale.</summary>
public static class AddressPolicy
{
    private static readonly IPAddress TailscaleV4 = IPAddress.Parse("100.64.0.0");
    private static readonly IPAddress TailscaleV6 = IPAddress.Parse("fd7a:115c:a1e0::");

    /// <summary>Tailscale asigna direcciones de 100.64.0.0/10 (CGNAT) y fd7a:115c:a1e0::/48.</summary>
    public static bool IsTailscale(IPAddress address)
    {
        address = Normalize(address);
        return address.AddressFamily == AddressFamily.InterNetwork
            ? InSubnet(address, TailscaleV4, 10)
            : InSubnet(address, TailscaleV6, 48);
    }

    public static IPAddress Normalize(IPAddress address) =>
        address.IsIPv4MappedToIPv6 ? address.MapToIPv4() : address;

    public static bool InSubnet(IPAddress address, IPAddress network, int prefixLength)
    {
        address = Normalize(address);
        network = Normalize(network);
        if (address.AddressFamily != network.AddressFamily)
        {
            return false;
        }

        var a = address.GetAddressBytes();
        var n = network.GetAddressBytes();
        var fullBytes = prefixLength / 8;
        for (var i = 0; i < fullBytes; i++)
        {
            if (a[i] != n[i])
            {
                return false;
            }
        }

        var remainingBits = prefixLength % 8;
        if (remainingBits == 0)
        {
            return true;
        }

        var mask = (byte)(0xFF << (8 - remainingBits));
        return (a[fullBytes] & mask) == (n[fullBytes] & mask);
    }

    public static IPAddress BroadcastOf(IPAddress address, int prefixLength)
    {
        var bytes = Normalize(address).GetAddressBytes();
        var value = (uint)(bytes[0] << 24 | bytes[1] << 16 | bytes[2] << 8 | bytes[3]);
        var hostMask = prefixLength >= 32 ? 0u : uint.MaxValue >> prefixLength;
        var broadcast = value | hostMask;
        return new IPAddress([(byte)(broadcast >> 24), (byte)(broadcast >> 16), (byte)(broadcast >> 8), (byte)broadcast]);
    }

    /// <summary>
    /// Vincular solo se permite desde la misma red local: IPv4 dentro de una subred de una interfaz
    /// Ethernet o Wi-Fi de la PC, y nunca desde Tailscale ni loopback.
    /// </summary>
    public static bool IsSameLan(IPAddress remote, IEnumerable<LocalSubnet> subnets)
    {
        remote = Normalize(remote);
        return remote.AddressFamily == AddressFamily.InterNetwork
            && !IsTailscale(remote)
            && !IPAddress.IsLoopback(remote)
            && subnets.Any(s => s.Contains(remote));
    }

    /// <summary>La conexión de control acepta la red local, Tailscale y (para desarrollo) loopback.</summary>
    public static bool IsAllowedControlPeer(IPAddress remote, IEnumerable<LocalSubnet> subnets, bool allowLoopback)
    {
        remote = Normalize(remote);
        return IsTailscale(remote)
            || (allowLoopback && IPAddress.IsLoopback(remote))
            || (remote.AddressFamily == AddressFamily.InterNetwork && subnets.Any(s => s.Contains(remote)));
    }
}

/// <summary>Lee las interfaces de red de la PC.</summary>
public static class NetworkInventory
{
    /// <summary>Interfaces Ethernet y Wi-Fi activas con IPv4 que no son de Tailscale.</summary>
    public static IReadOnlyList<LanEndpoint> GetLanEndpoints()
    {
        var result = new List<LanEndpoint>();
        foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (nic.OperationalStatus != OperationalStatus.Up ||
                nic.NetworkInterfaceType is not (NetworkInterfaceType.Ethernet or NetworkInterfaceType.Wireless80211
                    or NetworkInterfaceType.GigabitEthernet or NetworkInterfaceType.FastEthernetT))
            {
                continue;
            }

            var mac = nic.GetPhysicalAddress().GetAddressBytes();
            if (mac.Length != 6 || mac.All(b => b == 0))
            {
                continue;
            }

            foreach (var unicast in nic.GetIPProperties().UnicastAddresses)
            {
                var address = unicast.Address;
                if (address.AddressFamily != AddressFamily.InterNetwork || IPAddress.IsLoopback(address) ||
                    AddressPolicy.IsTailscale(address) || IsLinkLocal(address))
                {
                    continue;
                }

                var subnet = new LocalSubnet(address, unicast.PrefixLength);
                result.Add(new LanEndpoint(
                    address.ToString(), unicast.PrefixLength, subnet.Broadcast.ToString(), WakeOnLan.FormatMac(mac)));
            }
        }

        return result;
    }

    public static IReadOnlyList<LocalSubnet> GetLanSubnets() =>
        [.. GetLanEndpoints().Select(e => new LocalSubnet(IPAddress.Parse(e.Address), e.PrefixLength))];

    /// <summary>Dirección IPv4 de Tailscale de esta PC, si Tailscale está activo.</summary>
    public static string? GetTailscaleAddress()
    {
        foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (nic.OperationalStatus != OperationalStatus.Up)
            {
                continue;
            }

            foreach (var unicast in nic.GetIPProperties().UnicastAddresses)
            {
                if (unicast.Address.AddressFamily == AddressFamily.InterNetwork &&
                    AddressPolicy.IsTailscale(unicast.Address))
                {
                    return unicast.Address.ToString();
                }
            }
        }

        return null;
    }

    private static bool IsLinkLocal(IPAddress address)
    {
        var b = address.GetAddressBytes();
        return b[0] == 169 && b[1] == 254;
    }
}
