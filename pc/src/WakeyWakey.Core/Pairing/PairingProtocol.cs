using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Core.Pairing;

/// <summary>Un celular recién vinculado: su identidad y la huella de su certificado.</summary>
public sealed record PairedPhone(PhoneIdentity Identity, string CertificateFingerprint);

public enum PairingOutcome
{
    Paired,
    Rejected,
    WrongPin,
    Failed,
}

public sealed class PairingException(string message, Exception? inner = null) : Exception(message, inner);

public sealed class PairingRejectedException(string reason, int attemptsLeft)
    : Exception($"La PC rechazó la vinculación: {reason}.")
{
    public string Reason { get; } = reason;

    public int AttemptsLeft { get; } = attemptsLeft;
}

/// <summary>
/// Lado de la PC del protocolo de vinculación (docs/protocolo.md):
/// Hello → Challenge(sal, B) → Proof(A, M1) → Accept(M2) → identidades cifradas → Done.
/// </summary>
public sealed class PairingServerHandler(
    PairingWindow window,
    Func<PcIdentity> pcIdentity,
    Func<PairedPhone, ValueTask> onPaired)
{
    public async Task<PairingOutcome> HandleAsync(Stream stream, CancellationToken ct)
    {
        var hello = await ReadAsync<PairHello>(stream, MessageType.PairHello, ct).ConfigureAwait(false);
        if (hello.Version != ProtocolConstants.Version)
        {
            await RejectAsync(stream, PairRejectReasons.BadRequest, 0, ct).ConfigureAwait(false);
            return PairingOutcome.Rejected;
        }

        var allowed = window.TryBeginAttempt(out var pin);
        if (allowed != PairingAttemptResult.Allowed)
        {
            var reason = allowed switch
            {
                PairingAttemptResult.Expired => PairRejectReasons.Expired,
                PairingAttemptResult.Locked => PairRejectReasons.Locked,
                PairingAttemptResult.Busy => PairRejectReasons.Busy,
                _ => PairRejectReasons.Closed,
            };
            await RejectAsync(stream, reason, 0, ct).ConfigureAwait(false);
            return PairingOutcome.Rejected;
        }

        var settled = false;
        try
        {
            var srp = new SrpServerSession(pin);
            await WriteAsync(stream, MessageType.PairChallenge,
                new PairChallenge(Convert.ToBase64String(srp.Salt), PairingCrypto.ToBase64(srp.B)), ct)
                .ConfigureAwait(false);

            var proof = await ReadAsync<PairProof>(stream, MessageType.PairProof, ct).ConfigureAwait(false);
            byte[] sessionKey;
            Org.BouncyCastle.Math.BigInteger m2;
            bool verified;
            try
            {
                verified = srp.TryVerify(
                    PairingCrypto.FromBase64(proof.A), PairingCrypto.FromBase64(proof.M1), out m2, out sessionKey);
            }
            catch (InvalidDataException)
            {
                verified = false;
                m2 = Org.BouncyCastle.Math.BigInteger.Zero;
                sessionKey = [];
            }

            if (!verified)
            {
                // Cualquier prueba que no verifica cuenta como intento, para que no se pueda tantear gratis.
                settled = true;
                var left = window.RecordFailure();
                await RejectAsync(stream, left == 0 ? PairRejectReasons.Locked : PairRejectReasons.WrongPin, left, ct)
                    .ConfigureAwait(false);
                return PairingOutcome.WrongPin;
            }

            await WriteAsync(stream, MessageType.PairAccept, new PairAccept(PairingCrypto.ToBase64(m2)), ct)
                .ConfigureAwait(false);

            var clientKey = PairingCrypto.DeriveKey(sessionKey, PairingCrypto.LabelClientToServer);
            var serverKey = PairingCrypto.DeriveKey(sessionKey, PairingCrypto.LabelServerToClient);

            var phone = await ReadSealedAsync<PhoneIdentity>(stream, MessageType.PairPhoneIdentity, clientKey, ct)
                .ConfigureAwait(false);
            var fingerprint = ValidateCertificate(phone.Certificate);
            if (string.IsNullOrWhiteSpace(phone.PhoneId) || phone.PhoneId.Length > 64)
            {
                throw new InvalidDataException("Identificador de celular inválido.");
            }

            await WriteSealedAsync(stream, MessageType.PairPcIdentity, pcIdentity(), serverKey, ct)
                .ConfigureAwait(false);

            var done = await ReadSealedAsync<PairDone>(stream, MessageType.PairDone, clientKey, ct)
                .ConfigureAwait(false);
            if (!done.Ok)
            {
                return PairingOutcome.Failed;
            }

            var name = SanitizeName(phone.PhoneName);
            await onPaired(new PairedPhone(phone with { PhoneName = name }, fingerprint)).ConfigureAwait(false);
            settled = true;
            window.Complete(name);
            return PairingOutcome.Paired;
        }
        finally
        {
            if (!settled)
            {
                window.AbandonAttempt();
            }
        }
    }

    /// <summary>Limita el nombre que muestra la PC: sin caracteres de control y de largo razonable.</summary>
    public static string SanitizeName(string? name)
    {
        var clean = new string((name ?? string.Empty).Where(c => !char.IsControl(c)).ToArray()).Trim();
        if (clean.Length == 0)
        {
            return "Celular";
        }

        return clean.Length > 48 ? clean[..48] : clean;
    }

    /// <summary>Comprueba que el certificado sea X.509 válido y devuelve su huella SHA-256.</summary>
    public static string ValidateCertificate(string base64Der)
    {
        byte[] der;
        try
        {
            der = Convert.FromBase64String(base64Der);
            using var certificate = X509CertificateLoader.LoadCertificate(der);
            if (certificate.GetECDsaPublicKey() is null && certificate.GetRSAPublicKey() is null)
            {
                throw new InvalidDataException("El certificado no tiene una llave EC ni RSA.");
            }
        }
        catch (Exception e) when (e is FormatException or CryptographicException)
        {
            throw new InvalidDataException("Certificado inválido.", e);
        }

        return PairingCrypto.Fingerprint(der);
    }

    private static Task RejectAsync(Stream stream, string reason, int attemptsLeft, CancellationToken ct) =>
        WriteAsync(stream, MessageType.PairReject, new PairReject(reason, attemptsLeft), ct);

    internal static async Task WriteAsync<T>(Stream stream, MessageType type, T message, CancellationToken ct)
    {
        await FrameCodec.WriteAsync(stream, type, ProtocolJson.Serialize(message), ct).ConfigureAwait(false);
        await stream.FlushAsync(ct).ConfigureAwait(false);
    }

    internal static Task WriteSealedAsync<T>(
        Stream stream, MessageType type, T message, byte[] key, CancellationToken ct) =>
        FrameCodec.WriteAsync(stream, type, PairingCrypto.Seal(key, type, ProtocolJson.Serialize(message)), ct)
            .AsTask();

    internal static async Task<T> ReadAsync<T>(Stream stream, MessageType expected, CancellationToken ct)
    {
        var frame = await FrameCodec.ReadAsync(stream, ProtocolConstants.MaxClientPayload, ct).ConfigureAwait(false)
            ?? throw new EndOfStreamException("La conexión se cerró durante la vinculación.");
        if (frame.Type != expected)
        {
            throw new InvalidDataException($"Se esperaba {expected} y llegó {frame.Type}.");
        }

        return ProtocolJson.Deserialize<T>(frame.Payload.Span);
    }

    internal static async Task<T> ReadSealedAsync<T>(
        Stream stream, MessageType expected, byte[] key, CancellationToken ct)
    {
        var frame = await FrameCodec.ReadAsync(stream, ProtocolConstants.MaxClientPayload, ct).ConfigureAwait(false)
            ?? throw new EndOfStreamException("La conexión se cerró durante la vinculación.");
        if (frame.Type != expected)
        {
            throw new InvalidDataException($"Se esperaba {expected} y llegó {frame.Type}.");
        }

        byte[] plaintext;
        try
        {
            plaintext = PairingCrypto.Open(key, expected, frame.Payload.Span);
        }
        catch (CryptographicException e)
        {
            throw new InvalidDataException("Mensaje cifrado inválido.", e);
        }

        return ProtocolJson.Deserialize<T>(plaintext);
    }
}

/// <summary>
/// Lado del celular. La app de Android hace lo mismo en Kotlin; esta versión se usa en las pruebas.
/// </summary>
public static class PairingClient
{
    public static async Task<PcIdentity> PairAsync(Stream stream, string pin, PhoneIdentity phone, CancellationToken ct)
    {
        await PairingServerHandler.WriteAsync(stream, MessageType.PairHello, new PairHello(ProtocolConstants.Version), ct)
            .ConfigureAwait(false);

        var first = await ReadServerFrameAsync(stream, ct).ConfigureAwait(false);
        ThrowIfRejected(first);
        if (first.Type != MessageType.PairChallenge)
        {
            throw new PairingException($"Respuesta inesperada: {first.Type}.");
        }

        var challenge = ProtocolJson.Deserialize<PairChallenge>(first.Payload.Span);
        var srp = new SrpClientSession();
        var (a, m1) = srp.Respond(
            Convert.FromBase64String(challenge.Salt), PairingCrypto.FromBase64(challenge.B), pin);
        await PairingServerHandler.WriteAsync(stream, MessageType.PairProof,
            new PairProof(PairingCrypto.ToBase64(a), PairingCrypto.ToBase64(m1)), ct).ConfigureAwait(false);

        var second = await ReadServerFrameAsync(stream, ct).ConfigureAwait(false);
        ThrowIfRejected(second);
        if (second.Type != MessageType.PairAccept)
        {
            throw new PairingException($"Respuesta inesperada: {second.Type}.");
        }

        var accept = ProtocolJson.Deserialize<PairAccept>(second.Payload.Span);
        var sessionKey = srp.Confirm(PairingCrypto.FromBase64(accept.M2))
            ?? throw new PairingException("La PC no demostró conocer el PIN. Puede ser una PC falsa.");

        var clientKey = PairingCrypto.DeriveKey(sessionKey, PairingCrypto.LabelClientToServer);
        var serverKey = PairingCrypto.DeriveKey(sessionKey, PairingCrypto.LabelServerToClient);

        await PairingServerHandler.WriteSealedAsync(stream, MessageType.PairPhoneIdentity, phone, clientKey, ct)
            .ConfigureAwait(false);
        await stream.FlushAsync(ct).ConfigureAwait(false);

        var third = await ReadServerFrameAsync(stream, ct).ConfigureAwait(false);
        if (third.Type != MessageType.PairPcIdentity)
        {
            throw new PairingException($"Respuesta inesperada: {third.Type}.");
        }

        var pc = ProtocolJson.Deserialize<PcIdentity>(PairingCrypto.Open(serverKey, third.Type, third.Payload.Span));
        await PairingServerHandler.WriteSealedAsync(stream, MessageType.PairDone, new PairDone(true), clientKey, ct)
            .ConfigureAwait(false);
        await stream.FlushAsync(ct).ConfigureAwait(false);
        return pc;
    }

    private static async Task<Frame> ReadServerFrameAsync(Stream stream, CancellationToken ct) =>
        await FrameCodec.ReadAsync(stream, ProtocolConstants.MaxClientPayload, ct).ConfigureAwait(false)
        ?? throw new PairingException("La PC cerró la conexión.");

    private static void ThrowIfRejected(Frame frame)
    {
        if (frame.Type == MessageType.PairReject)
        {
            var reject = ProtocolJson.Deserialize<PairReject>(frame.Payload.Span);
            throw new PairingRejectedException(reject.Reason, reject.AttemptsLeft);
        }
    }
}
