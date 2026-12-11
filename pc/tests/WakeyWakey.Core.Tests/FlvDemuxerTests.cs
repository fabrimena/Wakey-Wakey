using WakeyWakey.Core.Video;

namespace WakeyWakey.Core.Tests;

public class FlvDemuxerTests
{
    private static readonly byte[] Sps = [0x67, 0x64, 0x00, 0x28, 0xAC];
    private static readonly byte[] Pps = [0x68, 0xEE, 0x3C, 0x80];
    private static readonly byte[] IdrSlice = [0x65, 0x88, 0x84, 0x00];
    private static readonly byte[] PSlice = [0x41, 0x9A, 0x02];

    [Fact]
    public async Task ParsesConfigKeyFrameAndInterFrame()
    {
        using var flv = new MemoryStream();
        WriteHeader(flv);
        WriteVideoTag(flv, 0, [0x17, 0x00, 0, 0, 0, .. DecoderConfig()]);
        WriteVideoTag(flv, 0, [0x17, 0x01, 0, 0, 0, .. LengthPrefixed(IdrSlice)]);
        WriteAudioTag(flv);
        WriteVideoTag(flv, 17, [0x27, 0x01, 0, 0, 0, .. LengthPrefixed(PSlice)]);
        flv.Position = 0;

        var demuxer = new FlvDemuxer(flv);
        var ct = TestContext.Current.CancellationToken;

        var key = await demuxer.ReadAsync(ct);
        Assert.NotNull(key);
        Assert.True(key.KeyFrame);
        Assert.Equal([.. AnnexB(Sps), .. AnnexB(Pps), .. AnnexB(IdrSlice)], key.AnnexB);

        var inter = await demuxer.ReadAsync(ct);
        Assert.NotNull(inter);
        Assert.False(inter.KeyFrame);
        Assert.Equal(17, inter.TimestampMs);
        Assert.Equal(AnnexB(PSlice), inter.AnnexB);

        Assert.Null(await demuxer.ReadAsync(ct));
    }

    [Fact]
    public async Task ParsesEnhancedFlv()
    {
        using var flv = new MemoryStream();
        WriteHeader(flv);
        // Encabezado extendido: bit 7 = 1, tipo de fotograma 1 (clave), packet type 0 = configuración.
        WriteVideoTag(flv, 0, [0x90, .. "avc1"u8, .. DecoderConfig()]);
        // Packet type 3 = fotogramas sin composition time.
        WriteVideoTag(flv, 0, [0x93, .. "avc1"u8, .. LengthPrefixed(IdrSlice)]);
        flv.Position = 0;

        var unit = await new FlvDemuxer(flv).ReadAsync(TestContext.Current.CancellationToken);

        Assert.NotNull(unit);
        Assert.True(unit.KeyFrame);
        Assert.Equal([.. AnnexB(Sps), .. AnnexB(Pps), .. AnnexB(IdrSlice)], unit.AnnexB);
    }

    [Fact]
    public async Task RejectsNonFlv()
    {
        using var data = new MemoryStream(new byte[32]);
        await Assert.ThrowsAsync<InvalidDataException>(
            async () => await new FlvDemuxer(data).ReadAsync(TestContext.Current.CancellationToken));
    }

    private static byte[] AnnexB(byte[] nal) => [0, 0, 0, 1, .. nal];

    private static byte[] LengthPrefixed(byte[] nal) =>
        [(byte)(nal.Length >> 24), (byte)(nal.Length >> 16), (byte)(nal.Length >> 8), (byte)nal.Length, .. nal];

    private static byte[] DecoderConfig() =>
    [
        0x01, Sps[1], Sps[2], Sps[3], 0xFF, // versión, perfil, compatibilidad, nivel, longitud de NALU = 4
        0xE1, 0x00, (byte)Sps.Length, .. Sps,
        0x01, 0x00, (byte)Pps.Length, .. Pps,
    ];

    private static void WriteHeader(Stream s) => s.Write([(byte)'F', (byte)'L', (byte)'V', 1, 1, 0, 0, 0, 9, 0, 0, 0, 0]);

    private static void WriteVideoTag(Stream s, int timestamp, byte[] data) => WriteTag(s, 9, timestamp, data);

    private static void WriteAudioTag(Stream s) => WriteTag(s, 8, 0, [0xAF, 0x01, 0x00]);

    private static void WriteTag(Stream s, byte type, int timestamp, byte[] data)
    {
        s.Write([
            type,
            (byte)(data.Length >> 16), (byte)(data.Length >> 8), (byte)data.Length,
            (byte)(timestamp >> 16), (byte)(timestamp >> 8), (byte)timestamp, (byte)(timestamp >> 24),
            0, 0, 0,
        ]);
        s.Write(data);
        var size = data.Length + 11;
        s.Write([(byte)(size >> 24), (byte)(size >> 16), (byte)(size >> 8), (byte)size]);
    }
}
