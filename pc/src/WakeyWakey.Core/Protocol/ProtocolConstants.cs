namespace WakeyWakey.Core.Protocol;

/// <summary>Puertos y constantes del protocolo. Deben coincidir con la app de Android.</summary>
public static class ProtocolConstants
{
    public const int Version = 1;

    /// <summary>UDP. El celular pregunta por difusión qué PCs hay en la red local.</summary>
    public const int DiscoveryPort = 47800;

    /// <summary>TCP. Solo escucha mientras la PC muestra un PIN y solo acepta la red local.</summary>
    public const int PairingPort = 47801;

    /// <summary>TCP con TLS 1.3 y autenticación mutua. Control remoto y comandos.</summary>
    public const int ControlPort = 47802;

    /// <summary>UDP. Puerto estándar del paquete mágico de Wake-on-LAN.</summary>
    public const int WakeOnLanPort = 9;

    /// <summary>Pregunta de descubrimiento que envía el celular.</summary>
    public static ReadOnlySpan<byte> DiscoveryRequest => "WAKEY1?"u8;

    /// <summary>Prefijo de la respuesta de descubrimiento; le sigue un JSON.</summary>
    public static ReadOnlySpan<byte> DiscoveryResponsePrefix => "WAKEY1!"u8;

    /// <summary>Tamaño máximo de un mensaje que envía el celular (entrada y comandos).</summary>
    public const int MaxClientPayload = 64 * 1024;

    /// <summary>Tamaño máximo de un mensaje que envía la PC (un fotograma clave cabe de sobra).</summary>
    public const int MaxServerPayload = FrameCodec.MaxPayload;

    /// <summary>Texto máximo en un solo mensaje de teclado.</summary>
    public const int MaxTextLength = 1024;
}
