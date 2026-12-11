using System.Globalization;
using System.Text;

namespace WakeyWakey.Host;

/// <summary>
/// Registro en archivo (y en consola en modo de desarrollo). Nunca se registran PINs, llaves ni nada
/// que sirva para conectarse; solo eventos y errores.
/// </summary>
internal static class Log
{
    private static readonly Lock Gate = new();
    private static string? _directory;
    private static string _prefix = "wakey";
    private static bool _console;

    public static void Configure(string directory, string prefix, bool console)
    {
        _directory = directory;
        _prefix = prefix;
        _console = console;
        Directory.CreateDirectory(directory);
        DeleteOld(directory);
    }

    public static void Info(string message) => Write("INFO", message, null);

    public static void Warn(string message, Exception? error = null) => Write("WARN", message, error);

    public static void Error(string message, Exception? error = null) => Write("ERROR", message, error);

    private static void Write(string level, string message, Exception? error)
    {
        var line = new StringBuilder()
            .Append(DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss.fff", CultureInfo.InvariantCulture))
            .Append(' ').Append(level).Append(' ').Append(message);
        if (error is not null)
        {
            line.Append(" | ").Append(error.GetType().Name).Append(": ").Append(error.Message);
        }

        var text = line.ToString();
        lock (Gate)
        {
            if (_console)
            {
                Console.WriteLine(text);
            }

            if (_directory is null)
            {
                return;
            }

            try
            {
                var file = Path.Combine(_directory, $"{_prefix}-{DateTime.Now:yyyyMMdd}.log");
                File.AppendAllText(file, text + Environment.NewLine);
            }
            catch (IOException)
            {
                // Sin registro antes que tumbar el servicio.
            }
        }
    }

    /// <summary>Conserva solo los registros de los últimos 7 días.</summary>
    private static void DeleteOld(string directory)
    {
        try
        {
            foreach (var file in Directory.EnumerateFiles(directory, "*.log"))
            {
                if (File.GetLastWriteTime(file) < DateTime.Now.AddDays(-7))
                {
                    File.Delete(file);
                }
            }
        }
        catch (IOException)
        {
        }
        catch (UnauthorizedAccessException)
        {
        }
    }
}
