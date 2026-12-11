using System.Drawing;
using System.Globalization;

namespace WakeyWakey.Host.Tray;

/// <summary>Celulares vinculados, con la opción de desvincularlos.</summary>
internal sealed class DevicesForm : Form
{
    private readonly TrayApp _app;
    private readonly ListView _list = new()
    {
        Dock = DockStyle.Fill,
        View = View.Details,
        FullRowSelect = true,
        MultiSelect = false,
        HideSelection = false,
    };

    private readonly Button _unpair = new() { Text = "Desvincular", Width = 120, Height = 32, Enabled = false };
    private readonly Button _pair = new() { Text = "Vincular otro…", Width = 120, Height = 32 };
    private readonly Label _empty = new()
    {
        Text = "No hay celulares vinculados.",
        Dock = DockStyle.Fill,
        TextAlign = ContentAlignment.MiddleCenter,
        Visible = false,
    };

    private string _rendered = string.Empty;

    public DevicesForm(TrayApp app)
    {
        _app = app;
        Text = "Celulares vinculados";
        StartPosition = FormStartPosition.CenterScreen;
        AutoScaleMode = AutoScaleMode.Dpi;
        ClientSize = new Size(560, 300);
        MinimumSize = new Size(420, 240);
        Padding = new Padding(8);

        _list.Columns.Add("Celular", 200);
        _list.Columns.Add("Vinculado", 150);
        _list.Columns.Add("Última conexión", 150);
        _list.SelectedIndexChanged += (_, _) => _unpair.Enabled = _list.SelectedItems.Count == 1;

        var buttons = new FlowLayoutPanel { Dock = DockStyle.Bottom, FlowDirection = FlowDirection.RightToLeft, Height = 44 };
        buttons.Controls.Add(_unpair);
        buttons.Controls.Add(_pair);
        Controls.Add(_list);
        Controls.Add(_empty);
        Controls.Add(buttons);

        _unpair.Click += async (_, _) => await UnpairSelectedAsync();
        _pair.Click += async (_, _) => await _app.StartPairingAsync();
    }

    public void UpdateStatus(TrayStatus status)
    {
        // Solo se redibuja si algo cambió, para no perder la selección cada segundo.
        var key = string.Join('|', status.Devices.Select(d => $"{d.Id}:{d.Name}:{d.LastConnectedAt}"));
        if (key == _rendered)
        {
            return;
        }

        _rendered = key;
        var selected = _list.SelectedItems.Count == 1 ? (string?)_list.SelectedItems[0].Tag : null;
        _list.BeginUpdate();
        _list.Items.Clear();
        foreach (var device in status.Devices.OrderBy(d => d.Name, StringComparer.CurrentCultureIgnoreCase))
        {
            var item = new ListViewItem([device.Name, Format(device.PairedAt), Format(device.LastConnectedAt)])
            {
                Tag = device.Id,
                Selected = device.Id == selected,
            };
            _list.Items.Add(item);
        }

        _list.EndUpdate();
        _empty.Visible = status.Devices.Count == 0;
        _list.Visible = status.Devices.Count > 0;
        _unpair.Enabled = _list.SelectedItems.Count == 1;
    }

    private async Task UnpairSelectedAsync()
    {
        if (_list.SelectedItems.Count != 1 || _list.SelectedItems[0].Tag is not string id)
        {
            return;
        }

        var name = _list.SelectedItems[0].Text;
        var answer = MessageBox.Show(this,
            $"¿Desvincular \"{name}\"?\n\nEse celular ya no podrá encender ni controlar esta PC hasta que lo " +
            "vuelvas a vincular con un PIN nuevo.",
            "Desvincular", MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2);
        if (answer == DialogResult.Yes)
        {
            await _app.SendAsync(new TrayRequest(TrayCommands.Unpair, id));
        }
    }

    private static string Format(DateTimeOffset? when) =>
        when?.ToLocalTime().ToString("dd/MM/yyyy HH:mm", CultureInfo.CurrentCulture) ?? "Nunca";
}
