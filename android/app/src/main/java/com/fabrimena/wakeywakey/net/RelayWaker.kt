package com.fabrimena.wakeywakey.net

import com.fabrimena.wakeywakey.data.local.PcEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Le pide a un relay vinculado que envíe el paquete mágico a una PC. El relay está en la casa, así que
 * la señal sale desde la red de la PC aunque el celular esté lejos (la conexión llega por Tailscale).
 */
class RelayWaker(private val connector: PcConnector) {

    sealed interface Result {
        /** El relay envió el paquete mágico. */
        data object Sent : Result

        /** El relay ya lo había enviado hace un momento y no lo repitió. */
        data object Throttled : Result

        /** El relay respondió pero no confirmó el envío. */
        data object NoConfirmation : Result

        /** No se pudo conectar con el relay. */
        data class Failed(val error: ConnectError) : Result
    }

    suspend fun wake(relay: PcEntity, macs: List<String>): Result = withContext(Dispatchers.IO) {
        val notices = Channel<String>(Channel.UNLIMITED)
        val listener = object : ControlConnection.Listener {
            override fun onNotice(code: String, message: String) {
                notices.trySend(code)
            }

            override fun onClosed(reason: String?, error: Throwable?) {
                notices.close()
            }
        }
        val connection = try {
            connector.connect(relay, Protocol.MODE_COMMAND, listener)
        } catch (e: ConnectError) {
            return@withContext Result.Failed(e)
        }
        try {
            macs.forEach { connection.sendJson(MessageType.WAKE, ProtocolJson.wake(it)) }
            var sent = 0
            var throttled = 0
            withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
                while (sent + throttled < macs.size) {
                    when (notices.receiveCatching().getOrNull() ?: break) {
                        NoticeCodes.WAKE_SENT -> sent++
                        NoticeCodes.WAKE_THROTTLED -> throttled++
                    }
                }
            }
            when {
                sent > 0 -> Result.Sent
                throttled > 0 -> Result.Throttled
                else -> Result.NoConfirmation
            }
        } finally {
            connection.close()
        }
    }

    private companion object {
        const val CONFIRM_TIMEOUT_MS = 5_000L
    }
}
