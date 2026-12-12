using System.Buffers.Binary;
using WakeyWakey.Core.Video;

namespace WakeyWakey.Core.Protocol;

/// <summary>Cuerpos binarios de los mensajes de video y cursor (PC → celular).</summary>
public static class SessionPayloads
{
    public const int VideoHeaderSize = 9;

    /// <summary>[flags: bit 0 = clave][marca de tiempo: u64 µs][H.264 Annex B].</summary>
    public static byte[] VideoFrame(VideoAccessUnit unit)
    {
        var payload = new byte[VideoHeaderSize + unit.AnnexB.Length];
        payload[0] = unit.KeyFrame ? (byte)1 : (byte)0;
        BinaryPrimitives.WriteInt64BigEndian(payload.AsSpan(1), unit.TimestampMs * 1000);
        unit.AnnexB.CopyTo(payload, VideoHeaderSize);
        return payload;
    }

    public static VideoAccessUnit ParseVideoFrame(ReadOnlySpan<byte> payload)
    {
        if (payload.Length <= VideoHeaderSize)
        {
            throw new InvalidDataException("Fotograma vacío.");
        }

        return new VideoAccessUnit(
            (payload[0] & 1) != 0,
            BinaryPrimitives.ReadInt64BigEndian(payload[1..]) / 1000,
            payload[VideoHeaderSize..].ToArray());
    }

    /// <summary>[x: u16][y: u16][visible: u8], en píxeles de la pantalla transmitida.</summary>
    public static byte[] Cursor(int x, int y, bool visible)
    {
        var payload = new byte[5];
        BinaryPrimitives.WriteUInt16BigEndian(payload, (ushort)Math.Clamp(x, 0, ushort.MaxValue));
        BinaryPrimitives.WriteUInt16BigEndian(payload.AsSpan(2), (ushort)Math.Clamp(y, 0, ushort.MaxValue));
        payload[4] = visible ? (byte)1 : (byte)0;
        return payload;
    }

    public static (int X, int Y, bool Visible) ParseCursor(ReadOnlySpan<byte> payload) =>
        payload.Length < 5
            ? throw new InvalidDataException("Cursor incompleto.")
            : (BinaryPrimitives.ReadUInt16BigEndian(payload), BinaryPrimitives.ReadUInt16BigEndian(payload[2..]),
                payload[4] != 0);
}
