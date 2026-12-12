using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using WakeyWakey.Core.Protocol;
using WakeyWakey.Core.Video;
using WakeyWakey.Host.Agent;

namespace WakeyWakey.Host.Session;

/// <summary>
/// Lado del servicio: inicia el agente en la sesión de consola y le reenvía todo por una tubería que
/// solo SYSTEM puede abrir. Si el agente termina (cambio de sesión, cierre de sesión), lo relanza y
/// retoma el video con los mismos parámetros.
/// </summary>
internal sealed class AgentSessionBackend : ISessionBackend
{
    private readonly string _executable;
    private readonly string _ffmpeg;
    private readonly CancellationTokenSource _cts = new();
    private readonly SemaphoreSlim _connectLock = new(1, 1);
    private NamedPipeServerStream? _pipe;
    private FrameWriter? _writer;
    private Task? _readLoop;
    private TaskCompletionSource<IReadOnlyList<MonitorInfo>>? _monitorsRequest;
    private StartVideoRequest? _video;

    public AgentSessionBackend(string executable, string ffmpeg)
    {
        _executable = executable;
        _ffmpeg = ffmpeg;
    }

    public event Action<VideoConfigMessage>? VideoConfigChanged;

    public event Action<VideoAccessUnit>? FrameReady;

    public event Action<int, int, bool>? CursorMoved;

    public async Task<IReadOnlyList<MonitorInfo>> GetMonitorsAsync(CancellationToken ct)
    {
        await EnsureAgentAsync(ct).ConfigureAwait(false);
        var request = new TaskCompletionSource<IReadOnlyList<MonitorInfo>>(TaskCreationOptions.RunContinuationsAsynchronously);
        _monitorsRequest = request;
        await SendAsync(AgentProtocol.GetMonitors, [], ct).ConfigureAwait(false);
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromSeconds(5));
        return await request.Task.WaitAsync(timeout.Token).ConfigureAwait(false);
    }

    public async Task StartVideoAsync(int monitor, int bitrateKbps, int fps, CancellationToken ct)
    {
        _video = new StartVideoRequest(monitor, bitrateKbps, fps);
        await EnsureAgentAsync(ct).ConfigureAwait(false);
        await SendAsync(AgentProtocol.StartVideo, HostJson.Serialize(_video), ct).ConfigureAwait(false);
    }

    public async Task StopVideoAsync()
    {
        _video = null;
        await SendAsync(AgentProtocol.StopVideo, [], CancellationToken.None).ConfigureAwait(false);
    }

    public void RequestKeyFrame() => _ = SendAsync(MessageType.RequestKeyFrame, [], CancellationToken.None);

    public void Inject(InputEvent input)
    {
        var (type, payload) = InputCodec.Encode(input);
        _ = SendAsync(type, payload, CancellationToken.None);
    }

    public async ValueTask DisposeAsync()
    {
        await _cts.CancelAsync().ConfigureAwait(false);
        ClosePipe();
        if (_readLoop is not null)
        {
            await Task.WhenAny(_readLoop, Task.Delay(2000)).ConfigureAwait(false);
        }

        _cts.Dispose();
    }

    private async Task SendAsync(MessageType type, byte[] payload, CancellationToken ct)
    {
        var writer = _writer;
        if (writer is null)
        {
            return;
        }

        try
        {
            await writer.WriteAsync(type, payload, ct).ConfigureAwait(false);
        }
        catch (Exception e) when (e is IOException or ObjectDisposedException or OperationCanceledException)
        {
            // El bucle de lectura detecta la caída del agente y lo relanza.
        }
    }

    /// <summary>Inicia el agente si no está conectado y espera a que se presente con su token.</summary>
    private async Task EnsureAgentAsync(CancellationToken ct)
    {
        await _connectLock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            if (_pipe is { IsConnected: true })
            {
                return;
            }

            ClosePipe();
            var name = "WakeyWakey.Agent." + Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(8));
            var token = Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(32));
            var pipe = NamedPipeServerStreamAcl.Create(
                name, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous,
                1 << 20, 1 << 16, SystemOnly());

            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct, _cts.Token);
            timeout.CancelAfter(TimeSpan.FromSeconds(15));
            int? pid = null;
            while (pid is null)
            {
                pid = AgentLauncher.Launch(_executable, $"agent --pipe {name} --token {token} --ffmpeg \"{_ffmpeg}\"");
                if (pid is null)
                {
                    // Sin sesión de consola (la PC está arrancando): se espera.
                    await Task.Delay(500, timeout.Token).ConfigureAwait(false);
                }
            }

            await pipe.WaitForConnectionAsync(timeout.Token).ConfigureAwait(false);
            var hello = await FrameCodec.ReadAsync(pipe, 1024, timeout.Token).ConfigureAwait(false);
            var helloToken = hello is { Type: AgentProtocol.Hello } h ? Encoding.UTF8.GetString(h.Payload.Span) : null;
            if (helloToken is null ||
                !CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(helloToken), Encoding.UTF8.GetBytes(token)))
            {
                await pipe.DisposeAsync().ConfigureAwait(false);
                throw new InvalidOperationException("El agente no se identificó correctamente.");
            }

            _pipe = pipe;
            _writer = new FrameWriter(pipe);
            _readLoop = Task.Run(() => ReadLoopAsync(pipe), CancellationToken.None);
        }
        finally
        {
            _connectLock.Release();
        }
    }

    private async Task ReadLoopAsync(NamedPipeServerStream pipe)
    {
        var ct = _cts.Token;
        try
        {
            while (!ct.IsCancellationRequested)
            {
                var frame = await FrameCodec.ReadAsync(pipe, ProtocolConstants.MaxServerPayload, ct).ConfigureAwait(false);
                if (frame is null)
                {
                    break;
                }

                var payload = frame.Value.Payload.Span;
                switch (frame.Value.Type)
                {
                    case MessageType.VideoFrame:
                        FrameReady?.Invoke(SessionPayloads.ParseVideoFrame(payload));
                        break;
                    case MessageType.Cursor:
                        var (x, y, visible) = SessionPayloads.ParseCursor(payload);
                        CursorMoved?.Invoke(x, y, visible);
                        break;
                    case MessageType.VideoConfig:
                        VideoConfigChanged?.Invoke(ProtocolJson.Deserialize<VideoConfigMessage>(payload));
                        break;
                    case MessageType.Monitors:
                        _monitorsRequest?.TrySetResult(ProtocolJson.Deserialize<List<MonitorInfo>>(payload));
                        break;
                }
            }
        }
        catch (Exception e) when (e is IOException or OperationCanceledException or ObjectDisposedException
            or InvalidDataException)
        {
        }

        if (ct.IsCancellationRequested)
        {
            return;
        }

        // El agente terminó (por ejemplo, se inició o cerró sesión). Se relanza y se retoma el video.
        Log.Info("El agente se desconectó; se relanza.");
        ClosePipe();
        await Task.Delay(300, CancellationToken.None).ConfigureAwait(false);
        var video = _video;
        if (video is null)
        {
            return;
        }

        try
        {
            await StartVideoAsync(video.Monitor, video.BitrateKbps, video.Fps, ct).ConfigureAwait(false);
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            Log.Warn("No se pudo relanzar el agente.", e);
        }
    }

    private void ClosePipe()
    {
        _writer?.Dispose();
        _writer = null;
        _pipe?.Dispose();
        _pipe = null;
    }

    /// <summary>Solo SYSTEM puede abrir la tubería del agente.</summary>
    private static PipeSecurity SystemOnly()
    {
        var security = new PipeSecurity();
        security.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null), PipeAccessRights.FullControl,
            AccessControlType.Allow));
        return security;
    }
}
