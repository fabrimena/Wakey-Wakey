using WakeyWakey.Core.Protocol;
using WakeyWakey.Core.Video;
using WakeyWakey.Host.Capture;

namespace WakeyWakey.Host.Session;

/// <summary>Captura, codifica e inyecta entrada en este mismo proceso (agente o modo de desarrollo).</summary>
internal sealed class LocalSessionBackend : ISessionBackend
{
    private static VideoEncoder? _detectedEncoder;
    private static readonly SemaphoreSlim DetectLock = new(1, 1);

    private readonly string _ffmpeg;
    private readonly bool _followInputDesktop;
    private readonly ScreenCapturer _capturer;
    private readonly InputInjector _input = new();
    private IReadOnlyList<MonitorInfoEx> _monitors = [];

    public LocalSessionBackend(string ffmpegPath, bool followInputDesktop)
    {
        _ffmpeg = ffmpegPath;
        _followInputDesktop = followInputDesktop;
        _capturer = new ScreenCapturer(ffmpegPath, followInputDesktop);
        _capturer.FrameReady += unit => FrameReady?.Invoke(unit);
        _input.CursorMoved += (x, y, visible) => CursorMoved?.Invoke(x, y, visible);
    }

    public event Action<VideoConfigMessage>? VideoConfigChanged;

    public event Action<VideoAccessUnit>? FrameReady;

    public event Action<int, int, bool>? CursorMoved;

    public Task<IReadOnlyList<MonitorInfo>> GetMonitorsAsync(CancellationToken ct)
    {
        _monitors = MonitorEnumerator.Enumerate();
        return Task.FromResult<IReadOnlyList<MonitorInfo>>([.. _monitors.Select(m => m.ToProtocol())]);
    }

    public async Task StartVideoAsync(int monitor, int bitrateKbps, int fps, CancellationToken ct)
    {
        if (_monitors.Count == 0)
        {
            _monitors = MonitorEnumerator.Enumerate();
        }

        var selected = _monitors.FirstOrDefault(m => m.Index == monitor) ?? _monitors.FirstOrDefault();
        if (selected is null)
        {
            throw new InvalidOperationException("No hay pantallas para transmitir.");
        }

        var desktop = _followInputDesktop ? Native.Win32.GetInputDesktopName() : null;
        var encoder = await DetectEncoderAsync(_ffmpeg, desktop is null ? null : $@"winsta0\{desktop}", ct)
            .ConfigureAwait(false);
        var settings = new CaptureSettings(selected.Index, fps, bitrateKbps, encoder, selected.Rotation).Normalized();
        _input.Monitor = selected;
        _capturer.Start(settings);
        Log.Info($"Transmitiendo la pantalla {selected.Index} ({selected.Width}x{selected.Height}) con {encoder}, " +
            $"{settings.BitrateKbps} kbps a {settings.Fps} fps.");
        VideoConfigChanged?.Invoke(new VideoConfigMessage(
            "h264", selected.Width, selected.Height, selected.Index, settings.Fps, settings.BitrateKbps));
    }

    public Task StopVideoAsync()
    {
        _capturer.Stop();
        _input.ReleaseHeld();
        return Task.CompletedTask;
    }

    public void RequestKeyFrame() => _capturer.RequestKeyFrame();

    public void Inject(InputEvent input) => _input.Enqueue(input);

    public ValueTask DisposeAsync()
    {
        _capturer.Dispose();
        _input.Dispose();
        return ValueTask.CompletedTask;
    }

    /// <summary>
    /// Prueba los codificadores por hardware y se queda con el primero que funcione. Así la misma app
    /// sirve en una PC con AMD, con NVIDIA o sin ninguno de los dos.
    /// </summary>
    private static async Task<VideoEncoder> DetectEncoderAsync(string ffmpeg, string? desktop, CancellationToken ct)
    {
        if (_detectedEncoder is { } known)
        {
            return known;
        }

        await DetectLock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            if (_detectedEncoder is { } cached)
            {
                return cached;
            }

            foreach (var encoder in new[] { VideoEncoder.Amf, VideoEncoder.Nvenc })
            {
                if (await ProbeAsync(ffmpeg, encoder, desktop, ct).ConfigureAwait(false))
                {
                    _detectedEncoder = encoder;
                    return encoder;
                }
            }

            // No se guarda: si falló por un cambio de escritorio, la próxima sesión vuelve a probar.
            Log.Warn("No hay codificador por hardware disponible; se usa x264 (más uso de CPU).");
            return VideoEncoder.Software;
        }
        finally
        {
            DetectLock.Release();
        }
    }

    private static async Task<bool> ProbeAsync(string ffmpeg, VideoEncoder encoder, string? desktop, CancellationToken ct)
    {
        try
        {
            var command = FfmpegArguments.ToCommandLine(ffmpeg, FfmpegArguments.Probe(encoder));
            using var process = NativeProcess.Start(command, desktop);
            var errors = new StreamReader(process.Error).ReadToEndAsync(ct);
            _ = process.Output.CopyToAsync(Stream.Null, ct);
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeout.CancelAfter(TimeSpan.FromSeconds(10));
            await process.Process.WaitForExitAsync(timeout.Token).ConfigureAwait(false);
            if (process.Process.ExitCode == 0)
            {
                return true;
            }

            Log.Info($"El codificador {encoder} no está disponible: {(await errors.ConfigureAwait(false)).Trim()}");
            return false;
        }
        catch (Exception e) when (e is OperationCanceledException or System.ComponentModel.Win32Exception or IOException)
        {
            Log.Info($"El codificador {encoder} no respondió: {e.Message}");
            return false;
        }
    }
}
