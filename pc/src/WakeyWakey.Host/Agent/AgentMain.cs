using System.Diagnostics;
using System.IO.Pipes;
using System.Text;
using WakeyWakey.Core.Protocol;
using WakeyWakey.Host.Native;
using WakeyWakey.Host.Session;

namespace WakeyWakey.Host.Agent;

/// <summary>
/// El agente corre como SYSTEM dentro de la sesión del usuario (lo inicia el servicio). Es el único que
/// puede capturar la pantalla, incluida la de inicio de sesión, e inyectar entrada. Se comunica con el
/// servicio por una tubería con nombre y termina si cambia la sesión de consola o se cierra la tubería.
/// </summary>
internal static class AgentMain
{
    public static async Task<int> RunAsync(string pipeName, string token, string ffmpeg)
    {
        using var cts = new CancellationTokenSource();
        var ct = cts.Token;

        // CurrentUserOnly: la tubería tiene que ser de SYSTEM, así nadie puede hacerse pasar por el servicio.
        await using var pipe = new NamedPipeClientStream(
            ".", pipeName, PipeDirection.InOut, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
        await pipe.ConnectAsync(10_000, ct).ConfigureAwait(false);
        using var writer = new FrameWriter(pipe);
        await writer.WriteAsync(AgentProtocol.Hello, Encoding.UTF8.GetBytes(token), ct).ConfigureAwait(false);

        await using var backend = new LocalSessionBackend(ffmpeg, followInputDesktop: true);
        backend.VideoConfigChanged += config => Send(writer, MessageType.VideoConfig, ProtocolJson.Serialize(config), ct);
        backend.FrameReady += unit => Send(writer, MessageType.VideoFrame, SessionPayloads.VideoFrame(unit), ct);
        backend.CursorMoved += (x, y, visible) => Send(writer, MessageType.Cursor, SessionPayloads.Cursor(x, y, visible), ct);

        _ = WatchSessionAsync(cts);

        try
        {
            while (!ct.IsCancellationRequested)
            {
                var frame = await FrameCodec.ReadAsync(pipe, ProtocolConstants.MaxClientPayload, ct).ConfigureAwait(false);
                if (frame is null)
                {
                    break;
                }

                var (type, payload) = (frame.Value.Type, frame.Value.Payload);
                if (InputCodec.TryDecode(type, payload.Span, out var input) && input is not null)
                {
                    backend.Inject(input);
                    continue;
                }

                switch (type)
                {
                    case AgentProtocol.StartVideo:
                        var request = HostJson.Deserialize<StartVideoRequest>(payload.Span);
                        await backend.StartVideoAsync(request.Monitor, request.BitrateKbps, request.Fps, ct)
                            .ConfigureAwait(false);
                        break;
                    case AgentProtocol.StopVideo:
                        await backend.StopVideoAsync().ConfigureAwait(false);
                        break;
                    case MessageType.RequestKeyFrame:
                        backend.RequestKeyFrame();
                        break;
                    case AgentProtocol.GetMonitors:
                        var monitors = await backend.GetMonitorsAsync(ct).ConfigureAwait(false);
                        await writer.WriteAsync(MessageType.Monitors, ProtocolJson.Serialize(monitors.ToList()), ct)
                            .ConfigureAwait(false);
                        break;
                }
            }
        }
        catch (Exception e) when (e is IOException or OperationCanceledException or ObjectDisposedException)
        {
            // El servicio cerró la tubería o la sesión cambió.
        }

        return 0;
    }

    private static void Send(FrameWriter writer, MessageType type, byte[] payload, CancellationToken ct)
    {
        try
        {
            writer.WriteAsync(type, payload, ct).AsTask().GetAwaiter().GetResult();
        }
        catch (Exception e) when (e is IOException or ObjectDisposedException or OperationCanceledException)
        {
        }
    }

    /// <summary>Si la sesión de consola ya no es la de este proceso, termina para que el servicio lo relance.</summary>
    private static async Task WatchSessionAsync(CancellationTokenSource cts)
    {
        var mine = (uint)Process.GetCurrentProcess().SessionId;
        while (!cts.IsCancellationRequested)
        {
            await Task.Delay(1000).ConfigureAwait(false);
            var active = Win32.WTSGetActiveConsoleSessionId();
            if (active != Win32.NoActiveSession && active != mine)
            {
                Log.Info($"La sesión de consola cambió ({mine} → {active}). El agente termina.");
                await cts.CancelAsync().ConfigureAwait(false);
                return;
            }
        }
    }
}
