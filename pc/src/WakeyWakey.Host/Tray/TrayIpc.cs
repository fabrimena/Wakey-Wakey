using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using WakeyWakey.Core.Protocol;

namespace WakeyWakey.Host.Tray;

/// <summary>Pedido del ícono de la bandeja al servicio.</summary>
internal sealed record TrayRequest(string Command, string? DeviceId = null);

internal static class TrayCommands
{
    public const string Status = "status";
    public const string StartPairing = "startPairing";
    public const string CancelPairing = "cancelPairing";
    public const string Unpair = "unpair";
    public const string Kick = "kick";
}

internal sealed record TrayDevice(string Id, string Name, DateTimeOffset PairedAt, DateTimeOffset? LastConnectedAt);

internal sealed record TraySession(string DeviceId, string DeviceName, DateTimeOffset StartedAt, bool Remote);

/// <summary>Estado que muestra la bandeja. El PIN solo viaja mientras la ventana de vinculación está abierta.</summary>
internal sealed record TrayStatus(
    string PcName,
    string Version,
    bool PairingOpen,
    string? Pin,
    DateTimeOffset? PairingExpiresAt,
    int AttemptsLeft,
    string? LastEvent,
    IReadOnlyList<TrayDevice> Devices,
    TraySession? Session,
    string? Problem);

/// <summary>
/// Tubería entre el servicio y el ícono de la bandeja. La pueden abrir SYSTEM, los administradores y
/// los usuarios con sesión interactiva (quien está frente a la PC). Nadie desde la red.
/// </summary>
internal static class TrayIpc
{
    public const string PipeName = "WakeyWakey.Tray";
    private const MessageType RequestType = (MessageType)0x01;
    private const MessageType ResponseType = (MessageType)0x02;
    private const int MaxMessage = 64 * 1024;

    /// <summary>Atiende a la bandeja hasta que se cancele.</summary>
    public static async Task ServeAsync(Func<TrayRequest, TrayStatus> handle, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            NamedPipeServerStream pipe;
            try
            {
                pipe = NamedPipeServerStreamAcl.Create(
                    PipeName, PipeDirection.InOut, 4, PipeTransmissionMode.Byte, PipeOptions.Asynchronous,
                    MaxMessage, MaxMessage, Security());
            }
            catch (IOException e)
            {
                // Ya hay 4 bandejas conectadas, u otro proceso tiene el nombre: se reintenta.
                Log.Warn("No se pudo abrir la tubería de la bandeja.", e);
                await Task.Delay(TimeSpan.FromSeconds(5), ct).ConfigureAwait(false);
                continue;
            }

            try
            {
                await pipe.WaitForConnectionAsync(ct).ConfigureAwait(false);
            }
            catch
            {
                await pipe.DisposeAsync().ConfigureAwait(false);
                throw;
            }

            _ = Task.Run(() => ServeClientAsync(pipe, handle, ct), CancellationToken.None);
        }
    }

    private static async Task ServeClientAsync(NamedPipeServerStream pipe, Func<TrayRequest, TrayStatus> handle,
        CancellationToken ct)
    {
        await using (pipe.ConfigureAwait(false))
        {
            try
            {
                while (!ct.IsCancellationRequested)
                {
                    var frame = await FrameCodec.ReadAsync(pipe, MaxMessage, ct).ConfigureAwait(false);
                    if (frame is not { Type: RequestType } request)
                    {
                        return;
                    }

                    var status = handle(HostJson.Deserialize<TrayRequest>(request.Payload.Span));
                    await FrameCodec.WriteAsync(pipe, ResponseType, HostJson.Serialize(status), ct)
                        .ConfigureAwait(false);
                    await pipe.FlushAsync(ct).ConfigureAwait(false);
                }
            }
            catch (Exception e) when (e is IOException or OperationCanceledException or InvalidDataException
                or ObjectDisposedException)
            {
            }
        }
    }

    private static PipeSecurity Security()
    {
        var security = new PipeSecurity();
        security.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null), PipeAccessRights.FullControl,
            AccessControlType.Allow));
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null), PipeAccessRights.FullControl,
            AccessControlType.Allow));
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.InteractiveSid, null), PipeAccessRights.ReadWrite,
            AccessControlType.Allow));
        // Las conexiones remotas a la tubería (SMB) quedan fuera aunque el usuario sea administrador.
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.NetworkSid, null), PipeAccessRights.FullControl,
            AccessControlType.Deny));
        return security;
    }
}

/// <summary>Cliente de la bandeja: una conexión que se reabre si el servicio se reinicia.</summary>
internal sealed class TrayClient : IDisposable
{
    private readonly SemaphoreSlim _lock = new(1, 1);
    private NamedPipeClientStream? _pipe;

    public async Task<TrayStatus?> SendAsync(TrayRequest request, CancellationToken ct)
    {
        await _lock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            for (var attempt = 0; attempt < 2; attempt++)
            {
                try
                {
                    if (_pipe is not { IsConnected: true })
                    {
                        _pipe?.Dispose();
                        _pipe = new NamedPipeClientStream(".", TrayIpc.PipeName, PipeDirection.InOut,
                            PipeOptions.Asynchronous);
                        await _pipe.ConnectAsync(1000, ct).ConfigureAwait(false);
                    }

                    await FrameCodec.WriteAsync(_pipe, (MessageType)0x01, HostJson.Serialize(request), ct)
                        .ConfigureAwait(false);
                    await _pipe.FlushAsync(ct).ConfigureAwait(false);
                    var frame = await FrameCodec.ReadAsync(_pipe, 64 * 1024, ct).ConfigureAwait(false);
                    if (frame is { } response)
                    {
                        return HostJson.Deserialize<TrayStatus>(response.Payload.Span);
                    }
                }
                catch (Exception e) when (e is IOException or TimeoutException or InvalidDataException
                    or UnauthorizedAccessException)
                {
                }

                _pipe?.Dispose();
                _pipe = null;
            }

            return null;
        }
        finally
        {
            _lock.Release();
        }
    }

    public void Dispose()
    {
        _pipe?.Dispose();
        _lock.Dispose();
    }
}
