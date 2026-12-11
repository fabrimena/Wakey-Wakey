package com.fabrimena.wakeywakey.ui.session

import android.view.Surface
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fabrimena.wakeywakey.AppContainer
import com.fabrimena.wakeywakey.domain.KeyMapper
import com.fabrimena.wakeywakey.domain.Modifier
import com.fabrimena.wakeywakey.domain.TrackpadAction
import com.fabrimena.wakeywakey.net.ConnectError
import com.fabrimena.wakeywakey.net.ControlConnection
import com.fabrimena.wakeywakey.net.Frame
import com.fabrimena.wakeywakey.net.InputMessages
import com.fabrimena.wakeywakey.net.MessageType
import com.fabrimena.wakeywakey.net.MonitorInfo
import com.fabrimena.wakeywakey.net.Protocol
import com.fabrimena.wakeywakey.net.ProtocolJson
import com.fabrimena.wakeywakey.net.StreamQuality
import com.fabrimena.wakeywakey.net.VideoConfig
import com.fabrimena.wakeywakey.video.VideoDecoder
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

enum class Phase { CONNECTING, CONNECTED, RECONNECTING, NEEDS_AUTH, FAILED }

data class CursorPosition(val x: Int, val y: Int, val visible: Boolean)

data class SessionState(
    val phase: Phase = Phase.CONNECTING,
    val pcName: String = "",
    val error: String? = null,
    val video: VideoConfig? = null,
    val monitors: List<MonitorInfo> = emptyList(),
    val rttMs: Int? = null,
    val fps: Int = 0,
    val viaTailscale: Boolean = false,
    val quality: String = "Auto",
    val modifiers: Set<Modifier> = emptySet(),
)

/**
 * Sesión de control remoto. Mantiene la conexión (y la reintenta si se cae la red), el decodificador
 * de video ligado a la Surface y traduce los gestos y el teclado en mensajes para la PC.
 */
class SessionViewModel(private val container: AppContainer, savedState: SavedStateHandle) : ViewModel() {

    private val pcId: String = checkNotNull(savedState["pcId"])

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _cursor = MutableStateFlow(CursorPosition(0, 0, false))
    val cursor: StateFlow<CursorPosition> = _cursor.asStateFlow()

    @Volatile
    private var connection: ControlConnection? = null
    private var decoder: VideoDecoder? = null
    private var surface: Surface? = null
    private var connectJob: Job? = null
    private var pingJob: Job? = null
    private var reconnectAttempts = 0
    private var userClosed = false
    private val renderedFrames = AtomicInteger()
    private var requestedQuality: StreamQuality? = null

    private val listener = object : ControlConnection.Listener {
        override fun onVideoConfig(config: VideoConfig) {
            _state.update { it.copy(video = config) }
            viewModelScope.launch { restartDecoder() }
        }

        override fun onVideoFrame(keyFrame: Boolean, data: ByteArray, offset: Int, length: Int) {
            decoder?.submit(data, offset, length, keyFrame)
        }

        override fun onCursor(x: Int, y: Int, visible: Boolean) {
            _cursor.value = CursorPosition(x, y, visible)
        }

        override fun onPong(rttNanos: Long) {
            _state.update { it.copy(rttMs = (rttNanos / 1_000_000).toInt()) }
        }

        override fun onMonitors(monitors: List<MonitorInfo>) {
            _state.update { it.copy(monitors = monitors) }
        }

        override fun onClosed(reason: String?, error: Throwable?) {
            viewModelScope.launch { handleClosed(reason) }
        }
    }

    /** Conecta. La interfaz debe haber validado la huella antes (las llaves lo exigen). */
    fun connect() {
        if (connectJob?.isActive == true) return
        userClosed = false
        connectJob = viewModelScope.launch {
            val pc = container.pcRepository.get(pcId)
            if (pc == null) {
                fail("Esta PC ya no está vinculada.")
                return@launch
            }
            _state.update {
                it.copy(
                    phase = if (reconnectAttempts > 0) Phase.RECONNECTING else Phase.CONNECTING,
                    pcName = pc.name,
                    error = null,
                )
            }
            try {
                val quality = requestedQuality ?: StreamQuality(bitrateKbps = 0, fps = 60) // 0 = la PC decide
                val conn = container.connector.connect(pc, Protocol.MODE_SESSION, listener, 0, 0, quality)
                connection = conn
                reconnectAttempts = 0
                _state.update {
                    it.copy(
                        phase = Phase.CONNECTED,
                        pcName = conn.welcome.pcName,
                        monitors = conn.welcome.monitors,
                        viaTailscale = com.fabrimena.wakeywakey.domain.Subnets.isTailscale(conn.remoteAddress),
                    )
                }
                startPing()
            } catch (e: ConnectError.AuthRequired) {
                _state.update { it.copy(phase = Phase.NEEDS_AUTH) }
            } catch (e: ConnectError) {
                fail(describe(e))
            } catch (e: Exception) {
                fail(e.message ?: "No se pudo conectar.")
            }
        }
    }

    fun attachSurface(surface: Surface) {
        this.surface = surface
        restartDecoder()
    }

    fun detachSurface() {
        decoder?.stop()
        decoder = null
        surface = null
    }

    fun onTrackpad(actions: List<TrackpadAction>) {
        val conn = connection ?: return
        for (action in actions) {
            when (action) {
                is TrackpadAction.Move -> conn.send(InputMessages.mouseMove(action.dx, action.dy))
                is TrackpadAction.Button -> conn.send(InputMessages.mouseButton(action.button, action.down))
                is TrackpadAction.Scroll -> conn.send(InputMessages.mouseWheel(action.vertical, action.horizontal))
                is TrackpadAction.Zoom -> Unit // Lo maneja la vista.
            }
        }
    }

    fun type(text: String) {
        val modifiers = _state.value.modifiers
        KeyMapper.typed(text, modifiers).forEach { send(it) }
        if (modifiers.isNotEmpty()) clearModifiers()
    }

    fun backspace(count: Int) = KeyMapper.backspaces(count).forEach(::send)

    fun pressKey(virtualKey: Int) {
        KeyMapper.keyPress(virtualKey, _state.value.modifiers).forEach(::send)
        clearModifiers()
    }

    fun toggleModifier(modifier: Modifier) = _state.update {
        it.copy(modifiers = if (modifier in it.modifiers) it.modifiers - modifier else it.modifiers + modifier)
    }

    fun nextMonitor() {
        val state = _state.value
        val monitors = state.monitors
        if (monitors.size < 2) return
        val current = state.video?.monitor ?: 0
        val next = monitors[(monitors.indexOfFirst { it.index == current } + 1).mod(monitors.size)].index
        send(Frame(MessageType.SELECT_MONITOR, byteArrayOf(next.toByte())))
        viewModelScope.launch { container.pcRepository.updateMonitor(pcId, next) }
    }

    fun setQuality(label: String, quality: StreamQuality) {
        requestedQuality = quality
        _state.update { it.copy(quality = label) }
        send(Frame(MessageType.SET_QUALITY, ProtocolJson.bytes(ProtocolJson.quality(quality.bitrateKbps, quality.fps))))
    }

    fun retry() {
        reconnectAttempts = 0
        connect()
    }

    fun disconnect() {
        userClosed = true
        pingJob?.cancel()
        connection?.close()
        connection = null
    }

    override fun onCleared() {
        disconnect()
        detachSurface()
    }

    private fun send(frame: Frame) {
        connection?.send(frame)
    }

    private fun clearModifiers() = _state.update { it.copy(modifiers = emptySet()) }

    private fun restartDecoder() {
        val surface = surface ?: return
        val video = _state.value.video ?: return
        decoder?.stop()
        decoder = VideoDecoder(surface, video.width, video.height).apply {
            onKeyFrameNeeded = { send(Frame(MessageType.REQUEST_KEY_FRAME, ByteArray(0))) }
            onFrameRendered = { renderedFrames.incrementAndGet() }
            start()
        }
        send(Frame(MessageType.REQUEST_KEY_FRAME, ByteArray(0)))
    }

    private fun startPing() {
        pingJob?.cancel()
        pingJob = viewModelScope.launch {
            while (isActive) {
                connection?.send(InputMessages.ping(System.nanoTime()))
                delay(1_000)
                _state.update { it.copy(fps = renderedFrames.getAndSet(0)) }
            }
        }
    }

    private suspend fun handleClosed(reason: String?) {
        pingJob?.cancel()
        connection = null
        if (userClosed) return
        when (reason) {
            "unpaired" -> {
                // La PC ya no conoce este celular: se borra también aquí, con su llave.
                container.pcRepository.remove(pcId)
                fail("Esta PC desvinculó al celular y se quitó de la lista. Para usarla otra vez, agrégala con un PIN.")
            }
            "replaced" -> fail("Otro dispositivo tomó el control de la PC.")
            "kicked" -> fail("La sesión se terminó desde la PC.")
            "shutdown" -> fail("La PC se está apagando o el servicio se detuvo.")
            else -> {
                // Corte de red: se reintenta unas veces antes de rendirse.
                if (reconnectAttempts < MAX_RECONNECTS) {
                    reconnectAttempts++
                    _state.update { it.copy(phase = Phase.RECONNECTING) }
                    delay(800L * reconnectAttempts)
                    connect()
                } else {
                    fail("Se perdió la conexión con la PC.")
                }
            }
        }
    }

    private fun fail(message: String) {
        _state.update { it.copy(phase = Phase.FAILED, error = message) }
    }

    private fun describe(error: ConnectError): String = when (error) {
        is ConnectError.Unreachable ->
            "No se pudo llegar a la PC. Si estás fuera de casa, revisa que Tailscale esté activo en ambos equipos."
        is ConnectError.Rejected -> "La PC no reconoce este celular. Si la desvinculaste, vuelve a agregarla."
        is ConnectError.WrongPc ->
            "La PC presentó otra identidad. Si reinstalaste Wakey-Wakey en la PC, vuelve a vincularla; " +
                "si no, alguien podría estar suplantándola."
        is ConnectError.KeyInvalidated -> "La llave de esta PC ya no es válida. Desvincúlala y vuelve a agregarla."
        is ConnectError.AuthRequired -> "Vuelve a validar tu huella."
    }

    private companion object {
        const val MAX_RECONNECTS = 3
    }
}
