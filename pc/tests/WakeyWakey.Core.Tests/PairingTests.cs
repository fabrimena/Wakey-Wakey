using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using WakeyWakey.Core.Pairing;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Core.Tests;

internal sealed class FakeClock(DateTimeOffset start) : TimeProvider
{
    public DateTimeOffset Now { get; set; } = start;

    public override DateTimeOffset GetUtcNow() => Now;
}

public class PairingCryptoTests
{
    [Fact]
    public void Srp_SamePin_BothSidesGetSameKey()
    {
        var server = new SrpServerSession("123456");
        var client = new SrpClientSession();

        var (a, m1) = client.Respond(server.Salt, server.B, "123456");
        Assert.True(server.TryVerify(a, m1, out var m2, out var serverKey));
        var clientKey = client.Confirm(m2);

        Assert.NotNull(clientKey);
        Assert.Equal(serverKey, clientKey);
        Assert.Equal(32, serverKey.Length);
    }

    [Fact]
    public void Srp_WrongPin_IsRejectedByServer()
    {
        var server = new SrpServerSession("123456");
        var client = new SrpClientSession();

        var (a, m1) = client.Respond(server.Salt, server.B, "654321");

        Assert.False(server.TryVerify(a, m1, out _, out _));
    }

    [Fact]
    public void Srp_FakePcWithoutPin_IsRejectedByClient()
    {
        // Una PC falsa no conoce el PIN: no puede verificar M1 ni producir un M2 que el celular acepte.
        var fakeServer = new SrpServerSession("000000");
        var client = new SrpClientSession();
        var (a, m1) = client.Respond(fakeServer.Salt, fakeServer.B, "123456");

        Assert.False(fakeServer.TryVerify(a, m1, out _, out _));
        Assert.Null(client.Confirm(Org.BouncyCastle.Math.BigInteger.ValueOf(12345)));
    }

    [Fact]
    public void Srp_ZeroA_IsRejected()
    {
        var server = new SrpServerSession("123456");
        Assert.False(server.TryVerify(
            Org.BouncyCastle.Math.BigInteger.Zero, Org.BouncyCastle.Math.BigInteger.One, out _, out _));
    }

    [Fact]
    public void DeriveKey_IsHkdfExpandSingleBlock()
    {
        var key = new byte[32];
        var derived = PairingCrypto.DeriveKey(key, "wakey/pair/c2s");
        byte[] info = [.. "wakey/pair/c2s"u8, 0x01];
        var expected = HMACSHA256.HashData(key, info);
        Assert.Equal(expected, derived);
        Assert.NotEqual(derived, PairingCrypto.DeriveKey(key, PairingCrypto.LabelServerToClient));
        Assert.Equal(SharedVectors.DerivedC2SZeroKey, Convert.ToHexStringLower(derived));
    }

    [Fact]
    public void SealThenOpen_RoundTrips()
    {
        var key = RandomNumberGenerator.GetBytes(32);
        var sealedMessage = PairingCrypto.Seal(key, MessageType.PairDone, "hola"u8);
        Assert.Equal("hola"u8.ToArray(), PairingCrypto.Open(key, MessageType.PairDone, sealedMessage));
    }

    [Fact]
    public void Open_TamperedOrWrongType_Throws()
    {
        var key = RandomNumberGenerator.GetBytes(32);
        var sealedMessage = PairingCrypto.Seal(key, MessageType.PairDone, "hola"u8);

        Assert.ThrowsAny<CryptographicException>(() => PairingCrypto.Open(key, MessageType.PairPcIdentity, sealedMessage));
        sealedMessage[^1] ^= 1;
        Assert.ThrowsAny<CryptographicException>(() => PairingCrypto.Open(key, MessageType.PairDone, sealedMessage));
    }

    /// <summary>
    /// Vector compartido con la app de Android (ProtocolTest.kt): si alguno de los dos lados cambia
    /// cómo calcula el verificador, la vinculación entre ambos deja de funcionar.
    /// </summary>
    [Fact]
    public void Verifier_MatchesSharedVector()
    {
        var salt = Enumerable.Range(0, 16).Select(i => (byte)i).ToArray();
        var generator = new Org.BouncyCastle.Crypto.Agreement.Srp.Srp6VerifierGenerator();
        generator.Init(PairingCrypto.Group, PairingCrypto.NewDigest());
        var verifier = generator.GenerateVerifier(salt, PairingCrypto.SrpIdentity, PairingCrypto.PinBytes("123456"));

        var hash = Convert.ToHexStringLower(SHA256.HashData(verifier.ToByteArrayUnsigned()));
        Assert.Equal(SharedVectors.VerifierSha256, hash);
    }
}

public class PairingWindowTests
{
    private readonly FakeClock _clock = new(new DateTimeOffset(2026, 12, 11, 12, 0, 0, TimeSpan.Zero));

    [Fact]
    public void NewPin_HasSixDigits()
    {
        for (var i = 0; i < 100; i++)
        {
            var pin = PairingWindow.NewPin();
            Assert.Equal(6, pin.Length);
            Assert.All(pin, c => Assert.True(char.IsAsciiDigit(c)));
        }
    }

    [Fact]
    public void Closed_RejectsAttempts()
    {
        var window = new PairingWindow(_clock);
        Assert.Equal(PairingAttemptResult.Closed, window.TryBeginAttempt(out _));
    }

    [Fact]
    public void Open_AllowsOneAttemptAtATime()
    {
        var window = new PairingWindow(_clock);
        var status = window.Open();

        Assert.Equal(PairingAttemptResult.Allowed, window.TryBeginAttempt(out var pin));
        Assert.Equal(status.Pin, pin);
        Assert.Equal(PairingAttemptResult.Busy, window.TryBeginAttempt(out _));
    }

    [Fact]
    public void Expires_AfterDuration()
    {
        var window = new PairingWindow(_clock);
        window.Open(TimeSpan.FromMinutes(2));
        _clock.Now += TimeSpan.FromMinutes(2);

        Assert.Equal(PairingAttemptResult.Expired, window.TryBeginAttempt(out _));
        Assert.False(window.Status.Open);
    }

    [Fact]
    public void LocksAfterMaxFailures()
    {
        var window = new PairingWindow(_clock);
        window.Open(maxAttempts: 3);

        for (var expectedLeft = 2; expectedLeft >= 0; expectedLeft--)
        {
            Assert.Equal(PairingAttemptResult.Allowed, window.TryBeginAttempt(out _));
            Assert.Equal(expectedLeft, window.RecordFailure());
        }

        Assert.False(window.Status.Open);
        Assert.Equal(PairingAttemptResult.Closed, window.TryBeginAttempt(out _));
    }

    [Fact]
    public void Reopen_ChangesPinAndResetsAttempts()
    {
        var window = new PairingWindow(_clock);
        var first = window.Open(maxAttempts: 1);
        window.TryBeginAttempt(out _);
        window.RecordFailure();

        var second = window.Open();

        Assert.True(second.Open);
        Assert.Equal(PairingWindow.DefaultMaxAttempts, second.AttemptsLeft);
        Assert.NotNull(first.Pin);
    }
}

public class PairingProtocolTests
{
    private static readonly PcIdentity Pc = new(
        "pc-1", "PC de prueba", Convert.ToBase64String(NewCertificateDer()),
        [new LanEndpoint("192.168.1.6", 24, "192.168.1.255", "AA:BB:CC:DD:EE:FF")], null, 47802);

    [Fact]
    public async Task CorrectPin_PairsAndExchangesIdentities()
    {
        var window = new PairingWindow();
        var pin = window.Open().Pin!;
        PairedPhone? paired = null;
        var handler = new PairingServerHandler(window, () => Pc, p => { paired = p; return ValueTask.CompletedTask; });
        var phoneCert = NewCertificateDer();

        var (outcome, pc) = await RunAsync(handler, pin, new PhoneIdentity("tel-1", "Mi\u0007 Honor", Convert.ToBase64String(phoneCert)));

        Assert.Equal(PairingOutcome.Paired, outcome);
        Assert.Equal(Pc with { Lan = [] }, pc with { Lan = [] });
        Assert.Equal(Pc.Lan, pc.Lan);
        Assert.NotNull(paired);
        Assert.Equal("Mi Honor", paired.Identity.PhoneName);
        Assert.Equal(PairingCrypto.Fingerprint(phoneCert), paired.CertificateFingerprint);
        Assert.False(window.Status.Open);
    }

    [Fact]
    public async Task WrongPin_IsRejectedAndCountsAttempt()
    {
        var window = new PairingWindow();
        var pin = window.Open().Pin!;
        var wrong = pin == "000000" ? "111111" : "000000";
        var handler = new PairingServerHandler(window, () => Pc, _ => throw new InvalidOperationException());

        var error = await Assert.ThrowsAsync<PairingRejectedException>(
            () => RunAsync(handler, wrong, NewPhone()));

        Assert.Equal(PairRejectReasons.WrongPin, error.Reason);
        Assert.Equal(PairingWindow.DefaultMaxAttempts - 1, error.AttemptsLeft);
        Assert.True(window.Status.Open);
    }

    [Fact]
    public async Task ClosedWindow_IsRejected()
    {
        var handler = new PairingServerHandler(new PairingWindow(), () => Pc, _ => ValueTask.CompletedTask);
        var error = await Assert.ThrowsAsync<PairingRejectedException>(() => RunAsync(handler, "123456", NewPhone()));
        Assert.Equal(PairRejectReasons.Closed, error.Reason);
    }

    [Fact]
    public void ValidateCertificate_RejectsGarbage() =>
        Assert.Throws<InvalidDataException>(() => PairingServerHandler.ValidateCertificate("bm8gZXMgdW4gY2VydGlmaWNhZG8="));

    private static PhoneIdentity NewPhone() => new("tel-1", "Honor", Convert.ToBase64String(NewCertificateDer()));

    private static byte[] NewCertificateDer()
    {
        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var request = new CertificateRequest("CN=prueba", key, HashAlgorithmName.SHA256);
        using var cert = request.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddYears(1));
        return cert.RawData;
    }

    /// <summary>Corre servidor y cliente sobre una conexión TCP real en loopback.</summary>
    private static async Task<(PairingOutcome, PcIdentity)> RunAsync(
        PairingServerHandler handler, string pin, PhoneIdentity phone)
    {
        var ct = TestContext.Current.CancellationToken;
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;

        using var client = new TcpClient();
        var connect = client.ConnectAsync(IPAddress.Loopback, port, ct).AsTask();
        using var server = await listener.AcceptTcpClientAsync(ct);
        await connect;

        var serverTask = handler.HandleAsync(server.GetStream(), ct);
        var clientTask = PairingClient.PairAsync(client.GetStream(), pin, phone, ct);
        try
        {
            var pc = await clientTask;
            return (await serverTask, pc);
        }
        finally
        {
            server.Close();
            await Task.WhenAny(serverTask);
        }
    }
}

internal static class SharedVectors
{
    /// <summary>SHA-256 del verificador SRP para sal 00..0f, identidad "wakey-wakey" y PIN "123456".</summary>
    public const string VerifierSha256 = "c91618f87e8908b56866e9aee36c874aaf0684a4199f540eeee20b34ff7e38d0";

    /// <summary>DeriveKey(32 bytes en cero, "wakey/pair/c2s") en hexadecimal.</summary>
    public const string DerivedC2SZeroKey = "2cb7efa1c4a3894977f36aa5415b62d9a54c809da30bb7b93d1d019a5f864410";
}
