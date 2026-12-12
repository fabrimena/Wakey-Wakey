using WakeyWakey.Core.Protocol;
using WakeyWakey.Core.Video;

namespace WakeyWakey.Host.Session;

/// <summary>
/// Lo que necesita una sesión de control remoto: pantallas, video y entrada. En modo servicio lo hace
/// un agente dentro de la sesión del usuario (el servicio vive en la sesión 0, que no ve la pantalla);
/// en modo de desarrollo se hace en el mismo proceso.
/// </summary>
internal interface ISessionBackend : IAsyncDisposable
{
    event Action<VideoConfigMessage>? VideoConfigChanged;

    event Action<VideoAccessUnit>? FrameReady;

    event Action<int, int, bool>? CursorMoved;

    Task<IReadOnlyList<MonitorInfo>> GetMonitorsAsync(CancellationToken ct);

    /// <summary>Empieza (o reinicia con otros parámetros) la transmisión de una pantalla.</summary>
    Task StartVideoAsync(int monitor, int bitrateKbps, int fps, CancellationToken ct);

    Task StopVideoAsync();

    void RequestKeyFrame();

    void Inject(InputEvent input);
}
