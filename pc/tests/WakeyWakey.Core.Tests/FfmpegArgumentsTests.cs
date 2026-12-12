using WakeyWakey.Core.Video;

namespace WakeyWakey.Core.Tests;

public class FfmpegArgumentsTests
{
    [Theory]
    [InlineData(VideoEncoder.Amf, 0, "ddagrab=output_idx=1:framerate=60:draw_mouse=1,vpp_amf=format=nv12")]
    [InlineData(VideoEncoder.Nvenc, 0, "ddagrab=output_idx=1:framerate=60:draw_mouse=1")]
    [InlineData(VideoEncoder.Software, 0, "ddagrab=output_idx=1:framerate=60:draw_mouse=1,hwdownload,format=bgra")]
    [InlineData(VideoEncoder.Amf, 90, "ddagrab=output_idx=1:framerate=60:draw_mouse=1,hwdownload,format=bgra,transpose=clock")]
    [InlineData(VideoEncoder.Amf, 270, "ddagrab=output_idx=1:framerate=60:draw_mouse=1,hwdownload,format=bgra,transpose=cclock")]
    [InlineData(VideoEncoder.Nvenc, 180, "ddagrab=output_idx=1:framerate=60:draw_mouse=1,hwdownload,format=bgra,hflip,vflip")]
    public void Filter_KeepsFramesOnGpuUnlessRotated(VideoEncoder encoder, int rotation, string expected) =>
        Assert.Equal(expected, FfmpegArguments.Filter(new CaptureSettings(1, 60, 20_000, encoder, rotation).Normalized()));

    [Fact]
    public void Build_LowLatencyOutput()
    {
        var args = FfmpegArguments.Build(new CaptureSettings(0, 60, 20_000, VideoEncoder.Amf));

        Assert.Equal("0", args[args.ToList().IndexOf("-bf") + 1]);
        Assert.Equal("180", args[args.ToList().IndexOf("-g") + 1]);
        Assert.Equal("666k", args[args.ToList().IndexOf("-bufsize") + 1]);
        Assert.Equal("pipe:1", args[^1]);
    }

    [Fact]
    public void Normalized_ClampsValues()
    {
        var s = new CaptureSettings(-1, 500, 1, VideoEncoder.Software, 45).Normalized();

        Assert.Equal((0, 120, CaptureSettings.MinBitrateKbps, 0), (s.OutputIndex, s.Fps, s.BitrateKbps, s.Rotation));
    }

    [Fact]
    public void Probe_WritesToNull()
    {
        var args = FfmpegArguments.Probe(VideoEncoder.Amf);

        Assert.Contains("-frames:v", args);
        Assert.Equal(["-f", "null", "-"], args.TakeLast(3));
    }
}
