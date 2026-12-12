using System.Buffers;
using System.Buffers.Binary;

namespace WakeyWakey.Core.Protocol;

/// <summary>Un mensaje del protocolo: tipo y cuerpo.</summary>
public readonly record struct Frame(MessageType Type, ReadOnlyMemory<byte> Payload);

/// <summary>
/// Formato de los mensajes: 1 byte de tipo, 3 bytes de longitud (big-endian) y el cuerpo.
/// </summary>
public static class FrameCodec
{
    public const int HeaderSize = 4;
    public const int MaxPayload = 0xFF_FFFF;

    public static void WriteHeader(Span<byte> destination, MessageType type, int length)
    {
        if ((uint)length > MaxPayload)
        {
            throw new ArgumentOutOfRangeException(nameof(length), "El mensaje supera el tamaño máximo.");
        }

        destination[0] = (byte)type;
        destination[1] = (byte)(length >> 16);
        destination[2] = (byte)(length >> 8);
        destination[3] = (byte)length;
    }

    public static (MessageType Type, int Length) ReadHeader(ReadOnlySpan<byte> header) =>
        ((MessageType)header[0], (header[1] << 16) | (header[2] << 8) | header[3]);

    /// <summary>
    /// Lee un mensaje completo. Devuelve null si la conexión se cerró limpiamente entre dos mensajes.
    /// </summary>
    /// <exception cref="InvalidDataException">El mensaje supera <paramref name="maxPayload"/>.</exception>
    /// <exception cref="EndOfStreamException">La conexión se cortó a mitad de un mensaje.</exception>
    public static async ValueTask<Frame?> ReadAsync(Stream stream, int maxPayload, CancellationToken ct)
    {
        var header = new byte[HeaderSize];
        var first = await stream.ReadAsync(header.AsMemory(0, HeaderSize), ct).ConfigureAwait(false);
        if (first == 0)
        {
            return null;
        }

        if (first < HeaderSize)
        {
            await stream.ReadExactlyAsync(header.AsMemory(first, HeaderSize - first), ct).ConfigureAwait(false);
        }

        var (type, length) = ReadHeader(header);
        if (length > maxPayload)
        {
            throw new InvalidDataException($"Mensaje de {length} bytes; el máximo es {maxPayload}.");
        }

        var payload = length == 0 ? [] : new byte[length];
        if (length > 0)
        {
            await stream.ReadExactlyAsync(payload, ct).ConfigureAwait(false);
        }

        return new Frame(type, payload);
    }

    /// <summary>
    /// Escribe cabecera y cuerpo en una sola llamada, para que TLS los mande en el mismo registro.
    /// </summary>
    public static async ValueTask WriteAsync(
        Stream stream, MessageType type, ReadOnlyMemory<byte> payload, CancellationToken ct)
    {
        var total = HeaderSize + payload.Length;
        var buffer = ArrayPool<byte>.Shared.Rent(total);
        try
        {
            WriteHeader(buffer, type, payload.Length);
            payload.Span.CopyTo(buffer.AsSpan(HeaderSize));
            await stream.WriteAsync(buffer.AsMemory(0, total), ct).ConfigureAwait(false);
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(buffer);
        }
    }

    public static ushort ReadUInt16(ReadOnlySpan<byte> span, int offset) =>
        BinaryPrimitives.ReadUInt16BigEndian(span[offset..]);

    public static short ReadInt16(ReadOnlySpan<byte> span, int offset) =>
        BinaryPrimitives.ReadInt16BigEndian(span[offset..]);
}

/// <summary>
/// Escribe mensajes en un stream desde varios hilos sin que se mezclen (video, cursor y respuestas).
/// </summary>
public sealed class FrameWriter(Stream stream) : IDisposable
{
    private readonly SemaphoreSlim _lock = new(1, 1);

    public async ValueTask WriteAsync(MessageType type, ReadOnlyMemory<byte> payload, CancellationToken ct)
    {
        await _lock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            await FrameCodec.WriteAsync(stream, type, payload, ct).ConfigureAwait(false);
            await stream.FlushAsync(ct).ConfigureAwait(false);
        }
        finally
        {
            _lock.Release();
        }
    }

    public void Dispose() => _lock.Dispose();
}
