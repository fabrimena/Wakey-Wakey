using System.Globalization;

namespace WakeyWakey.Core.Video;

/// <summary>Codificadores H.264 que se prueban, en orden: primero los de la tarjeta de video.</summary>
public enum VideoEncoder
{
    /// <summary>AMD (AMF).</summary>
    Amf,

    /// <summary>NVIDIA (NVENC).</summary>
    Nvenc,

    /// <summary>Por software (x264). Funciona en cualquier PC pero usa la CPU.</summary>
    Software,
}

/// <summary>Qué capturar y cómo comprimirlo.</summary>
/// <param name="Rotation">
/// Giro de la pantalla en Windows (0, 90, 180 o 270, como lo reporta DXGI). Desktop Duplication
/// entrega la imagen sin girar, así que hay que girarla antes de codificar.
/// </param>
public sealed record CaptureSettings(int OutputIndex, int Fps, int BitrateKbps, VideoEncoder Encoder, int Rotation = 0)
{
    public const int MinBitrateKbps = 1_000;
    public const int MaxBitrateKbps = 50_000;

    public CaptureSettings Normalized() => this with
    {
        Fps = Math.Clamp(Fps, 15, 120),
        BitrateKbps = Math.Clamp(BitrateKbps, MinBitrateKbps, MaxBitrateKbps),
        OutputIndex = Math.Max(0, OutputIndex),
        Rotation = Rotation is 90 or 180 or 270 ? Rotation : 0,
    };
}

/// <summary>
/// Arma la línea de comandos de FFmpeg. La captura usa ddagrab (Desktop Duplication): la imagen se
/// queda en la tarjeta de video y el codificador por hardware la toma de ahí, sin copias a la CPU.
/// La salida es FLV por la tubería estándar: cada fotograma llega con su longitud.
/// </summary>
public static class FfmpegArguments
{
    public static IReadOnlyList<string> Build(CaptureSettings settings)
    {
        var s = settings.Normalized();
        var bitrate = s.BitrateKbps.ToString(CultureInfo.InvariantCulture) + "k";
        // Búfer de 2 fotogramas: el codificador no puede acumular datos, así que no agrega latencia.
        var buffer = Math.Max(200, s.BitrateKbps * 2 / s.Fps).ToString(CultureInfo.InvariantCulture) + "k";
        var gop = (s.Fps * 3).ToString(CultureInfo.InvariantCulture);

        var args = new List<string>
        {
            "-hide_banner", "-nostdin", "-nostats", "-loglevel", "error",
            "-filter_complex", Filter(s),
        };

        switch (s.Encoder)
        {
            case VideoEncoder.Amf:
                args.AddRange([
                    "-c:v", "h264_amf",
                    "-usage", "ultralowlatency",
                    "-quality", "speed",
                    "-rc", "cbr",
                ]);
                break;
            case VideoEncoder.Nvenc:
                args.AddRange([
                    "-c:v", "h264_nvenc",
                    "-preset", "p1",
                    "-tune", "ull",
                    "-zerolatency", "1",
                    "-delay", "0",
                    "-rc", "cbr",
                ]);
                break;
            default:
                args.AddRange([
                    "-c:v", "libx264",
                    "-preset", "ultrafast",
                    "-tune", "zerolatency",
                    "-pix_fmt", "yuv420p",
                ]);
                break;
        }

        args.AddRange([
            "-b:v", bitrate,
            "-maxrate", bitrate,
            "-bufsize", buffer,
            "-bf", "0",
            "-g", gop,
            "-an",
            "-f", "flv",
            "-flvflags", "no_duration_filesize",
            "-flush_packets", "1",
            "pipe:1",
        ]);
        return args;
    }

    /// <summary>
    /// Cadena de filtros. Sin giro, la imagen no sale de la tarjeta de video: con AMD, vpp_amf la pasa a
    /// NV12 (h264_amf no acepta directamente las texturas de ddagrab). Con giro, se copia a memoria y se
    /// gira con la CPU (unos milisegundos), porque no hay un filtro de giro por hardware.
    /// </summary>
    internal static string Filter(CaptureSettings s)
    {
        var capture = $"ddagrab=output_idx={s.OutputIndex}:framerate={s.Fps.ToString(CultureInfo.InvariantCulture)}" +
            ":draw_mouse=1";
        var rotate = s.Rotation switch
        {
            90 => "transpose=clock",
            180 => "hflip,vflip",
            270 => "transpose=cclock",
            _ => null,
        };
        if (rotate is not null)
        {
            return $"{capture},hwdownload,format=bgra,{rotate}";
        }

        return s.Encoder switch
        {
            VideoEncoder.Amf => $"{capture},vpp_amf=format=nv12",
            VideoEncoder.Nvenc => capture,
            _ => $"{capture},hwdownload,format=bgra",
        };
    }

    /// <summary>Comando corto que comprueba si un codificador funciona en esta PC.</summary>
    public static IReadOnlyList<string> Probe(VideoEncoder encoder) =>
    [
        .. Build(new CaptureSettings(0, 30, 2_000, encoder)).TakeWhile(a => a != "-f" ).Where(a => a != "-an"),
        "-frames:v", "5",
        "-f", "null",
        "-",
    ];

    /// <summary>Une los argumentos en una línea de comandos de Windows, con comillas donde haga falta.</summary>
    public static string ToCommandLine(string executable, IEnumerable<string> arguments) =>
        string.Join(' ', new[] { executable }.Concat(arguments).Select(Quote));

    private static string Quote(string argument)
    {
        if (argument.Length > 0 && !argument.Any(c => char.IsWhiteSpace(c) || c == '"'))
        {
            return argument;
        }

        return "\"" + argument.Replace("\"", "\\\"") + "\"";
    }
}
