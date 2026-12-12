using System.Drawing;
using System.Drawing.Drawing2D;
using System.Runtime.InteropServices;

namespace WakeyWakey.Host.Tray;

/// <summary>
/// Ícono en la bandeja del sistema (corre con el usuario, sin permisos especiales). Muestra el PIN para
/// vincular, la lista de celulares para desvincularlos y avisa cuando empieza una sesión remota.
/// </summary>
internal sealed class TrayApp : ApplicationContext
{
    private readonly TrayClient _client = new();
    private readonly NotifyIcon _notify;
    private readonly System.Windows.Forms.Timer _timer = new() { Interval = 1000 };
    private readonly ToolStripMenuItem _header = new() { Enabled = false };
    private readonly ToolStripMenuItem _pairItem = new("Vincular un celular…");
    private readonly ToolStripMenuItem _devicesItem = new("Celulares vinculados…");
    private readonly ToolStripMenuItem _kickItem = new("Terminar la sesión remota");
    private readonly Icon _idleIcon = TrayIcons.Create(active: false);
    private readonly Icon _activeIcon = TrayIcons.Create(active: true);
    private TrayStatus? _status;
    private bool _connected;
    private bool _polling;
    private PinForm? _pinForm;
    private DevicesForm? _devicesForm;

    private TrayApp()
    {
        var menu = new ContextMenuStrip();
        menu.Items.AddRange([_header, new ToolStripSeparator(), _pairItem, _devicesItem, _kickItem,
            new ToolStripSeparator(), new ToolStripMenuItem("Cerrar este ícono", null, (_, _) => ExitThread())]);
        _pairItem.Click += async (_, _) => await StartPairingAsync();
        _devicesItem.Click += (_, _) => ShowDevices();
        _kickItem.Click += async (_, _) => await SendAsync(new TrayRequest(TrayCommands.Kick));
        _notify = new NotifyIcon { Icon = _idleIcon, ContextMenuStrip = menu, Visible = true, Text = "Wakey-Wakey" };
        _notify.DoubleClick += (_, _) => ShowDevices();
        _timer.Tick += async (_, _) => await PollAsync();
        _timer.Start();
        Render(null);
        _ = PollAsync();
    }

    public static int Run()
    {
        using var single = new Mutex(true, @"Local\WakeyWakey.Tray", out var first);
        if (!first)
        {
            return 0;
        }

        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.Run(new TrayApp());
        return 0;
    }

    internal async Task<TrayStatus?> SendAsync(TrayRequest request)
    {
        var status = await _client.SendAsync(request, CancellationToken.None);
        Render(status);
        return status;
    }

    internal async Task StartPairingAsync()
    {
        var status = await SendAsync(new TrayRequest(TrayCommands.StartPairing));
        if (status is null)
        {
            MessageBox.Show("El servicio de Wakey-Wakey no está corriendo.", "Wakey-Wakey",
                MessageBoxButtons.OK, MessageBoxIcon.Warning);
            return;
        }

        if (_pinForm is null || _pinForm.IsDisposed)
        {
            _pinForm = new PinForm(this);
            _pinForm.FormClosed += (_, _) => _pinForm = null;
        }

        _pinForm.UpdateStatus(status);
        _pinForm.Show();
        _pinForm.Activate();
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            _timer.Dispose();
            _notify.Visible = false;
            _notify.Dispose();
            _idleIcon.Dispose();
            _activeIcon.Dispose();
            _client.Dispose();
        }

        base.Dispose(disposing);
    }

    private void ShowDevices()
    {
        if (_devicesForm is null || _devicesForm.IsDisposed)
        {
            _devicesForm = new DevicesForm(this);
            _devicesForm.FormClosed += (_, _) => _devicesForm = null;
        }

        if (_status is not null)
        {
            _devicesForm.UpdateStatus(_status);
        }

        _devicesForm.Show();
        _devicesForm.Activate();
    }

    private async Task PollAsync()
    {
        if (_polling)
        {
            return;
        }

        _polling = true;
        try
        {
            await SendAsync(new TrayRequest(TrayCommands.Status));
        }
        finally
        {
            _polling = false;
        }
    }

    private void Render(TrayStatus? status)
    {
        var previous = _status;
        _status = status;
        _connected = status is not null;
        _pairItem.Enabled = _connected;
        _devicesItem.Enabled = _connected;
        _kickItem.Visible = status?.Session is not null;

        if (status is null)
        {
            _header.Text = "Servicio detenido";
            _notify.Text = "Wakey-Wakey: servicio detenido";
            _notify.Icon = _idleIcon;
            return;
        }

        var session = status.Session;
        _header.Text = session is null ? $"Wakey-Wakey {status.Version}" : $"En uso desde {session.DeviceName}";
        _notify.Icon = session is null ? _idleIcon : _activeIcon;
        _notify.Text = Truncate(session is null
            ? $"Wakey-Wakey: {status.Devices.Count} celular(es) vinculado(s)"
            : $"Wakey-Wakey: controlada desde {session.DeviceName}");

        // Aviso al empezar una sesión remota, para que quien está frente a la PC lo sepa.
        if (session is not null && previous?.Session?.StartedAt != session.StartedAt)
        {
            _notify.ShowBalloonTip(5000, "Control remoto iniciado",
                $"{session.DeviceName} está controlando esta PC" + (session.Remote ? " desde fuera de casa." : "."),
                ToolTipIcon.Info);
        }

        if (status.Problem is { } problem && previous?.Problem != problem)
        {
            _notify.ShowBalloonTip(8000, "Wakey-Wakey", problem, ToolTipIcon.Warning);
        }

        if (!status.PairingOpen && previous?.PairingOpen == true && status.LastEvent is { } pairingEvent &&
            _pinForm is null)
        {
            _notify.ShowBalloonTip(4000, "Wakey-Wakey", pairingEvent, ToolTipIcon.Info);
        }

        _pinForm?.UpdateStatus(status);
        _devicesForm?.UpdateStatus(status);
    }

    // El texto del ícono admite como máximo 127 caracteres.
    private static string Truncate(string text) => text.Length <= 120 ? text : text[..120] + "…";
}

/// <summary>Ícono dibujado en tiempo de ejecución: símbolo de encendido ámbar (verde durante una sesión).</summary>
internal static class TrayIcons
{
    public static Icon Create(bool active)
    {
        using var bitmap = new Bitmap(32, 32);
        using (var g = Graphics.FromImage(bitmap))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Color.Transparent);
            var color = active ? Color.FromArgb(0x5C, 0xD6, 0x8A) : Color.FromArgb(0xF5, 0xC2, 0x6B);
            using var pen = new Pen(color, 4f) { StartCap = LineCap.Round, EndCap = LineCap.Round };
            g.DrawArc(pen, 5, 6, 22, 22, -60, 300);
            g.DrawLine(pen, 16, 3, 16, 15);
        }

        var handle = bitmap.GetHicon();
        try
        {
            return (Icon)Icon.FromHandle(handle).Clone();
        }
        finally
        {
            DestroyIcon(handle);
        }
    }

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DestroyIcon(nint handle);
}
