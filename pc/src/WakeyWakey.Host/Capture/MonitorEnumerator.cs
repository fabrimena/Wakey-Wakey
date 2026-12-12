using Vortice.DXGI;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Host.Capture;

/// <summary>Una pantalla tal como la numera DXGI (el mismo índice que usa ddagrab).</summary>
/// <param name="Rotation">Giro configurado en Windows: 0, 90, 180 o 270 grados.</param>
internal sealed record MonitorInfoEx(
    int Index, string Name, int Left, int Top, int Width, int Height, bool Primary, int Rotation = 0)
{
    public MonitorInfo ToProtocol() => new(Index, Name, Width, Height, Primary);
}

internal static class MonitorEnumerator
{
    /// <summary>Pantallas conectadas a la tarjeta de video principal (la que usa ddagrab).</summary>
    public static IReadOnlyList<MonitorInfoEx> Enumerate()
    {
        var result = new List<MonitorInfoEx>();
        try
        {
            using var factory = DXGI.CreateDXGIFactory1<IDXGIFactory1>();
            if (factory.EnumAdapters1(0, out var adapter).Failure || adapter is null)
            {
                return result;
            }

            using (adapter)
            {
                for (uint i = 0; adapter.EnumOutputs(i, out var output).Success && output is not null; i++)
                {
                    using (output)
                    {
                        var description = output.Description;
                        if (!description.AttachedToDesktop)
                        {
                            continue;
                        }

                        var rect = description.DesktopCoordinates;
                        result.Add(new MonitorInfoEx(
                            (int)i,
                            description.DeviceName.TrimEnd('\0'),
                            rect.Left,
                            rect.Top,
                            rect.Right - rect.Left,
                            rect.Bottom - rect.Top,
                            rect.Left == 0 && rect.Top == 0,
                            description.Rotation switch
                            {
                                ModeRotation.Rotate90 => 90,
                                ModeRotation.Rotate180 => 180,
                                ModeRotation.Rotate270 => 270,
                                _ => 0,
                            }));
                    }
                }
            }
        }
        catch (Exception e) when (e is System.Runtime.InteropServices.COMException or SharpGen.Runtime.SharpGenException)
        {
            Log.Warn("No se pudieron listar las pantallas.", e);
        }

        return result;
    }
}
