using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using WakeyWakey.Core.Network;
using WakeyWakey.Core.Pairing;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Host.Server;

/// <summary>
/// Certificado propio de la PC (ECDSA P-256, autofirmado). El celular guarda su huella al vincularse y
/// después solo acepta conexiones TLS de este certificado. La llave privada se guarda cifrada con
/// DPAPI y nunca sale de la PC.
/// </summary>
internal sealed class HostIdentity : IDisposable
{
    private static readonly byte[] Entropy = "wakey-wakey/host-identity/v1"u8.ToArray();

    private HostIdentity(X509Certificate2 certificate)
    {
        Certificate = certificate;
        Fingerprint = PairingCrypto.Fingerprint(certificate.RawData);
    }

    public X509Certificate2 Certificate { get; }

    /// <summary>SHA-256 del certificado, en hexadecimal.</summary>
    public string Fingerprint { get; }

    /// <summary>Identificador estable de la PC: el comienzo de la huella.</summary>
    public string PcId => Fingerprint[..16];

    public static string PcName => Environment.MachineName;

    /// <param name="machineScope">
    /// true en el servicio (la llave queda ligada a la máquina; el archivo solo lo leen SYSTEM y los
    /// administradores); false en modo de desarrollo (ligada al usuario).
    /// </param>
    public static HostIdentity LoadOrCreate(string path, bool machineScope)
    {
        var scope = machineScope ? DataProtectionScope.LocalMachine : DataProtectionScope.CurrentUser;
        if (File.Exists(path))
        {
            try
            {
                var pfx = ProtectedData.Unprotect(File.ReadAllBytes(path), Entropy, scope);
                try
                {
                    return new HostIdentity(Load(pfx, machineScope));
                }
                finally
                {
                    CryptographicOperations.ZeroMemory(pfx);
                }
            }
            catch (CryptographicException e)
            {
                // Archivo dañado o de otra máquina: se crea una identidad nueva (habrá que volver a vincular).
                Log.Warn("No se pudo leer la identidad de la PC; se crea una nueva.", e);
                File.Move(path, path + ".danado", overwrite: true);
            }
        }

        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var request = new CertificateRequest("CN=Wakey-Wakey", key, HashAlgorithmName.SHA256);
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
        request.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature, true));
        request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            [new Oid("1.3.6.1.5.5.7.3.1")], false));
        var now = DateTimeOffset.UtcNow;
        using var created = request.CreateSelfSigned(now.AddDays(-1), now.AddYears(30));
        var bytes = created.Export(X509ContentType.Pfx);
        try
        {
            var directory = Path.GetDirectoryName(path)!;
            Directory.CreateDirectory(directory);
            var temp = path + ".tmp";
            File.WriteAllBytes(temp, ProtectedData.Protect(bytes, Entropy, scope));
            File.Move(temp, path, overwrite: true);
            Log.Info("Se creó la identidad de la PC.");
            return new HostIdentity(Load(bytes, machineScope));
        }
        finally
        {
            CryptographicOperations.ZeroMemory(bytes);
        }
    }

    /// <summary>Lo que recibe el celular al vincularse (cifrado con la llave de SRP).</summary>
    public PcIdentity ToPairingIdentity() => new(
        PcId,
        PcName,
        Convert.ToBase64String(Certificate.RawData),
        NetworkInventory.GetLanEndpoints(),
        NetworkInventory.GetTailscaleAddress(),
        ProtocolConstants.ControlPort);

    public void Dispose() => Certificate.Dispose();

    // SChannel (el TLS de Windows) no acepta llaves efímeras en el lado servidor: la llave se carga en
    // un contenedor que .NET borra al liberar el certificado.
    private static X509Certificate2 Load(byte[] pfx, bool machineScope) =>
        X509CertificateLoader.LoadPkcs12(pfx, null,
            machineScope ? X509KeyStorageFlags.MachineKeySet : X509KeyStorageFlags.UserKeySet);
}
