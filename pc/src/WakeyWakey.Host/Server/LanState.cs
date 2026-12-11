using WakeyWakey.Core.Network;

namespace WakeyWakey.Host.Server;

/// <summary>Subredes locales de la PC, releídas cada pocos segundos (la PC puede cambiar de red).</summary>
internal static class LanState
{
    private static readonly Lock Gate = new();
    private static IReadOnlyList<LocalSubnet> _subnets = [];
    private static long _readAt = -10_000;

    public static IReadOnlyList<LocalSubnet> Subnets
    {
        get
        {
            lock (Gate)
            {
                var now = Environment.TickCount64;
                if (now - _readAt > 5000)
                {
                    _subnets = NetworkInventory.GetLanSubnets();
                    _readAt = now;
                }

                return _subnets;
            }
        }
    }
}
