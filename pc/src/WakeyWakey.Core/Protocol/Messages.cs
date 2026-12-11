using System.Text.Json;
using System.Text.Json.Serialization;

namespace WakeyWakey.Core.Protocol;

// Mensajes con cuerpo JSON (UTF-8, camelCase). Los nombres de los campos son parte del protocolo:
// la app de Android usa los mismos. Ver docs/protocolo.md.

/// <summary>Respuesta al descubrimiento por difusión. Solo se responde a la red local.</summary>
public sealed record DiscoveryResponse(
    int Version, string Id, string Name, bool Pairing, int PairingPort, int ControlPort);

public sealed record PairHello(int Version);

/// <summary>Sal y valor público B del servidor SRP, en base64 (enteros sin signo, big-endian).</summary>
public sealed record PairChallenge(string Salt, string B);

/// <summary>Valor público A del cliente SRP y su prueba M1, en base64.</summary>
public sealed record PairProof(string A, string M1);

/// <summary>Prueba M2 del servidor: demuestra que la PC también conoce el PIN.</summary>
public sealed record PairAccept(string M2);

public sealed record PairReject(string Reason, int AttemptsLeft);

/// <summary>Identidad del celular. Viaja cifrada con la llave que deriva SRP.</summary>
public sealed record PhoneIdentity(string PhoneId, string PhoneName, string Certificate);

/// <summary>Una interfaz de red de la PC: dirección, difusión de su subred y MAC (para Wake-on-LAN).</summary>
public sealed record LanEndpoint(string Address, int PrefixLength, string Broadcast, string Mac);

/// <summary>Identidad de la PC. Viaja cifrada con la llave que deriva SRP.</summary>
public sealed record PcIdentity(
    string PcId,
    string PcName,
    string Certificate,
    IReadOnlyList<LanEndpoint> Lan,
    string? TailscaleAddress,
    int ControlPort);

public sealed record PairDone(bool Ok);

/// <summary>Primer mensaje del celular en la conexión de control.</summary>
public sealed record HelloMessage(
    int Version, string Mode, string PhoneName, int ScreenWidth, int ScreenHeight, int BitrateKbps, int Fps);

public sealed record MonitorInfo(int Index, string Name, int Width, int Height, bool Primary);

/// <summary>Respuesta de la PC. Trae su red actual para que el celular la tenga al día.</summary>
public sealed record WelcomeMessage(
    int Version,
    string PcName,
    IReadOnlyList<MonitorInfo> Monitors,
    int CurrentMonitor,
    IReadOnlyList<LanEndpoint> Lan,
    string? TailscaleAddress);

public sealed record VideoConfigMessage(string Codec, int Width, int Height, int Monitor, int Fps, int BitrateKbps);

public sealed record QualityMessage(int BitrateKbps, int Fps);

public sealed record WakeMessage(string Mac);

public sealed record NoticeMessage(string Code, string Message);

public sealed record ByeMessage(string Reason);

public static class SessionModes
{
    /// <summary>Control remoto con video.</summary>
    public const string Session = "session";

    /// <summary>Solo comandos (desvincular, despertar otra PC); no inicia el video.</summary>
    public const string Command = "command";
}

public static class PairRejectReasons
{
    public const string WrongPin = "pin";
    public const string Expired = "expired";
    public const string Locked = "locked";
    public const string NotLan = "not-lan";
    public const string Busy = "busy";
    public const string Closed = "closed";
    public const string BadRequest = "bad-request";
}

public static class ByeReasons
{
    public const string Client = "client";
    public const string Unpaired = "unpaired";
    public const string Replaced = "replaced";
    public const string Kicked = "kicked";
    public const string Shutdown = "shutdown";
}

[JsonSourceGenerationOptions(
    PropertyNamingPolicy = JsonKnownNamingPolicy.CamelCase,
    DefaultIgnoreCondition = JsonIgnoreCondition.Never,
    RespectNullableAnnotations = true,
    RespectRequiredConstructorParameters = true)]
[JsonSerializable(typeof(DiscoveryResponse))]
[JsonSerializable(typeof(PairHello))]
[JsonSerializable(typeof(PairChallenge))]
[JsonSerializable(typeof(PairProof))]
[JsonSerializable(typeof(PairAccept))]
[JsonSerializable(typeof(PairReject))]
[JsonSerializable(typeof(PhoneIdentity))]
[JsonSerializable(typeof(PcIdentity))]
[JsonSerializable(typeof(PairDone))]
[JsonSerializable(typeof(HelloMessage))]
[JsonSerializable(typeof(WelcomeMessage))]
[JsonSerializable(typeof(VideoConfigMessage))]
[JsonSerializable(typeof(QualityMessage))]
[JsonSerializable(typeof(WakeMessage))]
[JsonSerializable(typeof(NoticeMessage))]
[JsonSerializable(typeof(ByeMessage))]
[JsonSerializable(typeof(List<MonitorInfo>))]
public sealed partial class ProtocolJsonContext : JsonSerializerContext;

public static class ProtocolJson
{
    public static byte[] Serialize<T>(T value) =>
        JsonSerializer.SerializeToUtf8Bytes(value, typeof(T), ProtocolJsonContext.Default);

    /// <exception cref="InvalidDataException">El cuerpo no es un JSON válido para el tipo.</exception>
    public static T Deserialize<T>(ReadOnlySpan<byte> utf8)
    {
        try
        {
            var value = JsonSerializer.Deserialize(utf8, typeof(T), ProtocolJsonContext.Default);
            return value is T typed ? typed : throw new InvalidDataException($"JSON vacío para {typeof(T).Name}.");
        }
        catch (JsonException e)
        {
            throw new InvalidDataException($"JSON inválido para {typeof(T).Name}.", e);
        }
    }
}
