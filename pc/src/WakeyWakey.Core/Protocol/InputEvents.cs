using System.Buffers.Binary;
using System.Text;

namespace WakeyWakey.Core.Protocol;

public enum MouseButton : byte
{
    Left = 1,
    Right = 2,
    Middle = 3,
}

/// <summary>Un evento de entrada que el celular manda para que la PC lo reproduzca.</summary>
public abstract record InputEvent;

/// <summary>Movimiento relativo del cursor, en píxeles de la pantalla de la PC.</summary>
public sealed record MouseMoveEvent(short Dx, short Dy) : InputEvent;

public sealed record MouseButtonEvent(MouseButton Button, bool Down) : InputEvent;

/// <summary>Rueda del mouse en unidades de Windows (120 = una muesca).</summary>
public sealed record MouseWheelEvent(short Vertical, short Horizontal) : InputEvent;

/// <summary>Tecla por su código virtual de Windows (VK_*).</summary>
public sealed record KeyEvent(ushort VirtualKey, bool Down) : InputEvent;

/// <summary>Texto que se escribe tal cual, sin depender de la distribución del teclado.</summary>
public sealed record TextEvent(string Text) : InputEvent;

/// <summary>Codifica y decodifica los mensajes de entrada (cuerpo binario, big-endian).</summary>
public static class InputCodec
{
    public static (MessageType Type, byte[] Payload) Encode(InputEvent input)
    {
        switch (input)
        {
            case MouseMoveEvent m:
            {
                var p = new byte[4];
                BinaryPrimitives.WriteInt16BigEndian(p, m.Dx);
                BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(2), m.Dy);
                return (MessageType.MouseMove, p);
            }
            case MouseButtonEvent b:
                return (MessageType.MouseButton, [(byte)b.Button, b.Down ? (byte)1 : (byte)0]);
            case MouseWheelEvent w:
            {
                var p = new byte[4];
                BinaryPrimitives.WriteInt16BigEndian(p, w.Vertical);
                BinaryPrimitives.WriteInt16BigEndian(p.AsSpan(2), w.Horizontal);
                return (MessageType.MouseWheel, p);
            }
            case KeyEvent k:
            {
                var p = new byte[3];
                BinaryPrimitives.WriteUInt16BigEndian(p, k.VirtualKey);
                p[2] = k.Down ? (byte)1 : (byte)0;
                return (MessageType.Key, p);
            }
            case TextEvent t:
                return (MessageType.Text, Encoding.UTF8.GetBytes(t.Text));
            default:
                throw new ArgumentException($"Evento no soportado: {input.GetType().Name}", nameof(input));
        }
    }

    /// <summary>
    /// Decodifica un mensaje de entrada. Devuelve false si el tipo no es de entrada o el cuerpo es inválido.
    /// </summary>
    public static bool TryDecode(MessageType type, ReadOnlySpan<byte> payload, out InputEvent? input)
    {
        input = null;
        switch (type)
        {
            case MessageType.MouseMove when payload.Length == 4:
                input = new MouseMoveEvent(FrameCodec.ReadInt16(payload, 0), FrameCodec.ReadInt16(payload, 2));
                return true;

            case MessageType.MouseButton when payload.Length == 2 && Enum.IsDefined((MouseButton)payload[0]):
                input = new MouseButtonEvent((MouseButton)payload[0], payload[1] != 0);
                return true;

            case MessageType.MouseWheel when payload.Length == 4:
                input = new MouseWheelEvent(FrameCodec.ReadInt16(payload, 0), FrameCodec.ReadInt16(payload, 2));
                return true;

            case MessageType.Key when payload.Length == 3:
                var vk = FrameCodec.ReadUInt16(payload, 0);
                if (vk is 0 or > 0xFE)
                {
                    return false;
                }

                input = new KeyEvent(vk, payload[2] != 0);
                return true;

            case MessageType.Text when payload.Length > 0:
                string text;
                try
                {
                    text = new UTF8Encoding(false, throwOnInvalidBytes: true).GetString(payload);
                }
                catch (DecoderFallbackException)
                {
                    return false;
                }

                if (text.Length > ProtocolConstants.MaxTextLength)
                {
                    return false;
                }

                input = new TextEvent(text);
                return true;

            default:
                return false;
        }
    }
}
