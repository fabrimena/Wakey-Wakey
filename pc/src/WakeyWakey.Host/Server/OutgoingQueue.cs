using WakeyWakey.Core.Protocol;
using WakeyWakey.Core.Video;

namespace WakeyWakey.Host.Server;

/// <summary>
/// Cola de salida de una conexión. Prioridad: mensajes de control, luego el cursor (solo el último)
/// y al final el video. Si la red no da abasto, se descartan fotogramas en lugar de acumular retraso:
/// se espera al siguiente fotograma clave y se pide uno.
/// </summary>
internal sealed class OutgoingQueue
{
    /// <summary>Fotogramas en espera como máximo (~50 ms a 60 fps).</summary>
    private const int MaxVideoFrames = 3;

    private readonly Lock _lock = new();
    private readonly Queue<(MessageType Type, byte[] Payload)> _control = new();
    private readonly Queue<byte[]> _video = new();
    private readonly SemaphoreSlim _signal = new(0);
    private byte[]? _cursor;
    private bool _waitingForKeyFrame = true;
    private bool _closing;

    public void EnqueueControl(MessageType type, byte[] payload)
    {
        lock (_lock)
        {
            if (_closing)
            {
                return;
            }

            _control.Enqueue((type, payload));
            _closing = type == MessageType.Bye;
        }

        _signal.Release();
    }

    public void EnqueueCursor(byte[] payload)
    {
        lock (_lock)
        {
            _cursor = payload;
        }

        _signal.Release();
    }

    /// <returns>true si hay que pedir un fotograma clave al codificador.</returns>
    public bool EnqueueVideo(VideoAccessUnit unit)
    {
        lock (_lock)
        {
            if (_closing)
            {
                return false;
            }

            if (unit.KeyFrame)
            {
                // Un fotograma clave deja obsoletos a los que esperaban: se manda solo el nuevo.
                _video.Clear();
                _waitingForKeyFrame = false;
            }
            else if (_waitingForKeyFrame)
            {
                // Sin el fotograma clave el celular no puede decodificar: se pide (el capturador limita a 1 por segundo).
                return true;
            }
            else if (_video.Count >= MaxVideoFrames)
            {
                _video.Clear();
                _waitingForKeyFrame = true;
                return true;
            }

            _video.Enqueue(SessionPayloads.VideoFrame(unit));
        }

        _signal.Release();
        return false;
    }

    /// <summary>Al empezar o reiniciar el video se descarta lo viejo hasta el próximo fotograma clave.</summary>
    public void ResetVideo()
    {
        lock (_lock)
        {
            _video.Clear();
            _waitingForKeyFrame = true;
        }
    }

    /// <summary>Escribe hasta que se envíe un BYE, falle la conexión o se cancele.</summary>
    public async Task RunAsync(Stream stream, CancellationToken ct)
    {
        while (true)
        {
            await _signal.WaitAsync(ct).ConfigureAwait(false);
            while (TryDequeue(out var type, out var payload))
            {
                await FrameCodec.WriteAsync(stream, type, payload, ct).ConfigureAwait(false);
                await stream.FlushAsync(ct).ConfigureAwait(false);
                if (type == MessageType.Bye)
                {
                    return;
                }
            }
        }
    }

    private bool TryDequeue(out MessageType type, out byte[] payload)
    {
        lock (_lock)
        {
            if (_control.TryDequeue(out var control))
            {
                (type, payload) = control;
                return true;
            }

            if (_cursor is { } cursor)
            {
                _cursor = null;
                (type, payload) = (MessageType.Cursor, cursor);
                return true;
            }

            if (_video.TryDequeue(out var video))
            {
                (type, payload) = (MessageType.VideoFrame, video);
                return true;
            }

            (type, payload) = (default, []);
            return false;
        }
    }
}
