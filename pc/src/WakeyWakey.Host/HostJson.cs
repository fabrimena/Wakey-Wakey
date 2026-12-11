using System.Text.Json;
using System.Text.Json.Serialization;
using WakeyWakey.Host.Agent;
using WakeyWakey.Host.Tray;

namespace WakeyWakey.Host;

[JsonSourceGenerationOptions(PropertyNamingPolicy = JsonKnownNamingPolicy.CamelCase)]
[JsonSerializable(typeof(StartVideoRequest))]
[JsonSerializable(typeof(TrayRequest))]
[JsonSerializable(typeof(TrayStatus))]
internal sealed partial class HostJsonContext : JsonSerializerContext;

/// <summary>JSON interno del programa (agente y bandeja); el del protocolo está en ProtocolJson.</summary>
internal static class HostJson
{
    public static byte[] Serialize<T>(T value) =>
        JsonSerializer.SerializeToUtf8Bytes(value, typeof(T), HostJsonContext.Default);

    public static T Deserialize<T>(ReadOnlySpan<byte> utf8)
    {
        try
        {
            return JsonSerializer.Deserialize(utf8, typeof(T), HostJsonContext.Default) is T value
                ? value
                : throw new InvalidDataException($"JSON vacío para {typeof(T).Name}.");
        }
        catch (JsonException e)
        {
            throw new InvalidDataException($"JSON inválido para {typeof(T).Name}.", e);
        }
    }
}
