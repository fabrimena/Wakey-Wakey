package com.fabrimena.wakeywakey.relay.server

import com.fabrimena.wakeywakey.net.PcIdentity
import com.fabrimena.wakeywakey.net.PeerKind
import com.fabrimena.wakeywakey.net.Protocol
import com.fabrimena.wakeywakey.net.PairingCrypto
import com.fabrimena.wakeywakey.net.Welcome
import com.fabrimena.wakeywakey.relay.core.PairedPhone
import com.fabrimena.wakeywakey.relay.core.PairedPhones
import com.fabrimena.wakeywakey.relay.core.PairingWindow
import com.fabrimena.wakeywakey.relay.core.RelayIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException
import java.security.Provider

/**
 * Los tres servicios de red del relay: descubrimiento (UDP 47800), vinculación (TCP 47801, solo mientras
 * hay un PIN) y control (TCP 47802 con TLS). El nodo de Tailscale reenvía a este último.
 */
class RelayServer(
    private val identity: RelayIdentity,
    private val phones: PairedPhones,
    private val window: PairingWindow,
    private val name: () -> String,
    private val tailscaleAddress: () -> String?,
    private val lan: LanProvider = SystemLan,
    private val tlsProvider: Provider? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val wake = WakeSender(lan, now)

    private val discovery = DiscoveryResponder(
        response = {
            DiscoveryResponder.responseJson(identity.id, name(), window.status.value.open, PeerKind.RELAY)
        },
        isAllowed = { AddressPolicy.isLan(it, lan.current()) },
    )

    private val pairing = PairingServer(
        window = window,
        identity = ::pairingIdentity,
        onPaired = { phone, fingerprint ->
            phones.add(PairedPhone(phone.phoneId, phone.phoneName, fingerprint, now()))
        },
        isAllowed = { AddressPolicy.isLan(it, lan.current()) },
    )

    private val control = ControlServer(
        sslContext = RelayTls.serverContext(identity, phones, tlsProvider),
        phones = phones,
        welcome = { Welcome(name(), emptyList(), 0, lanEndpoints(), tailscaleAddress()) },
        wake = wake,
        isAllowed = { AddressPolicy.isControlAllowed(it, lan.current()) },
    )

    private var windowWatcher: Job? = null

    /** Errores al abrir los puertos (por ejemplo, si otra app los ocupa). */
    var lastError: String? = null
        private set

    fun start(scope: CoroutineScope) {
        lastError = null
        tryStart("descubrimiento (${Protocol.DISCOVERY_PORT})") { discovery.start() }
        tryStart("control (${Protocol.CONTROL_PORT})") { control.start() }
        // El puerto de vinculación se abre solo mientras hay un PIN vigente.
        windowWatcher = scope.launch {
            window.status.collect { status ->
                if (status.open) {
                    tryStart("vinculación (${Protocol.PAIRING_PORT})") { pairing.start() }
                } else {
                    pairing.stop()
                }
            }
        }
    }

    fun stop() {
        windowWatcher?.cancel()
        windowWatcher = null
        pairing.stop()
        control.stop()
        discovery.stop()
        window.close()
    }

    private fun pairingIdentity() = PcIdentity(
        pcId = identity.id,
        pcName = name(),
        certificate = PairingCrypto.encodeBase64(identity.certificateDer),
        lan = lanEndpoints(),
        tailscaleAddress = tailscaleAddress(),
        controlPort = Protocol.CONTROL_PORT,
        kind = PeerKind.RELAY,
    )

    private fun lanEndpoints() = lan.current().map { it.toEndpoint() }

    private fun tryStart(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            lastError = "No se pudo abrir el puerto de $what: ${e.message}"
        }
    }
}
