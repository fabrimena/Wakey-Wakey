using System.Buffers.Binary;

namespace WakeyWakey.Core.Video;

/// <summary>Un fotograma H.264 completo en formato Annex B, listo para el decodificador del celular.</summary>
/// <param name="KeyFrame">Si es un fotograma clave (IDR). Los claves llevan SPS y PPS al inicio.</param>
/// <param name="TimestampMs">Marca de tiempo de FFmpeg, en milisegundos.</param>
public sealed record VideoAccessUnit(bool KeyFrame, long TimestampMs, byte[] AnnexB);

/// <summary>
/// Lee la salida FLV de FFmpeg y la convierte en fotogramas H.264 Annex B. Se usa FLV porque cada
/// fotograma llega con su longitud: no hay que esperar al siguiente para saber dónde termina, lo que
/// agregaría un fotograma de latencia.
/// </summary>
public sealed class FlvDemuxer(Stream input)
{
    private const int CodecAvc = 7;
    private const int TagVideo = 9;
    private static readonly byte[] StartCode = [0, 0, 0, 1];

    private byte[] _parameterSets = [];
    private int _nalLengthSize = 4;
    private bool _headerRead;

    /// <summary>SPS y PPS en Annex B (vacío hasta recibir la configuración del códec).</summary>
    public ReadOnlyMemory<byte> ParameterSets => _parameterSets;

    /// <summary>Devuelve el siguiente fotograma, o null cuando FFmpeg termina.</summary>
    public async ValueTask<VideoAccessUnit?> ReadAsync(CancellationToken ct)
    {
        if (!_headerRead)
        {
            var header = new byte[13]; // 9 de cabecera FLV + 4 de PreviousTagSize0
            if (!await TryReadExactlyAsync(header, ct).ConfigureAwait(false))
            {
                return null;
            }

            if (header[0] != 'F' || header[1] != 'L' || header[2] != 'V')
            {
                throw new InvalidDataException("La salida de FFmpeg no es FLV.");
            }

            var dataOffset = BinaryPrimitives.ReadInt32BigEndian(header.AsSpan(5));
            if (dataOffset > 9)
            {
                await SkipAsync(dataOffset - 9, ct).ConfigureAwait(false);
            }

            _headerRead = true;
        }

        var tagHeader = new byte[11];
        while (await TryReadExactlyAsync(tagHeader, ct).ConfigureAwait(false))
        {
            var tagType = tagHeader[0] & 0x1F;
            var dataSize = (tagHeader[1] << 16) | (tagHeader[2] << 8) | tagHeader[3];
            var timestamp = (tagHeader[7] << 24) | (tagHeader[4] << 16) | (tagHeader[5] << 8) | tagHeader[6];

            var data = new byte[dataSize];
            await input.ReadExactlyAsync(data, ct).ConfigureAwait(false);
            await SkipAsync(4, ct).ConfigureAwait(false); // PreviousTagSize

            if (tagType != TagVideo || dataSize < 5)
            {
                continue;
            }

            var unit = ParseVideoTag(data, timestamp);
            if (unit is not null)
            {
                return unit;
            }
        }

        return null;
    }

    internal VideoAccessUnit? ParseVideoTag(byte[] data, long timestamp)
    {
        var first = data[0];
        int packetType;
        int payloadOffset;
        bool keyFrame;

        if ((first & 0x80) != 0)
        {
            // FLV mejorado (E-RTMP): [frame type y packet type][FourCC][...]
            var fourCc = data.AsSpan(1, 4);
            if (!fourCc.SequenceEqual("avc1"u8))
            {
                return null;
            }

            keyFrame = ((first >> 4) & 0x07) == 1;
            packetType = first & 0x0F;
            // 0 = secuencia (config), 1 = NALUs con composition time, 3 = NALUs sin composition time
            payloadOffset = packetType == 1 ? 8 : 5;
            packetType = packetType switch
            {
                0 => 0,
                1 or 3 => 1,
                _ => -1,
            };
        }
        else
        {
            if ((first & 0x0F) != CodecAvc)
            {
                return null;
            }

            keyFrame = (first >> 4) == 1;
            packetType = data[1]; // 0 = AVCDecoderConfigurationRecord, 1 = NALUs, 2 = fin
            payloadOffset = 5;
        }

        var payload = data.AsSpan(payloadOffset);
        switch (packetType)
        {
            case 0:
                ParseDecoderConfiguration(payload);
                return null;
            case 1:
                return new VideoAccessUnit(keyFrame, timestamp, ToAnnexB(payload, keyFrame));
            default:
                return null;
        }
    }

    private void ParseDecoderConfiguration(ReadOnlySpan<byte> record)
    {
        if (record.Length < 7)
        {
            throw new InvalidDataException("AVCDecoderConfigurationRecord incompleto.");
        }

        _nalLengthSize = (record[4] & 0x03) + 1;
        using var output = new MemoryStream();
        var offset = 5;
        var spsCount = record[offset++] & 0x1F;
        offset = CopyParameterSets(record, offset, spsCount, output);
        var ppsCount = record[offset++];
        CopyParameterSets(record, offset, ppsCount, output);
        _parameterSets = output.ToArray();
    }

    private static int CopyParameterSets(ReadOnlySpan<byte> record, int offset, int count, MemoryStream output)
    {
        for (var i = 0; i < count; i++)
        {
            var length = BinaryPrimitives.ReadUInt16BigEndian(record[offset..]);
            offset += 2;
            output.Write(StartCode);
            output.Write(record.Slice(offset, length));
            offset += length;
        }

        return offset;
    }

    private byte[] ToAnnexB(ReadOnlySpan<byte> nalus, bool keyFrame)
    {
        using var output = new MemoryStream(nalus.Length + _parameterSets.Length + 16);
        if (keyFrame)
        {
            output.Write(_parameterSets);
        }

        var offset = 0;
        while (offset + _nalLengthSize <= nalus.Length)
        {
            var length = 0;
            for (var i = 0; i < _nalLengthSize; i++)
            {
                length = (length << 8) | nalus[offset + i];
            }

            offset += _nalLengthSize;
            if (length <= 0 || offset + length > nalus.Length)
            {
                throw new InvalidDataException("Longitud de NALU inválida en el FLV.");
            }

            output.Write(StartCode);
            output.Write(nalus.Slice(offset, length));
            offset += length;
        }

        return output.ToArray();
    }

    private async ValueTask<bool> TryReadExactlyAsync(byte[] buffer, CancellationToken ct)
    {
        var read = await input.ReadAtLeastAsync(buffer, buffer.Length, throwOnEndOfStream: false, ct)
            .ConfigureAwait(false);
        if (read == 0)
        {
            return false;
        }

        return read == buffer.Length ? true : throw new EndOfStreamException("FLV cortado a mitad de un tag.");
    }

    private async ValueTask SkipAsync(int count, CancellationToken ct)
    {
        var buffer = new byte[count];
        await input.ReadExactlyAsync(buffer, ct).ConfigureAwait(false);
    }
}
