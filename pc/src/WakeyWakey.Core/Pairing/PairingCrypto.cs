using System.Security.Cryptography;
using System.Text;
using Org.BouncyCastle.Crypto;
using Org.BouncyCastle.Crypto.Agreement.Srp;
using Org.BouncyCastle.Crypto.Digests;
using Org.BouncyCastle.Crypto.Parameters;
using Org.BouncyCastle.Math;
using Org.BouncyCastle.Security;
using Org.BouncyCastle.Utilities;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Core.Pairing;

/// <summary>
/// Parámetros y primitivas de la vinculación. La app de Android usa exactamente los mismos:
/// SRP-6a con el grupo de 2048 bits del RFC 5054 y SHA-256 (BouncyCastle en ambos lados),
/// llaves derivadas con HKDF-Expand y mensajes cifrados con AES-256-GCM.
/// </summary>
public static class PairingCrypto
{
    /// <summary>Identidad fija de SRP. El secreto es solo el PIN.</summary>
    public static readonly byte[] SrpIdentity = "wakey-wakey"u8.ToArray();

    public const string LabelClientToServer = "wakey/pair/c2s";
    public const string LabelServerToClient = "wakey/pair/s2c";

    public const int SaltLength = 16;
    public const int KeyLength = 32;
    public const int NonceLength = 12;
    public const int TagLength = 16;

    public static Srp6GroupParameters Group => Srp6StandardGroups.rfc5054_2048;

    public static IDigest NewDigest() => new Sha256Digest();

    public static byte[] PinBytes(string pin) => Encoding.ASCII.GetBytes(pin);

    /// <summary>Clave de sesión de SRP como 32 bytes sin signo, rellenada con ceros a la izquierda.</summary>
    public static byte[] SessionKeyBytes(BigInteger sessionKey) =>
        BigIntegers.AsUnsignedByteArray(KeyLength, sessionKey);

    /// <summary>HKDF-Expand (RFC 5869) de un solo bloque: HMAC-SHA256(clave, etiqueta || 0x01).</summary>
    public static byte[] DeriveKey(byte[] sessionKey, string label)
    {
        var info = Encoding.ASCII.GetBytes(label);
        var data = new byte[info.Length + 1];
        info.CopyTo(data, 0);
        data[^1] = 0x01;
        return HMACSHA256.HashData(sessionKey, data);
    }

    /// <summary>Cifra con AES-256-GCM. El tipo de mensaje va como dato asociado.</summary>
    /// <returns>nonce (12) || texto cifrado || etiqueta (16).</returns>
    public static byte[] Seal(byte[] key, MessageType type, ReadOnlySpan<byte> plaintext)
    {
        var output = new byte[NonceLength + plaintext.Length + TagLength];
        var nonce = output.AsSpan(0, NonceLength);
        RandomNumberGenerator.Fill(nonce);
        using var aes = new AesGcm(key, TagLength);
        aes.Encrypt(
            nonce,
            plaintext,
            output.AsSpan(NonceLength, plaintext.Length),
            output.AsSpan(NonceLength + plaintext.Length, TagLength),
            [(byte)type]);
        return output;
    }

    /// <exception cref="CryptographicException">El mensaje fue alterado o la llave no coincide.</exception>
    public static byte[] Open(byte[] key, MessageType type, ReadOnlySpan<byte> sealedMessage)
    {
        if (sealedMessage.Length < NonceLength + TagLength)
        {
            throw new CryptographicException("Mensaje cifrado demasiado corto.");
        }

        var length = sealedMessage.Length - NonceLength - TagLength;
        var plaintext = new byte[length];
        using var aes = new AesGcm(key, TagLength);
        aes.Decrypt(
            sealedMessage[..NonceLength],
            sealedMessage.Slice(NonceLength, length),
            sealedMessage.Slice(NonceLength + length, TagLength),
            plaintext,
            [(byte)type]);
        return plaintext;
    }

    public static string ToBase64(BigInteger value) => Convert.ToBase64String(value.ToByteArrayUnsigned());

    /// <exception cref="InvalidDataException">No es base64 válido o está vacío.</exception>
    public static BigInteger FromBase64(string value)
    {
        try
        {
            var bytes = Convert.FromBase64String(value);
            if (bytes.Length is 0 or > 512)
            {
                throw new InvalidDataException("Entero de SRP con longitud inválida.");
            }

            return new BigInteger(1, bytes);
        }
        catch (FormatException e)
        {
            throw new InvalidDataException("Entero de SRP no es base64.", e);
        }
    }

    /// <summary>Huella SHA-256 de un certificado (DER), en hexadecimal minúscula.</summary>
    public static string Fingerprint(ReadOnlySpan<byte> certificateDer) =>
        Convert.ToHexStringLower(SHA256.HashData(certificateDer));
}

/// <summary>Un intento de vinculación del lado de la PC. Cada intento usa una sal y un B nuevos.</summary>
public sealed class SrpServerSession
{
    private readonly Srp6Server _server = new();

    public SrpServerSession(string pin, SecureRandom? random = null)
    {
        random ??= new SecureRandom();
        Salt = new byte[PairingCrypto.SaltLength];
        random.NextBytes(Salt);

        var generator = new Srp6VerifierGenerator();
        generator.Init(PairingCrypto.Group, PairingCrypto.NewDigest());
        var verifier = generator.GenerateVerifier(Salt, PairingCrypto.SrpIdentity, PairingCrypto.PinBytes(pin));

        _server.Init(PairingCrypto.Group, verifier, PairingCrypto.NewDigest(), random);
        B = _server.GenerateServerCredentials();
    }

    public byte[] Salt { get; }

    public BigInteger B { get; }

    /// <summary>
    /// Verifica la prueba del celular. Si el PIN es correcto devuelve M2 y la clave de sesión.
    /// Un atacante solo puede probar un PIN por intento: no hay forma de probar PINs sin conexión.
    /// </summary>
    public bool TryVerify(BigInteger clientA, BigInteger clientM1, out BigInteger serverM2, out byte[] sessionKey)
    {
        serverM2 = BigInteger.Zero;
        sessionKey = [];
        try
        {
            _server.CalculateSecret(clientA);
            if (!_server.VerifyClientEvidenceMessage(clientM1))
            {
                return false;
            }

            serverM2 = _server.CalculateServerEvidenceMessage();
            sessionKey = PairingCrypto.SessionKeyBytes(_server.CalculateSessionKey());
            return true;
        }
        catch (CryptoException)
        {
            // A inválido (A mod N == 0) o fuera de orden: se trata como un PIN incorrecto.
            return false;
        }
    }
}

/// <summary>El lado del celular. Se usa en las pruebas y documenta lo que hace la app de Android.</summary>
public sealed class SrpClientSession
{
    private readonly Srp6Client _client = new();

    public SrpClientSession(SecureRandom? random = null) =>
        _client.Init(PairingCrypto.Group, PairingCrypto.NewDigest(), random ?? new SecureRandom());

    /// <exception cref="CryptoException">B inválido.</exception>
    public (BigInteger A, BigInteger M1) Respond(byte[] salt, BigInteger serverB, string pin)
    {
        var a = _client.GenerateClientCredentials(salt, PairingCrypto.SrpIdentity, PairingCrypto.PinBytes(pin));
        _client.CalculateSecret(serverB);
        return (a, _client.CalculateClientEvidenceMessage());
    }

    /// <summary>Verifica M2. Si la PC no conoce el PIN (una PC falsa) devuelve null.</summary>
    public byte[]? Confirm(BigInteger serverM2)
    {
        try
        {
            return _client.VerifyServerEvidenceMessage(serverM2)
                ? PairingCrypto.SessionKeyBytes(_client.CalculateSessionKey())
                : null;
        }
        catch (CryptoException)
        {
            return null;
        }
    }
}
