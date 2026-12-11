using System.Diagnostics;
using System.Text;
using WakeyWakey.Core.Video;
using WakeyWakey.Host.Native;

namespace WakeyWakey.Host.Capture;

/// <summary>
/// Captura y comprime la pantalla con FFmpeg y entrega fotogramas H.264. Si el escritorio que recibe
/// la entrada cambia (inicio de sesión, bloqueo, UAC), reinicia FFmpeg en el escritorio nuevo, porque
/// Desktop Duplication solo puede capturar el escritorio al que pertenece el proceso.
/// </summary>
internal sealed class ScreenCapturer : IDisposable
{
    private static readonly TimeSpan MinRestartInterval = TimeSpan.FromSeconds(1);

    private readonly string _ffmpeg;
    private readonly bool _followInputDesktop;
    private readonly Lock _lock = new();
    private CaptureSettings? _settings;
    private CancellationTokenSource? _runCts;
    private Task? _runTask;
    private NativeProcess? _current;
    private readonly Stopwatch _sinceStart = new();

    public ScreenCapturer(string ffmpegPath, bool followInputDesktop)
    {
        _ffmpeg = ffmpegPath;
        _followInputDesktop = followInputDesktop;
    }

    public event Action<VideoAccessUnit>? FrameReady;

    /// <summary>FFmpeg se (re)inició: el siguiente fotograma es clave.</summary>
    public event Action? Restarted;

    public void Start(CaptureSettings settings)
    {
        lock (_lock)
        {
            _settings = settings.Normalized();
            if (_runTask is null || _runTask.IsCompleted)
            {
                _runCts = new CancellationTokenSource();
                var ct = _runCts.Token;
                _runTask = Task.Factory.StartNew(
                    () => RunAsync(ct), ct, TaskCreationOptions.LongRunning, TaskScheduler.Default).Unwrap();
            }
            else
            {
                KillCurrent();
            }
        }
    }

    /// <summary>
    /// Reinicia FFmpeg para obtener un fotograma clave enseguida (el celular perdió fotogramas o acaba
    /// de crear su decodificador). Se limita para no reiniciar en cadena.
    /// </summary>
    public void RequestKeyFrame()
    {
        lock (_lock)
        {
            if (_sinceStart.Elapsed >= MinRestartInterval)
            {
                KillCurrent();
            }
        }
    }

    public void Stop()
    {
        Task? task;
        lock (_lock)
        {
            _runCts?.Cancel();
            KillCurrent();
            task = _runTask;
            _runTask = null;
        }

        try
        {
            task?.Wait(TimeSpan.FromSeconds(3));
        }
        catch (AggregateException)
        {
        }
    }

    public void Dispose() => Stop();

    private void KillCurrent() => _current?.Kill();

    private async Task RunAsync(CancellationToken ct)
    {
        var failures = 0;
        while (!ct.IsCancellationRequested)
        {
            CaptureSettings settings;
            lock (_lock)
            {
                settings = _settings!;
            }

            var desktop = _followInputDesktop ? Win32.GetInputDesktopName() : null;
            var commandLine = FfmpegArguments.ToCommandLine(_ffmpeg, FfmpegArguments.Build(settings));
            var started = Stopwatch.StartNew();
            var producedFrames = false;
            try
            {
                using var process = NativeProcess.Start(commandLine, desktop is null ? null : $"winsta0\\{desktop}");
                lock (_lock)
                {
                    _current = process;
                    _sinceStart.Restart();
                }

                Restarted?.Invoke();
                var errors = ReadErrorsAsync(process.Error);
                if (_followInputDesktop)
                {
                    _ = WatchDesktopAsync(desktop, process, ct);
                }

                var demuxer = new FlvDemuxer(process.Output);
                while (!ct.IsCancellationRequested)
                {
                    var unit = await demuxer.ReadAsync(ct).ConfigureAwait(false);
                    if (unit is null)
                    {
                        break;
                    }

                    producedFrames = true;
                    FrameReady?.Invoke(unit);
                }

                process.Kill();
                var message = await errors.ConfigureAwait(false);
                if (!ct.IsCancellationRequested && !producedFrames && message.Length > 0)
                {
                    Log.Warn($"FFmpeg terminó sin video: {message}");
                }
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch (Exception e) when (e is IOException or InvalidDataException or System.ComponentModel.Win32Exception)
            {
                Log.Warn("La captura se interrumpió.", e);
            }
            finally
            {
                lock (_lock)
                {
                    _current = null;
                }
            }

            // Si FFmpeg falla enseguida (por ejemplo, durante un cambio de escritorio), se espera un poco
            // más cada vez para no saturar la CPU.
            failures = producedFrames || started.Elapsed > TimeSpan.FromSeconds(5) ? 0 : failures + 1;
            var delay = TimeSpan.FromMilliseconds(Math.Min(3000, 100 * (1 << Math.Min(failures, 5))));
            try
            {
                await Task.Delay(failures == 0 ? TimeSpan.FromMilliseconds(50) : delay, ct).ConfigureAwait(false);
            }
            catch (OperationCanceledException)
            {
                break;
            }
        }
    }

    /// <summary>Si cambia el escritorio de entrada, termina FFmpeg para relanzarlo en el nuevo.</summary>
    private static Task WatchDesktopAsync(string? desktop, NativeProcess process, CancellationToken ct) =>
        Task.Run(async () =>
        {
            while (!ct.IsCancellationRequested && !process.Process.HasExited)
            {
                await Task.Delay(250, ct).ConfigureAwait(false);
                var now = Win32.GetInputDesktopName();
                if (now is not null && !string.Equals(now, desktop, StringComparison.OrdinalIgnoreCase))
                {
                    Log.Info($"Cambio de escritorio: {desktop} → {now}. Se reinicia la captura.");
                    process.Kill();
                    return;
                }
            }
        }, ct).ContinueWith(_ => { }, TaskScheduler.Default);

    private static async Task<string> ReadErrorsAsync(Stream error)
    {
        var text = new StringBuilder();
        var buffer = new byte[4096];
        try
        {
            int read;
            while ((read = await error.ReadAsync(buffer).ConfigureAwait(false)) > 0)
            {
                if (text.Length < 4000)
                {
                    text.Append(Encoding.UTF8.GetString(buffer, 0, read));
                }
            }
        }
        catch (IOException)
        {
        }
        catch (ObjectDisposedException)
        {
        }

        return text.ToString().Trim();
    }
}
