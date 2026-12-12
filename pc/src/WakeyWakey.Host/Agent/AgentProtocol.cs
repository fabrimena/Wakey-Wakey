using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Host.Agent;

/// <summary>
/// Mensajes entre el servicio y el agente por una tubería con nombre que solo SYSTEM puede abrir.
/// Reutiliza los tipos del protocolo para la entrada, el video y el cursor, y agrega estos.
/// </summary>
internal static class AgentProtocol
{
    /// <summary>Agente → servicio. Primer mensaje: el token que el servicio le pasó al iniciarlo.</summary>
    public const MessageType Hello = (MessageType)0x70;

    /// <summary>Servicio → agente. JSON <see cref="StartVideoRequest"/>.</summary>
    public const MessageType StartVideo = (MessageType)0x71;

    public const MessageType StopVideo = (MessageType)0x72;

    /// <summary>Servicio → agente; el agente responde con <see cref="MessageType.Monitors"/>.</summary>
    public const MessageType GetMonitors = (MessageType)0x74;
}

internal sealed record StartVideoRequest(int Monitor, int BitrateKbps, int Fps);
