using System.Security.Cryptography;

namespace WakeyWakey.Core.Pairing;

public enum PairingAttemptResult
{
    Allowed,
    Closed,
    Expired,
    Locked,
    Busy,
}

/// <summary>Estado visible de la ventana de vinculación (lo que muestra la bandeja).</summary>
public sealed record PairingStatus(bool Open, string? Pin, DateTimeOffset? ExpiresAt, int AttemptsLeft, string? LastEvent);

/// <summary>
/// La ventana en la que la PC acepta vincular un celular. Solo se abre a pedido del usuario desde la
/// bandeja, dura poco, permite pocos intentos y atiende un intento a la vez.
/// </summary>
public sealed class PairingWindow(TimeProvider clock)
{
    public static readonly TimeSpan DefaultDuration = TimeSpan.FromMinutes(2);
    public const int DefaultMaxAttempts = 5;
    public const int PinLength = 6;

    private readonly Lock _lock = new();
    private string? _pin;
    private DateTimeOffset _expiresAt;
    private int _attemptsLeft;
    private bool _attemptInProgress;
    private string? _lastEvent;

    public PairingWindow() : this(TimeProvider.System)
    {
    }

    public event Action<PairingStatus>? Changed;

    public static string NewPin() => RandomNumberGenerator.GetInt32(0, 1_000_000).ToString("D6");

    public PairingStatus Status
    {
        get
        {
            lock (_lock)
            {
                ExpireIfNeeded();
                return Snapshot();
            }
        }
    }

    /// <summary>Abre la ventana con un PIN nuevo. Si ya estaba abierta, el PIN anterior deja de valer.</summary>
    public PairingStatus Open(TimeSpan? duration = null, int maxAttempts = DefaultMaxAttempts)
    {
        PairingStatus status;
        lock (_lock)
        {
            _pin = NewPin();
            _expiresAt = clock.GetUtcNow() + (duration ?? DefaultDuration);
            _attemptsLeft = maxAttempts;
            _lastEvent = null;
            status = Snapshot();
        }

        Changed?.Invoke(status);
        return status;
    }

    public void Close(string? reason = null)
    {
        PairingStatus status;
        lock (_lock)
        {
            _pin = null;
            _lastEvent = reason ?? _lastEvent;
            status = Snapshot();
        }

        Changed?.Invoke(status);
    }

    /// <summary>Reserva el único intento simultáneo. Si se permite, devuelve el PIN vigente.</summary>
    public PairingAttemptResult TryBeginAttempt(out string pin)
    {
        lock (_lock)
        {
            pin = string.Empty;
            if (ExpireIfNeeded())
            {
                return PairingAttemptResult.Expired;
            }

            if (_pin is null)
            {
                return PairingAttemptResult.Closed;
            }

            if (_attemptsLeft <= 0)
            {
                return PairingAttemptResult.Locked;
            }

            if (_attemptInProgress)
            {
                return PairingAttemptResult.Busy;
            }

            _attemptInProgress = true;
            pin = _pin;
            return PairingAttemptResult.Allowed;
        }
    }

    /// <summary>El PIN no coincidió. Al agotar los intentos la ventana se cierra.</summary>
    /// <returns>Intentos que quedan.</returns>
    public int RecordFailure()
    {
        PairingStatus status;
        int left;
        lock (_lock)
        {
            _attemptInProgress = false;
            _attemptsLeft = Math.Max(0, _attemptsLeft - 1);
            left = _attemptsLeft;
            if (left == 0)
            {
                _pin = null;
                _lastEvent = "Demasiados intentos fallidos. Genera un PIN nuevo.";
            }
            else
            {
                _lastEvent = $"PIN incorrecto. Quedan {left} intentos.";
            }

            status = Snapshot();
        }

        Changed?.Invoke(status);
        return left;
    }

    /// <summary>El intento terminó sin probar un PIN (conexión cortada antes de tiempo).</summary>
    public void AbandonAttempt()
    {
        lock (_lock)
        {
            _attemptInProgress = false;
        }
    }

    /// <summary>Vinculación completa: la ventana se cierra y el PIN deja de valer.</summary>
    public void Complete(string phoneName)
    {
        PairingStatus status;
        lock (_lock)
        {
            _attemptInProgress = false;
            _pin = null;
            _lastEvent = $"{phoneName} quedó vinculado.";
            status = Snapshot();
        }

        Changed?.Invoke(status);
    }

    private bool ExpireIfNeeded()
    {
        if (_pin is not null && clock.GetUtcNow() >= _expiresAt)
        {
            _pin = null;
            _lastEvent = "El PIN expiró.";
            return true;
        }

        return false;
    }

    private PairingStatus Snapshot() =>
        _pin is null
            ? new PairingStatus(false, null, null, 0, _lastEvent)
            : new PairingStatus(true, _pin, _expiresAt, _attemptsLeft, _lastEvent);
}
