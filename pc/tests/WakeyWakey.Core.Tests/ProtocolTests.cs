using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Core.Tests;

public class FrameCodecTests
{
    [Fact]
    public async Task WriteThenRead_ReturnsSameFrame()
    {
        using var stream = new MemoryStream();
        await FrameCodec.WriteAsync(stream, MessageType.Text, new byte[] { 1, 2, 3 }, TestContext.Current.CancellationToken);
        stream.Position = 0;

        var frame = await FrameCodec.ReadAsync(stream, 1024, TestContext.Current.CancellationToken);

        Assert.NotNull(frame);
        Assert.Equal(MessageType.Text, frame.Value.Type);
        Assert.Equal(new byte[] { 1, 2, 3 }, frame.Value.Payload.ToArray());
    }

    [Fact]
    public void Header_IsTypeThenBigEndianLength()
    {
        var header = new byte[4];
        FrameCodec.WriteHeader(header, MessageType.VideoFrame, 0x012345);
        Assert.Equal(new byte[] { 0x51, 0x01, 0x23, 0x45 }, header);
    }

    [Fact]
    public async Task Read_CleanEndOfStream_ReturnsNull()
    {
        using var stream = new MemoryStream();
        Assert.Null(await FrameCodec.ReadAsync(stream, 1024, TestContext.Current.CancellationToken));
    }

    [Fact]
    public async Task Read_PayloadOverLimit_Throws()
    {
        using var stream = new MemoryStream();
        await FrameCodec.WriteAsync(stream, MessageType.Text, new byte[100], TestContext.Current.CancellationToken);
        stream.Position = 0;

        await Assert.ThrowsAsync<InvalidDataException>(
            async () => await FrameCodec.ReadAsync(stream, 99, TestContext.Current.CancellationToken));
    }

    [Fact]
    public async Task Read_TruncatedPayload_Throws()
    {
        using var stream = new MemoryStream([(byte)MessageType.Text, 0, 0, 10, 1, 2]);
        await Assert.ThrowsAsync<EndOfStreamException>(
            async () => await FrameCodec.ReadAsync(stream, 1024, TestContext.Current.CancellationToken));
    }
}

public class InputCodecTests
{
    public static TheoryData<InputEvent> Events() =>
    [
        new MouseMoveEvent(-12, 345),
        new MouseButtonEvent(MouseButton.Right, true),
        new MouseWheelEvent(-120, 240),
        new KeyEvent(0x0D, false),
        new TextEvent("Ñandú á é í ó ú 😀"),
    ];

    [Theory]
    [MemberData(nameof(Events))]
    public void EncodeThenDecode_ReturnsSameEvent(InputEvent input)
    {
        var (type, payload) = InputCodec.Encode(input);

        Assert.True(InputCodec.TryDecode(type, payload, out var decoded));
        Assert.Equal(input, decoded);
    }

    [Fact]
    public void MouseMove_IsBigEndian()
    {
        var (_, payload) = InputCodec.Encode(new MouseMoveEvent(1, -1));
        Assert.Equal(new byte[] { 0x00, 0x01, 0xFF, 0xFF }, payload);
    }

    [Theory]
    [InlineData(MessageType.MouseMove, new byte[] { 1, 2, 3 })]
    [InlineData(MessageType.MouseButton, new byte[] { 9, 1 })]
    [InlineData(MessageType.Key, new byte[] { 0, 0, 1 })]
    [InlineData(MessageType.Key, new byte[] { 0x01, 0x00, 1 })]
    [InlineData(MessageType.Text, new byte[] { 0xC3 })]
    [InlineData(MessageType.Text, new byte[0])]
    [InlineData(MessageType.Ping, new byte[] { 0, 0, 0, 0, 0, 0, 0, 0 })]
    public void InvalidPayloads_AreRejected(MessageType type, byte[] payload) =>
        Assert.False(InputCodec.TryDecode(type, payload, out _));

    [Fact]
    public void Text_LongerThanLimit_IsRejected()
    {
        var (type, payload) = InputCodec.Encode(new TextEvent(new string('a', ProtocolConstants.MaxTextLength + 1)));
        Assert.False(InputCodec.TryDecode(type, payload, out _));
    }
}

public class ProtocolJsonTests
{
    [Fact]
    public void Serialize_UsesCamelCase()
    {
        var json = System.Text.Encoding.UTF8.GetString(ProtocolJson.Serialize(new PairReject("pin", 4)));
        Assert.Equal("""{"reason":"pin","attemptsLeft":4}""", json);
    }

    [Fact]
    public void Deserialize_MissingRequiredField_Throws() =>
        Assert.Throws<InvalidDataException>(() => ProtocolJson.Deserialize<PairProof>("""{"a":"AQ=="}"""u8));

    [Fact]
    public void Deserialize_NullForNonNullable_Throws() =>
        Assert.Throws<InvalidDataException>(() => ProtocolJson.Deserialize<PairProof>("""{"a":"AQ==","m1":null}"""u8));

    [Fact]
    public void Deserialize_Garbage_Throws() =>
        Assert.Throws<InvalidDataException>(() => ProtocolJson.Deserialize<PairHello>("no es json"u8));
}
