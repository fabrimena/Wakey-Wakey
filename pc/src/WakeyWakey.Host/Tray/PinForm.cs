using System.Drawing;

namespace WakeyWakey.Host.Tray;

/// <summary>Ventana con el PIN de vinculación y su cuenta regresiva.</summary>
internal sealed class PinForm : Form
{
    private readonly TrayApp _app;
    private readonly Label _title = new()
    {
        Text = "En la app del celular toca \"Agregar equipo\" e ingresa este PIN:",
        AutoSize = false,
        Dock = DockStyle.Top,
        Height = 48,
        TextAlign = ContentAlignment.MiddleCenter,
    };

    private readonly Label _pin = new()
    {
        AutoSize = false,
        Dock = DockStyle.Top,
        Height = 80,
        TextAlign = ContentAlignment.MiddleCenter,
        Font = new Font("Consolas", 36f, FontStyle.Bold),
    };

    private readonly Label _detail = new()
    {
        AutoSize = false,
        Dock = DockStyle.Top,
        Height = 48,
        TextAlign = ContentAlignment.MiddleCenter,
    };

    private readonly Button _button = new() { Text = "Cancelar", Width = 120, Height = 32 };
    private readonly System.Windows.Forms.Timer _countdown = new() { Interval = 250 };
    private TrayStatus? _status;

    public PinForm(TrayApp app)
    {
        _app = app;
        Text = "Vincular un celular";
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        MinimizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        TopMost = true;
        ShowInTaskbar = true;
        AutoScaleMode = AutoScaleMode.Dpi;
        ClientSize = new Size(420, 240);
        Padding = new Padding(12);

        var buttons = new FlowLayoutPanel { Dock = DockStyle.Bottom, FlowDirection = FlowDirection.RightToLeft, Height = 44 };
        buttons.Controls.Add(_button);
        Controls.Add(_detail);
        Controls.Add(_pin);
        Controls.Add(_title);
        Controls.Add(buttons);
        _button.Click += (_, _) => Close();
        _countdown.Tick += (_, _) => RenderCountdown();
        _countdown.Start();
    }

    public void UpdateStatus(TrayStatus status)
    {
        _status = status;
        if (status.PairingOpen && status.Pin is { Length: 6 } pin)
        {
            _pin.Text = $"{pin[..3]} {pin[3..]}";
            _pin.ForeColor = SystemColors.ControlText;
            _button.Text = "Cancelar";
        }
        else
        {
            _pin.Text = "------";
            _pin.ForeColor = SystemColors.GrayText;
            _button.Text = "Cerrar";
        }

        RenderCountdown();
    }

    protected override async void OnFormClosing(FormClosingEventArgs e)
    {
        base.OnFormClosing(e);
        _countdown.Stop();
        if (_status?.PairingOpen == true)
        {
            // Cerrar la ventana invalida el PIN.
            await _app.SendAsync(new TrayRequest(TrayCommands.CancelPairing));
        }
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            _countdown.Dispose();
            _pin.Font.Dispose();
        }

        base.Dispose(disposing);
    }

    private void RenderCountdown()
    {
        if (_status is not { } status)
        {
            return;
        }

        if (status.PairingOpen && status.PairingExpiresAt is { } expires)
        {
            var left = expires - DateTimeOffset.UtcNow;
            if (left < TimeSpan.Zero)
            {
                left = TimeSpan.Zero;
            }

            var attempts = status.LastEvent is { } last ? last + "\n" : string.Empty;
            _detail.Text = $"{attempts}El PIN vence en {(int)left.TotalMinutes}:{left.Seconds:00}. " +
                "Ambos deben estar en la misma red.";
        }
        else
        {
            _detail.Text = status.LastEvent ?? "La vinculación está cerrada.";
        }
    }
}
