namespace WakeyWakey.Core.Protocol;

/// <summary>
/// Tipo de cada mensaje. Va en el primer byte de la cabecera. Ver docs/protocolo.md.
/// </summary>
public enum MessageType : byte
{
    // Vinculación (puerto 47801, sin TLS; el PIN se verifica con SRP-6a).
    PairHello = 0x01,
    PairChallenge = 0x02,
    PairProof = 0x03,
    PairAccept = 0x04,
    PairReject = 0x05,
    PairPhoneIdentity = 0x06,
    PairPcIdentity = 0x07,
    PairDone = 0x08,

    // Inicio de la conexión de control (puerto 47802, TLS 1.3 mutuo).
    Hello = 0x10,
    Welcome = 0x11,

    // Entrada: celular → PC. Cuerpo binario, big-endian.
    MouseMove = 0x20,
    MouseButton = 0x21,
    MouseWheel = 0x22,
    Key = 0x23,
    Text = 0x24,

    // Control de la sesión: celular → PC.
    SelectMonitor = 0x30,
    SetQuality = 0x31,
    RequestKeyFrame = 0x32,
    Ping = 0x33,

    // Comandos: celular → PC.
    Wake = 0x40,
    Unpair = 0x41,
    Bye = 0x42,

    // Video y estado: PC → celular.
    VideoConfig = 0x50,
    VideoFrame = 0x51,
    Cursor = 0x52,
    Pong = 0x53,
    Monitors = 0x54,
    Notice = 0x5F,
}
