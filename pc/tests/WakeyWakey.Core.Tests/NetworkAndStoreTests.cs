using System.Net;
using WakeyWakey.Core.Devices;
using WakeyWakey.Core.Network;

namespace WakeyWakey.Core.Tests;

public class WakeOnLanTests
{
    [Fact]
    public void Packet_IsSixFfThenMacSixteenTimes()
    {
        byte[] mac = [0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF];
        var packet = WakeOnLan.BuildPacket(mac);

        Assert.Equal(102, packet.Length);
        Assert.All(packet[..6], b => Assert.Equal(0xFF, b));
        for (var i = 0; i < 16; i++)
        {
            Assert.Equal(mac, packet.AsSpan(6 + (i * 6), 6).ToArray());
        }
    }

    [Theory]
    [InlineData("AA:BB:CC:DD:EE:FF")]
    [InlineData("aa-bb-cc-dd-ee-ff")]
    [InlineData("AABBCCDDEEFF")]
    public void ParseMac_AcceptsCommonFormats(string text)
    {
        Assert.True(WakeOnLan.TryParseMac(text, out var mac));
        Assert.Equal("AA:BB:CC:DD:EE:FF", WakeOnLan.FormatMac(mac));
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("AA:BB:CC:DD:EE")]
    [InlineData("GG:BB:CC:DD:EE:FF")]
    public void ParseMac_RejectsInvalid(string? text) => Assert.False(WakeOnLan.TryParseMac(text, out _));
}

public class AddressPolicyTests
{
    private static readonly LocalSubnet[] Lan = [new(IPAddress.Parse("192.168.1.6"), 24)];

    [Theory]
    [InlineData("100.64.0.1", true)]
    [InlineData("100.127.255.254", true)]
    [InlineData("100.128.0.1", false)]
    [InlineData("192.168.1.20", false)]
    [InlineData("fd7a:115c:a1e0::1", true)]
    public void IsTailscale(string address, bool expected) =>
        Assert.Equal(expected, AddressPolicy.IsTailscale(IPAddress.Parse(address)));

    [Theory]
    [InlineData("192.168.1.20", true)]
    [InlineData("::ffff:192.168.1.20", true)]
    [InlineData("192.168.2.20", false)]
    [InlineData("100.100.1.1", false)]
    [InlineData("127.0.0.1", false)]
    [InlineData("8.8.8.8", false)]
    public void IsSameLan_OnlyLocalSubnet(string address, bool expected) =>
        Assert.Equal(expected, AddressPolicy.IsSameLan(IPAddress.Parse(address), Lan));

    [Theory]
    [InlineData("192.168.1.20", false, true)]
    [InlineData("100.100.1.1", false, true)]
    [InlineData("8.8.8.8", false, false)]
    [InlineData("127.0.0.1", false, false)]
    [InlineData("127.0.0.1", true, true)]
    public void IsAllowedControlPeer(string address, bool allowLoopback, bool expected) =>
        Assert.Equal(expected, AddressPolicy.IsAllowedControlPeer(IPAddress.Parse(address), Lan, allowLoopback));

    [Theory]
    [InlineData("192.168.1.6", 24, "192.168.1.255")]
    [InlineData("10.0.5.9", 16, "10.0.255.255")]
    [InlineData("172.16.3.4", 20, "172.16.15.255")]
    public void BroadcastOf(string address, int prefix, string expected) =>
        Assert.Equal(IPAddress.Parse(expected), AddressPolicy.BroadcastOf(IPAddress.Parse(address), prefix));
}

public sealed class DeviceStoreTests : IDisposable
{
    private readonly string _dir = Path.Combine(Path.GetTempPath(), "wakey-tests-" + Guid.NewGuid().ToString("N"));

    private string FilePath => Path.Combine(_dir, "devices.json");

    [Fact]
    public void Add_PersistsAndReloads()
    {
        var store = new DeviceStore(FilePath);
        store.Add(Device("a", "ABC"));

        var reloaded = new DeviceStore(FilePath);
        Assert.Single(reloaded.All);
        Assert.NotNull(reloaded.FindByFingerprint("abc"));
    }

    [Fact]
    public void Add_SameCertificate_Replaces()
    {
        var store = new DeviceStore(FilePath);
        store.Add(Device("a", "abc"));
        store.Add(Device("b", "ABC"));

        var only = Assert.Single(store.All);
        Assert.Equal("b", only.Id);
    }

    [Fact]
    public void Remove_RevokesAccess()
    {
        var store = new DeviceStore(FilePath);
        store.Add(Device("a", "abc"));

        Assert.True(store.Remove("a"));
        Assert.Null(store.FindByFingerprint("abc"));
        Assert.Empty(new DeviceStore(FilePath).All);
    }

    [Fact]
    public void CorruptFile_StartsEmpty()
    {
        Directory.CreateDirectory(_dir);
        File.WriteAllText(FilePath, "{ no es json");

        Assert.Empty(new DeviceStore(FilePath).All);
    }

    public void Dispose()
    {
        if (Directory.Exists(_dir))
        {
            Directory.Delete(_dir, recursive: true);
        }
    }

    private static PairedDevice Device(string id, string fingerprint) =>
        new(id, "Honor", fingerprint, DateTimeOffset.UnixEpoch, null);
}
