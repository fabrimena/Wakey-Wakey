using System.Text.Json;
using System.Text.Json.Serialization;

namespace WakeyWakey.Core.Devices;

/// <summary>Un celular vinculado. La PC solo acepta conexiones cuyo certificado tenga esta huella.</summary>
public sealed record PairedDevice(
    string Id,
    string Name,
    string CertificateSha256,
    DateTimeOffset PairedAt,
    DateTimeOffset? LastConnectedAt);

[JsonSourceGenerationOptions(PropertyNamingPolicy = JsonKnownNamingPolicy.CamelCase, WriteIndented = true)]
[JsonSerializable(typeof(List<PairedDevice>))]
internal sealed partial class DeviceJsonContext : JsonSerializerContext;

/// <summary>
/// Lista de celulares vinculados guardada en un archivo JSON. La carpeta que lo contiene solo la
/// pueden leer y escribir SYSTEM y los administradores (lo configura el instalador).
/// </summary>
public sealed class DeviceStore
{
    private readonly string _path;
    private readonly Lock _lock = new();
    private List<PairedDevice> _devices;

    public DeviceStore(string path)
    {
        _path = path;
        _devices = Load(path);
    }

    public event Action? Changed;

    public IReadOnlyList<PairedDevice> All
    {
        get
        {
            lock (_lock)
            {
                return [.. _devices];
            }
        }
    }

    public PairedDevice? FindByFingerprint(string sha256)
    {
        lock (_lock)
        {
            return _devices.FirstOrDefault(d =>
                string.Equals(d.CertificateSha256, sha256, StringComparison.OrdinalIgnoreCase));
        }
    }

    /// <summary>Agrega un celular. Si ya existía (mismo id o mismo certificado), lo reemplaza.</summary>
    public void Add(PairedDevice device)
    {
        lock (_lock)
        {
            _devices.RemoveAll(d => d.Id == device.Id ||
                string.Equals(d.CertificateSha256, device.CertificateSha256, StringComparison.OrdinalIgnoreCase));
            _devices.Add(device);
            Save();
        }

        Changed?.Invoke();
    }

    public bool Remove(string id)
    {
        bool removed;
        lock (_lock)
        {
            removed = _devices.RemoveAll(d => d.Id == id) > 0;
            if (removed)
            {
                Save();
            }
        }

        if (removed)
        {
            Changed?.Invoke();
        }

        return removed;
    }

    public void MarkConnected(string id, DateTimeOffset when)
    {
        lock (_lock)
        {
            var index = _devices.FindIndex(d => d.Id == id);
            if (index < 0)
            {
                return;
            }

            _devices[index] = _devices[index] with { LastConnectedAt = when };
            Save();
        }
    }

    private static List<PairedDevice> Load(string path)
    {
        if (!File.Exists(path))
        {
            return [];
        }

        try
        {
            using var stream = File.OpenRead(path);
            return JsonSerializer.Deserialize(stream, DeviceJsonContext.Default.ListPairedDevice) ?? [];
        }
        catch (JsonException)
        {
            // Un archivo dañado no debe permitir conexiones: se empieza sin dispositivos vinculados.
            File.Copy(path, path + ".danado", overwrite: true);
            return [];
        }
    }

    private void Save()
    {
        Directory.CreateDirectory(Path.GetDirectoryName(_path)!);
        var temp = _path + ".tmp";
        using (var stream = File.Create(temp))
        {
            JsonSerializer.Serialize(stream, _devices, DeviceJsonContext.Default.ListPairedDevice);
        }

        File.Move(temp, _path, overwrite: true);
    }
}
