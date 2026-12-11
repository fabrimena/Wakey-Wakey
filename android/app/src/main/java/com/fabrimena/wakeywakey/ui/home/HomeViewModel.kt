package com.fabrimena.wakeywakey.ui.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fabrimena.wakeywakey.AppContainer
import com.fabrimena.wakeywakey.data.PcRepository
import com.fabrimena.wakeywakey.net.Reachability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class PcCard(
    val id: String,
    val name: String,
    val reachability: Reachability?,
    val canWake: Boolean,
    val lastConnectedAt: Long?,
)

class HomeViewModel(private val container: AppContainer) : ViewModel() {

    private val repository = container.pcRepository
    private val statuses = MutableStateFlow<Map<String, Reachability>>(emptyMap())
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** `null` mientras se lee la base de datos, para no mostrar el estado vacío por un instante. */
    val pcs: StateFlow<List<PcCard>?> = combine(repository.observePcs(), statuses) { pcs, status ->
        pcs.map { pc ->
            PcCard(
                id = pc.id,
                name = pc.name,
                reachability = status[pc.id],
                canWake = PcRepository.lan(pc).isNotEmpty(),
                lastConnectedAt = pc.lastConnectedAt,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var probing: Job? = null

    /** Revisa cada pocos segundos qué PCs responden, mientras la pantalla está visible. */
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

    fun wake(id: String) {
        viewModelScope.launch {
            val pc = repository.get(id) ?: return@launch
            val lan = PcRepository.lan(pc)
            val macs = lan.map { it.mac }.distinct()
            val onLocalNetwork = withContext(Dispatchers.IO) {
                macs.map { container.localNetwork.wake(it, lan.map { e -> e.broadcast }) }.any { it }
            }
            _message.value = if (onLocalNetwork) {
                "Señal de encendido enviada a ${pc.name}. Suele tardar entre 10 y 30 segundos en responder."
            } else {
                "Para encender la PC, conecta el celular al mismo Wi-Fi que ella."
            }
        }
    }

    /** Desvincula: avisa a la PC si responde y siempre borra la PC y su llave en el celular. */
    fun unpair(id: String) {
        container.applicationScope.launch {
            val pc = repository.get(id) ?: return@launch
            val confirmed = runCatching { container.connector.unpairRemote(pc) }.getOrDefault(false)
            repository.remove(id)
            _message.value = if (confirmed) {
                "${pc.name} quedó desvinculada en ambos equipos."
            } else {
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
    }
}
