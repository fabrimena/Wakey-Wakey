package com.fabrimena.wakeywakey.net

import com.fabrimena.wakeywakey.data.PcRepository
import com.fabrimena.wakeywakey.data.local.PcEntity
import com.fabrimena.wakeywakey.domain.Subnets
import com.fabrimena.wakeywakey.security.DeviceKeys
import com.fabrimena.wakeywakey.security.MissingKeyException
import com.fabrimena.wakeywakey.security.PinnedTls
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket

enum class Reachability { OFFLINE, LAN, TAILSCALE }

/** Calidad del video: la red local aguanta más bitrate que una conexión desde fuera de casa. */
data class StreamQuality(val bitrateKbps: Int, val fps: Int) {
    companion object {
        val LAN = StreamQuality(bitrateKbps = 20_000, fps = 60)
        val REMOTE = StreamQuality(bitrateKbps = 6_000, fps = 60)
        val LOW = StreamQuality(bitrateKbps = 2_500, fps = 30)
    }
}

/** Arma las conexiones con una PC vinculada: direcciones, TLS fijado y saludo. */
class PcConnector(
    private val keys: DeviceKeys,
    private val repository: PcRepository,
    private val localNetwork: LocalNetwork,
    private val phoneName: () -> String,
) {

    /** Direcciones donde puede estar la PC: primero la red local y después Tailscale. */
    fun candidates(pc: PcEntity): List<String> =
        PcRepository.lan(pc).map { it.address } + listOfNotNull(pc.tailscaleAddress)

    suspend fun connect(
        pc: PcEntity,
        mode: String,
        listener: ControlConnection.Listener,
        screenWidth: Int = 0,
        screenHeight: Int = 0,
        quality: StreamQuality = StreamQuality.LAN,
    ): ControlConnection = withContext(Dispatchers.IO) {
        if (keys.certificate(pc.keyAlias) == null) throw ConnectError.KeyInvalidated(MissingKeyException())
        val tls = try {
            PinnedTls.context(keys, pc.keyAlias, pc.certificateSha256)
        } catch (e: Exception) {
            throw ControlConnection.classify(e)
        }
        val hello = ProtocolJson.hello(mode, phoneName(), screenWidth, screenHeight, quality.bitrateKbps, quality.fps)

        val connection = try {
            ControlConnection.connect(candidates(pc), pc.controlPort, tls, hello, listener)
        } catch (e: ConnectError.Unreachable) {
            // Puede que la PC haya cambiado de IP en la red local: se busca por difusión y se reintenta.
            val found = localNetwork.discover(timeoutMs = 1_200).firstOrNull { it.id == pc.id } ?: throw e
            ControlConnection.connect(listOf(found.address), pc.controlPort, tls, hello, listener)
        }
        repository.updateFromWelcome(pc.id, connection.welcome)
        connection
    }

    /** Desvincula también en la PC (si responde). Devuelve true si la PC confirmó. */
    suspend fun unpairRemote(pc: PcEntity): Boolean = withContext(Dispatchers.IO) {
        val closed = CompletableDeferred<Boolean>()
        val listener = object : ControlConnection.Listener {
            override fun onClosed(reason: String?, error: Throwable?) {
                closed.complete(reason == "unpaired")
            }
        }
        val connection = try {
            connect(pc, Protocol.MODE_COMMAND, listener)
        } catch (e: ConnectError) {
            return@withContext false
        }
        connection.send(Frame(MessageType.UNPAIR, ByteArray(0)))
        val confirmed = withTimeoutOrNull(3_000) { closed.await() } ?: false
        connection.close()
        confirmed
    }

    /** Comprueba si la PC responde, sin TLS: solo intenta abrir la conexión TCP. */
    suspend fun probe(pc: PcEntity): Reachability = withContext(Dispatchers.IO) {
        val addresses = candidates(pc)
        if (addresses.isEmpty()) return@withContext Reachability.OFFLINE
        val result = CompletableDeferred<Reachability>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val jobs = addresses.map { address ->
            scope.launch {
                runCatching {
                    Socket().use { it.connect(InetSocketAddress(address, pc.controlPort), PROBE_TIMEOUT_MS) }
                    result.complete(if (Subnets.isTailscale(address)) Reachability.TAILSCALE else Reachability.LAN)
                }
            }
        }
        scope.launch {
            jobs.joinAll()
            result.complete(Reachability.OFFLINE)
        }
        result.await()
    }

    private companion object {
        const val PROBE_TIMEOUT_MS = 900
    }
}
