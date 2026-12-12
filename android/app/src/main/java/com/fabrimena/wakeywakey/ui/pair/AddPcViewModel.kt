package com.fabrimena.wakeywakey.ui.pair

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fabrimena.wakeywakey.AppContainer
import com.fabrimena.wakeywakey.net.DiscoveredPc
import com.fabrimena.wakeywakey.net.PairingClient
import com.fabrimena.wakeywakey.net.PairingRejectedException
import com.fabrimena.wakeywakey.net.PeerKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

data class AddPcState(
    val onLocalNetwork: Boolean = true,
    val searching: Boolean = false,
    val found: List<DiscoveredPc> = emptyList(),
    val selected: DiscoveredPc? = null,
    val pairing: Boolean = false,
    val error: String? = null,
    val pairedName: String? = null,
    val pairedRelay: Boolean = false,
)

/**
 * Vincular una PC o un relay nuevo. Solo funciona en la misma red: el equipo se descubre por difusión
 * y solo acepta la vinculación desde su subred local, mientras muestra el PIN.
 */
class AddPcViewModel(private val container: AppContainer) : ViewModel() {

    private val _state = MutableStateFlow(AddPcState())
    val state: StateFlow<AddPcState> = _state.asStateFlow()

    init {
        search()
    }

    fun search() {
        if (_state.value.searching) return
        _state.update { it.copy(searching = true, error = null) }
        viewModelScope.launch {
            val onLan = container.localNetwork.currentLink() != null
            val found = if (onLan) {
                withContext(Dispatchers.IO) { runCatching { container.localNetwork.discover() }.getOrDefault(emptyList()) }
            } else {
                emptyList()
            }
            _state.update { state ->
                state.copy(
                    onLocalNetwork = onLan,
                    searching = false,
                    found = found,
                    selected = state.selected?.let { sel -> found.firstOrNull { it.id == sel.id } } ?: state.selected,
                )
            }
        }
    }

    fun select(pc: DiscoveredPc?) = _state.update { it.copy(selected = pc, error = null) }

    fun pair(pin: String) {
        val pc = _state.value.selected ?: return
        if (_state.value.pairing) return
        if (pin.length != 6 || !pin.all(Char::isDigit)) {
            _state.update { it.copy(error = "El PIN tiene 6 dígitos.") }
            return
        }
        _state.update { it.copy(pairing = true, error = null) }
        viewModelScope.launch {
            val keys = container.keys
            val alias = keys.newAlias()
            try {
                val identity = withContext(Dispatchers.IO) {
                    val certificate = keys.createPairingKey(alias)
                    PairingClient.pair(
                        address = pc.address,
                        port = pc.pairingPort,
                        pin = pin,
                        phoneId = container.phoneId,
                        phoneName = container.phoneName,
                        certificateDer = certificate.encoded,
                    )
                }
                container.pcRepository.savePaired(identity, alias)
                _state.update {
                    it.copy(pairing = false, pairedName = identity.pcName, pairedRelay = identity.kind == PeerKind.RELAY)
                }
            } catch (e: Exception) {
                keys.delete(alias)
                _state.update { it.copy(pairing = false, error = describe(e, relay = pc.kind == PeerKind.RELAY)) }
            }
        }
    }

    private fun describe(error: Exception, relay: Boolean): String {
        val device = if (relay) "el relay" else "la PC"
        return when (error) {
            is PairingRejectedException -> when (error.reason) {
                "pin" -> "PIN incorrecto. Te quedan ${error.attemptsLeft} intentos."
                "locked" -> "Demasiados intentos. Genera un PIN nuevo en $device."
                "expired" -> "El PIN expiró. Genera uno nuevo en $device."
                "closed" -> if (relay) {
                    "El relay no está mostrando un PIN. Toca Vincular un celular en el relay."
                } else {
                    "La PC no está mostrando un PIN. Elige Vincular un celular en el ícono de la bandeja."
                }
                "busy" -> "Otro celular está intentando vincularse. Espera un momento."
                "not-lan" -> "${device.replaceFirstChar(Char::uppercase)} solo acepta vincular desde su misma red Wi-Fi."
                else -> "${device.replaceFirstChar(Char::uppercase)} rechazó la vinculación."
            }
            is IOException -> "No se pudo conectar con $device. Revisa que sigan en la misma red."
            else -> error.message ?: "No se pudo vincular."
        }
    }
}
