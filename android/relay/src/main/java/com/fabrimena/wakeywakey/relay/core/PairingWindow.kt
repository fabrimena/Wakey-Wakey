package com.fabrimena.wakeywakey.relay.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

data class PairingStatus(
    val open: Boolean,
    val pin: String?,
    val expiresAt: Long?,
    val attemptsLeft: Int,
    val lastEvent: String?,
)

enum class AttemptResult { ALLOWED, EXPIRED, CLOSED, LOCKED, BUSY }

/**
 * Ventana de vinculación: un PIN de 6 dígitos válido por 2 minutos y 5 intentos, con un solo intento a
 * la vez. Es la misma lógica que la PC (PairingWindow.cs).
 */
class PairingWindow(private val now: () -> Long = System::currentTimeMillis) {

    private val lock = Any()
    private val random = SecureRandom()
    private var pin: String? = null
    private var expiresAt = 0L
    private var attemptsLeft = 0
    private var attemptInProgress = false
    private var lastEvent: String? = null

    private val _status = MutableStateFlow(snapshot())
    val status: StateFlow<PairingStatus> = _status.asStateFlow()

    /** Abre la ventana con un PIN nuevo. Si ya estaba abierta, el PIN anterior deja de valer. */
    fun open(durationMs: Long = DEFAULT_DURATION_MS, maxAttempts: Int = DEFAULT_MAX_ATTEMPTS) = update {
        pin = "%06d".format(random.nextInt(1_000_000))
        expiresAt = now() + durationMs
        attemptsLeft = maxAttempts
        lastEvent = null
    }

    fun close(reason: String? = null) = update {
        pin = null
        lastEvent = reason ?: lastEvent
    }

    /** Revisa si expiró (la pantalla lo llama cada segundo). */
    fun refresh() = update { expireIfNeeded() }

    /** Reserva el único intento simultáneo. Si se permite, devuelve también el PIN vigente. */
    fun tryBeginAttempt(): Pair<AttemptResult, String?> {
        var result: Pair<AttemptResult, String?> = AttemptResult.CLOSED to null
        update {
            val current = pin
            result = when {
                expireIfNeeded() -> AttemptResult.EXPIRED to null
                current == null -> AttemptResult.CLOSED to null
                attemptsLeft <= 0 -> AttemptResult.LOCKED to null
                attemptInProgress -> AttemptResult.BUSY to null
                else -> {
                    attemptInProgress = true
                    AttemptResult.ALLOWED to current
                }
            }
        }
        return result
    }

    /** El PIN no coincidió. Al agotar los intentos la ventana se cierra. Devuelve los intentos que quedan. */
    fun recordFailure(): Int {
        var left = 0
        update {
            attemptInProgress = false
            attemptsLeft = maxOf(0, attemptsLeft - 1)
            left = attemptsLeft
            if (left == 0) {
                pin = null
                lastEvent = "Demasiados intentos fallidos. Genera un PIN nuevo."
            } else {
                lastEvent = "PIN incorrecto. Quedan $left intentos."
            }
        }
        return left
    }

    /** El intento terminó sin probar un PIN (la conexión se cortó antes). */
    fun abandonAttempt() = update { attemptInProgress = false }

    /** Vinculación completa: la ventana se cierra y el PIN deja de valer. */
    fun complete(phoneName: String) = update {
        attemptInProgress = false
        pin = null
        lastEvent = "$phoneName quedó vinculado."
    }

    private fun expireIfNeeded(): Boolean {
        if (pin != null && now() >= expiresAt) {
            pin = null
            lastEvent = "El PIN expiró."
            return true
        }
        return false
    }

    private inline fun update(block: () -> Unit) {
        synchronized(lock) {
            block()
            _status.value = snapshot()
        }
    }

    private fun snapshot(): PairingStatus {
        val current = pin
        return if (current == null) {
            PairingStatus(false, null, null, 0, lastEvent)
        } else {
            PairingStatus(true, current, expiresAt, attemptsLeft, lastEvent)
        }
    }

    companion object {
        const val DEFAULT_DURATION_MS = 120_000L
        const val DEFAULT_MAX_ATTEMPTS = 5
    }
}
