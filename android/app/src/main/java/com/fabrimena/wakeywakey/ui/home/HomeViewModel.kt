package com.fabrimena.wakeywakey.ui.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fabrimena.wakeywakey.AppContainer
import com.fabrimena.wakeywakey.data.PcRepository
import com.fabrimena.wakeywakey.data.local.PcEntity
import com.fabrimena.wakeywakey.data.local.isRelay
import com.fabrimena.wakeywakey.domain.MagicPacket
import com.fabrimena.wakeywakey.domain.WakePlan
import com.fabrimena.wakeywakey.domain.WakePlanner
import com.fabrimena.wakeywakey.net.ConnectError
import com.fabrimena.wakeywakey.net.Reachability
import com.fabrimena.wakeywakey.net.RelayWaker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class PcCard(
    val id: String,
    val name: String,
    val isRelay: Boolean,
    val reachability: Reachability?,
    val canWake: Boolean,
    val waking: Boolean,
    val lastConnectedAt: Long?,
)

class HomeViewModel(private val container: AppContainer) : ViewModel() {

    private val repository = container.pcRepository
    private val statuses = MutableStateFlow<Map<String, Reachability>>(emptyMap())
    private val waking = MutableStateFlow<Set<String>>(emptySet())
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** `null` mientras se lee la base de datos, para no mostrar el estado vacío por un instante. */
    val pcs: StateFlow<List<PcCard>?> = combine(repository.observePcs(), statuses, waking) { pcs, status, busy ->
        pcs.map { pc ->
            PcCard(
                id = pc.id,
                name = pc.name,
                isRelay = pc.isRelay,
                reachability = status[pc.id],
                canWake = !pc.isRelay && macs(pc).isNotEmpty(),
                waking = pc.id in busy,
                lastConnectedAt = pc.lastConnectedAt,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var probing: Job? = null

    /** Revisa cada pocos segundos qué equipos responden, mientras la pantalla está visible. */
    fun startProbing() {
        if (probing?.isActive == true) return
        probing = viewModelScope.launch {
            while (isActive) {
                val all = repository.getAll()
                val result = all.associate { it.id to container.connector.probe(it) }
                statuses.value = result
                delay(PROBE_INTERVAL_MS)
            }
        }
    }

    fun stopProbing() {
        probing?.cancel()
        probing = null
    }

    /**
     * Envía la señal de encendido. En la red de la PC va directo; desde fuera se le pide a un relay
     * vinculado, para lo que hace falta la llave del celular ([authorize] pide la huella si venció).
     */
    fun wake(id: String, authorize: suspend () -> Boolean) {
        if (id in waking.value) return
        waking.update { it + id }
        viewModelScope.launch {
            try {
                val pc = repository.get(id) ?: return@launch
                _message.value = wakeAndDescribe(pc, authorize)
            } finally {
                waking.update { it - id }
            }
        }
    }

    private suspend fun wakeAndDescribe(pc: PcEntity, authorize: suspend () -> Boolean): String? {
        val lan = PcRepository.lan(pc)
        val macs = macs(pc)
        if (macs.isEmpty()) return null
        val relays = repository.getAll().filter { it.isRelay }
        val link = container.localNetwork.currentLink()
        val plan = WakePlanner.plan(lan, link?.subnets.orEmpty(), relays.map { WakePlanner.Relay(it.id, PcRepository.lan(it)) })

        return when (plan) {
            WakePlan.Direct -> {
                sendDirect(macs, lan.map { it.broadcast })
                "Señal de encendido enviada a ${pc.name}. Suele tardar entre 10 y 30 segundos en responder."
            }
            WakePlan.DirectUnlikely -> {
                sendDirect(macs, lan.map { it.broadcast })
                "El celular está en otra red, así que la señal probablemente no llegue a ${pc.name}. " +
                    "Conéctate al Wi-Fi de la PC, o vincula un relay para encenderla desde fuera de casa."
            }
            WakePlan.Unavailable ->
                "Para encender ${pc.name} conecta el celular al mismo Wi-Fi que ella. Para encenderla " +
                    "desde fuera de casa, vincula un relay (un celular que se queda en la casa)."
            is WakePlan.ViaRelays -> {
                if (!authorize()) return "Confirma tu huella para usar el relay."
                wakeViaRelays(pc, macs, plan.relayIds.mapNotNull { relayId -> relays.firstOrNull { it.id == relayId } })
            }
        }
    }

    private suspend fun sendDirect(macs: List<String>, broadcasts: List<String>) = withContext(Dispatchers.IO) {
        macs.forEach { container.localNetwork.wake(it, broadcasts) }
    }

    /** Prueba los relays en orden hasta que uno confirme el envío. */
    private suspend fun wakeViaRelays(pc: PcEntity, macs: List<String>, relays: List<PcEntity>): String {
        var lastFailure: RelayWaker.Result? = null
        for (relay in relays) {
            when (val result = container.relayWaker.wake(relay, macs)) {
                RelayWaker.Result.Sent ->
                    return "${relay.name} envió la señal de encendido a ${pc.name}. Suele tardar entre 10 y 30 " +
                        "segundos en responder."
                RelayWaker.Result.Throttled ->
                    return "${relay.name} ya envió la señal hace un momento. Espera unos segundos a que ${pc.name} encienda."
                else -> lastFailure = result
            }
        }
        val names = relays.joinToString(", ") { it.name }
        return when (val failure = lastFailure) {
            is RelayWaker.Result.Failed -> when (failure.error) {
                is ConnectError.AuthRequired -> "Confirma tu huella para usar el relay."
                is ConnectError.KeyInvalidated ->
                    "La llave de $names ya no es válida (se quitó el bloqueo de pantalla del celular). Vincúlalo de nuevo."
                is ConnectError.Rejected ->
                    "$names no reconoce este celular. Probablemente lo desvincularon desde el relay: vincúlalo de nuevo."
                is ConnectError.WrongPc -> "El equipo que respondió no es el relay que se vinculó."
                is ConnectError.Unreachable ->
                    "No se pudo llegar a $names. Revisa que esté encendido, conectado al Wi-Fi y con Tailscale " +
                        "activo, y que este celular también tenga Tailscale encendido."
            }
            else -> "$names respondió pero no confirmó el envío. Inténtalo de nuevo."
        }
    }

    /** Desvincula: avisa al otro equipo si responde y siempre lo borra del celular junto con su llave. */
    fun unpair(id: String) {
        container.applicationScope.launch {
            val pc = repository.get(id) ?: return@launch
            val confirmed = runCatching { container.connector.unpairRemote(pc) }.getOrDefault(false)
            repository.remove(id)
            _message.value = when {
                confirmed && pc.isRelay -> "${pc.name} quedó desvinculado en ambos equipos."
                confirmed -> "${pc.name} quedó desvinculada en ambos equipos."
                pc.isRelay ->
                    "${pc.name} se quitó del celular y su llave se destruyó. El relay no respondió: seguirá " +
                        "mostrando este celular hasta que lo quites desde él, pero ya no puede usarse."
                else ->
                    "${pc.name} se quitó del celular y su llave se destruyó. La PC no respondió: " +
                        "seguirá mostrando este celular hasta que lo quites desde ella, pero ya no puede conectarse."
            }
        }
    }

    fun dismissMessage() {
        _message.value = null
    }

    private companion object {
        const val PROBE_INTERVAL_MS = 4_000L

        /** MACs válidas de la PC (sin repetir). Los relays no tienen. */
        fun macs(pc: PcEntity): List<String> =
            PcRepository.lan(pc).map { it.mac }.filter { MagicPacket.parseMac(it) != null }.distinct()
    }
}
