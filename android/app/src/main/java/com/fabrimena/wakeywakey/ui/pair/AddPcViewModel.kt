package com.fabrimena.wakeywakey.ui.pair

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fabrimena.wakeywakey.AppContainer
import com.fabrimena.wakeywakey.net.DiscoveredPc
import com.fabrimena.wakeywakey.net.PairingClient
import com.fabrimena.wakeywakey.net.PairingRejectedException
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
)

/**
 * Vincular una PC nueva. Solo funciona en la misma red: la PC se descubre por difusión y solo acepta
 * la vinculación desde su subred local, mientras muestra el PIN.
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
                _state.update { it.copy(pairing = false, pairedName = identity.pcName) }
            } catch (e: Exception) {
                keys.delete(alias)
                _state.update { it.copy(pairing = false, error = describe(e)) }
            }
        }
    }

    private fun describe(error: Exception): String = when (error) {
        is PairingRejectedException -> when (error.reason) {
            "pin" -> "PIN incorrecto. Te quedan ${error.attemptsLeft} intentos."
            "locked" -> "Demasiados intentos. Genera un PIN nuevo en la PC."
            "expired" -> "El PIN expiró. Genera uno nuevo en la PC."
            "closed" -> "La PC no está mostrando un PIN. Elige Agregar celular en la PC."
            "busy" -> "Otro celular está intentando vincularse. Espera un momento."
            "not-lan" -> "La PC solo acepta vincular desde su misma red Wi-Fi."
            else -> "La PC rechazó la vinculación."
        }
        is IOException -> "No se pudo conectar con la PC. Revisa que sigan en la misma red."
        else -> error.message ?: "No se pudo vincular."
    }
}
