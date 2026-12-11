using System.Collections.Concurrent;
using System.Runtime.InteropServices;
using WakeyWakey.Core.Protocol;
using WakeyWakey.Host.Native;

namespace WakeyWakey.Host.Capture;

/// <summary>
/// Reproduce la entrada del celular con SendInput y vigila la posición del cursor. Todo ocurre en un
/// hilo propio que se mueve al escritorio que recibe la entrada (el normal, la pantalla de inicio de
/// sesión o el de UAC), así que también funciona antes de iniciar sesión cuando corre como SYSTEM.
/// </summary>
internal sealed class InputInjector : IDisposable
{
    private readonly BlockingCollection<InputEvent> _queue = new(new ConcurrentQueue<InputEvent>(), 4096);
    private readonly Thread _thread;
    private readonly HashSet<ushort> _keysDown = [];
    private readonly HashSet<MouseButton> _buttonsDown = [];
    private volatile bool _running = true;
    private volatile bool _releaseRequested;
    private string? _desktop;
    private Win32.Point _lastCursor = new() { X = int.MinValue };
    private bool _lastVisible;
    private MonitorInfoEx? _monitor;

    public InputInjector()
    {
        _thread = new Thread(Run) { IsBackground = true, Name = "wakey-input", Priority = ThreadPriority.Highest };
        _thread.Start();
    }

    /// <summary>Posición del cursor relativa a la pantalla que se transmite.</summary>
    public event Action<int, int, bool>? CursorMoved;

    /// <summary>Pantalla que se transmite (para convertir la posición del cursor).</summary>
    public MonitorInfoEx? Monitor
    {
        get => _monitor;
        set
        {
            _monitor = value;
            _lastCursor = new Win32.Point { X = int.MinValue };
        }
    }

    public void Enqueue(InputEvent input) => _queue.TryAdd(input);

    /// <summary>Suelta en el hilo de entrada las teclas y botones que hayan quedado presionados.</summary>
    public void ReleaseHeld() => _releaseRequested = true;

    public void Dispose()
    {
        _running = false;
        _queue.CompleteAdding();
        _thread.Join(1000);
        _queue.Dispose();
    }

    private void Run()
    {
        try
        {
            while (_running)
            {
                if (_queue.TryTake(out var input, 16))
                {
                    SyncDesktop();
                    Handle(input);
                    while (_queue.TryTake(out var next))
                    {
                        Handle(next);
                    }
                }
                else
                {
                    SyncDesktop();
                }

                if (_releaseRequested)
                {
                    _releaseRequested = false;
                    ReleaseAll();
                }

                PollCursor();
            }
        }
        catch (InvalidOperationException)
        {
            // La cola se cerró.
        }
        finally
        {
            ReleaseAll();
        }
    }

    /// <summary>Mueve el hilo al escritorio que recibe la entrada si cambió (inicio de sesión, UAC).</summary>
    private void SyncDesktop()
    {
        var desktop = Win32.OpenInputDesktop(0, false, Win32.MaximumAllowed);
        if (desktop == 0)
        {
            return;
        }

        var name = Win32.GetDesktopName(desktop);
        if (name == _desktop)
        {
            Win32.CloseDesktop(desktop);
            return;
        }

        if (Win32.SetThreadDesktop(desktop))
        {
            _desktop = name;
            Log.Info($"La entrada ahora va al escritorio {name}.");
        }
        else
        {
            Win32.CloseDesktop(desktop);
        }
    }

    private void Handle(InputEvent input)
    {
        switch (input)
        {
            case MouseMoveEvent move:
                MoveRelative(move.Dx, move.Dy);
                break;
            case MouseButtonEvent button:
                Button(button.Button, button.Down);
                break;
            case MouseWheelEvent wheel:
                if (wheel.Vertical != 0)
                {
                    SendMouse(0, 0, wheel.Vertical, Win32.MouseEventWheel);
                }

                if (wheel.Horizontal != 0)
                {
                    SendMouse(0, 0, wheel.Horizontal, Win32.MouseEventHWheel);
                }

                break;
            case KeyEvent key:
                Key(key.VirtualKey, key.Down);
                break;
            case TextEvent text:
                Type(text.Text);
                break;
        }
    }

    /// <summary>
    /// Movimiento relativo convertido a posición absoluta: así no se aplica la aceleración de Windows
    /// encima de la del celular, y el cursor se queda dentro del escritorio.
    /// </summary>
    private void MoveRelative(int dx, int dy)
    {
        if (!Win32.GetCursorPos(out var position))
        {
            return;
        }

        var left = Win32.GetSystemMetrics(Win32.SmXVirtualScreen);
        var top = Win32.GetSystemMetrics(Win32.SmYVirtualScreen);
        var width = Math.Max(1, Win32.GetSystemMetrics(Win32.SmCxVirtualScreen));
        var height = Math.Max(1, Win32.GetSystemMetrics(Win32.SmCyVirtualScreen));

        var x = Math.Clamp(position.X + dx, left, left + width - 1);
        var y = Math.Clamp(position.Y + dy, top, top + height - 1);
        var nx = (int)Math.Round((x - left) * 65535.0 / Math.Max(1, width - 1));
        var ny = (int)Math.Round((y - top) * 65535.0 / Math.Max(1, height - 1));
        SendMouse(nx, ny, 0, Win32.MouseEventMove | Win32.MouseEventAbsolute | Win32.MouseEventVirtualDesk);
    }

    private void Button(MouseButton button, bool down)
    {
        var flags = (button, down) switch
        {
            (MouseButton.Left, true) => Win32.MouseEventLeftDown,
            (MouseButton.Left, false) => Win32.MouseEventLeftUp,
            (MouseButton.Right, true) => Win32.MouseEventRightDown,
            (MouseButton.Right, false) => Win32.MouseEventRightUp,
            (MouseButton.Middle, true) => Win32.MouseEventMiddleDown,
            _ => Win32.MouseEventMiddleUp,
        };
        if (down)
        {
            _buttonsDown.Add(button);
        }
        else
        {
            _buttonsDown.Remove(button);
        }

        SendMouse(0, 0, 0, flags);
    }

    private void Key(ushort virtualKey, bool down)
    {
        var flags = down ? 0u : Win32.KeyEventKeyUp;
        if (IsExtended(virtualKey))
        {
            flags |= Win32.KeyEventExtendedKey;
        }

        if (down)
        {
            _keysDown.Add(virtualKey);
        }
        else
        {
            _keysDown.Remove(virtualKey);
        }

        var scan = (ushort)Win32.MapVirtualKeyW(virtualKey, Win32.MapVkToVsc);
        Send([KeyboardInput(virtualKey, scan, flags)]);
    }

    /// <summary>Escribe texto como caracteres Unicode: no depende de la distribución del teclado de la PC.</summary>
    private void Type(string text)
    {
        var inputs = new List<Win32.Input>(text.Length * 2);
        foreach (var c in text)
        {
            if (c is '\r' or '\n')
            {
                inputs.Add(KeyboardInput(0x0D, 0, 0));
                inputs.Add(KeyboardInput(0x0D, 0, Win32.KeyEventKeyUp));
                continue;
            }

            if (c == '\t')
            {
                inputs.Add(KeyboardInput(0x09, 0, 0));
                inputs.Add(KeyboardInput(0x09, 0, Win32.KeyEventKeyUp));
                continue;
            }

            inputs.Add(KeyboardInput(0, c, Win32.KeyEventUnicode));
            inputs.Add(KeyboardInput(0, c, Win32.KeyEventUnicode | Win32.KeyEventKeyUp));
        }

        Send([.. inputs]);
    }

    /// <summary>Al terminar la sesión se sueltan las teclas y botones que hayan quedado presionados.</summary>
    private void ReleaseAll()
    {
        foreach (var key in _keysDown.ToArray())
        {
            Key(key, false);
        }

        foreach (var button in _buttonsDown.ToArray())
        {
            Button(button, false);
        }
    }

    private void PollCursor()
    {
        var info = new Win32.CursorInfo { Size = Marshal.SizeOf<Win32.CursorInfo>() };
        if (!Win32.GetCursorInfo(ref info))
        {
            return;
        }

        var visible = (info.Flags & Win32.CursorShowing) != 0;
        var position = info.ScreenPosition;
        if (position.X == _lastCursor.X && position.Y == _lastCursor.Y && visible == _lastVisible)
        {
            return;
        }

        _lastCursor = position;
        _lastVisible = visible;
        var monitor = _monitor;
        if (monitor is null)
        {
            return;
        }

        var x = position.X - monitor.Left;
        var y = position.Y - monitor.Top;
        var inside = x >= 0 && y >= 0 && x < monitor.Width && y < monitor.Height;
        CursorMoved?.Invoke(Math.Clamp(x, 0, monitor.Width - 1), Math.Clamp(y, 0, monitor.Height - 1), visible && inside);
    }

    private static bool IsExtended(ushort vk) => vk is
        0x21 or 0x22 or 0x23 or 0x24 or // RePág, AvPág, Fin, Inicio
        0x25 or 0x26 or 0x27 or 0x28 or // flechas
        0x2D or 0x2E or // Insert, Supr
        0x5B or 0x5C or 0x5D or // Win izquierda/derecha, menú
        0x6F or 0x90 or // división del teclado numérico, Bloq Num
        0xA3 or 0xA5; // Ctrl y Alt derechos

    private static Win32.Input KeyboardInput(ushort vk, ushort scan, uint flags) => new()
    {
        Type = Win32.InputKeyboard,
        Data = new Win32.InputUnion
        {
            Keyboard = new Win32.KeyboardInput { VirtualKey = vk, ScanCode = scan, Flags = flags },
        },
    };

    private static void SendMouse(int dx, int dy, int data, uint flags) => Send([
        new Win32.Input
        {
            Type = Win32.InputMouse,
            Data = new Win32.InputUnion
            {
                Mouse = new Win32.MouseInput { Dx = dx, Dy = dy, MouseData = data, Flags = flags },
            },
        },
    ]);

    private static void Send(Win32.Input[] inputs)
    {
        if (inputs.Length > 0)
        {
            Win32.SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<Win32.Input>());
        }
    }
}
