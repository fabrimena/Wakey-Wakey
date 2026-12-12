using System.Security.AccessControl;
using System.Security.Principal;

namespace WakeyWakey.Host;

/// <summary>Carpetas del programa.</summary>
internal static class AppPaths
{
    public const string ServiceName = "WakeyWakey";

    /// <summary>Instalación. Solo los administradores pueden escribir aquí: el servicio corre como SYSTEM.</summary>
    public static string InstallDirectory =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Wakey-Wakey");

    public static string InstalledExecutable => Path.Combine(InstallDirectory, "WakeyWakey.exe");

    /// <summary>Datos del servicio: identidad de la PC, celulares vinculados y registros.</summary>
    public static string ServiceDataDirectory =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "WakeyWakey");

    public static string ServiceLogDirectory => Path.Combine(ServiceDataDirectory, "logs");

    /// <summary>Datos del modo de desarrollo (identidad y vinculaciones propias, separadas del servicio).</summary>
    public static string DevelopmentDataDirectory =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "WakeyWakey", "dev");

    /// <summary>
    /// FFmpeg incluido junto al programa. En modo de desarrollo también se busca en el PATH; el servicio
    /// solo usa el incluido, para no ejecutar como SYSTEM algo de una carpeta que un usuario pueda cambiar.
    /// </summary>
    public static string? FindFfmpeg(bool development)
    {
        var bundled = Path.Combine(AppContext.BaseDirectory, "ffmpeg", "ffmpeg.exe");
        if (File.Exists(bundled))
        {
            return bundled;
        }

        if (!development)
        {
            return null;
        }

        var fromEnvironment = Environment.GetEnvironmentVariable("WAKEY_FFMPEG");
        if (!string.IsNullOrWhiteSpace(fromEnvironment) && File.Exists(fromEnvironment))
        {
            return fromEnvironment;
        }

        var path = Environment.GetEnvironmentVariable("PATH") ?? string.Empty;
        return path.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Select(directory => Path.Combine(directory, "ffmpeg.exe"))
            .FirstOrDefault(File.Exists);
    }

    /// <summary>
    /// Crea la carpeta de datos del servicio con permisos solo para SYSTEM y los administradores (sin
    /// heredar los de ProgramData, que deja leer a cualquier usuario).
    /// </summary>
    public static void SecureServiceDataDirectory()
    {
        var directory = Directory.CreateDirectory(ServiceDataDirectory);
        var security = new DirectorySecurity();
        security.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        const InheritanceFlags inherit = InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit;
        foreach (var sid in new[] { WellKnownSidType.LocalSystemSid, WellKnownSidType.BuiltinAdministratorsSid })
        {
            security.AddAccessRule(new FileSystemAccessRule(
                new SecurityIdentifier(sid, null), FileSystemRights.FullControl, inherit, PropagationFlags.None,
                AccessControlType.Allow));
        }

        directory.SetAccessControl(security);
    }
}
