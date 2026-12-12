package com.fabrimena.wakeywakey.ui.session

import android.content.pm.ActivityInfo
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fabrimena.wakeywakey.WakeyApp
import com.fabrimena.wakeywakey.domain.Modifier as KeyModifier
import com.fabrimena.wakeywakey.domain.TrackpadAction
import com.fabrimena.wakeywakey.domain.TrackpadGestures
import com.fabrimena.wakeywakey.domain.VirtualKeys
import com.fabrimena.wakeywakey.net.StreamQuality
import com.fabrimena.wakeywakey.ui.appViewModelWithState
import com.fabrimena.wakeywakey.ui.components.ensureKeyAuth
import com.fabrimena.wakeywakey.ui.components.findActivity
import com.fabrimena.wakeywakey.ui.theme.Accent
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val MAX_ZOOM = 5f

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionScreen(onExit: () -> Unit) {
    val viewModel = appViewModelWithState { container, saved -> SessionViewModel(container, saved) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val cursor by viewModel.cursor.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lock = (context.applicationContext as WakeyApp).container.appLock
    val scope = rememberCoroutineScope()

    val exit = {
        viewModel.disconnect()
        onExit()
    }
    BackHandler(onBack = exit)

    // Pantalla completa, sin apagarse y con la orientación de la pantalla de la PC.
    val video = state.video
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val window = activity?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window?.let {
            WindowCompat.getInsetsController(it, it.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window?.let { WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars()) }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    LaunchedEffect(video?.width, video?.height) {
        val portrait = video != null && video.height > video.width
        context.findActivity()?.requestedOrientation = if (portrait) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    // Conectar requiere la huella reciente: las llaves del Keystore lo exigen.
    LaunchedEffect(Unit) {
        if (ensureKeyAuth(context, lock)) viewModel.connect() else exit()
    }
    LaunchedEffect(state.phase) {
        if (state.phase == Phase.NEEDS_AUTH && ensureKeyAuth(context, lock, force = true)) viewModel.retry()
    }

    var keyboard by remember { mutableStateOf<KeyboardCaptureView?>(null) }
    val imeVisible = WindowInsets.isImeVisible

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
        ) {
            if (video != null) {
                ZoomableVideo(
                    viewModel = viewModel,
                    videoWidth = video.width,
                    videoHeight = video.height,
                    cursor = cursor,
                )
            }
        }

        // Recibe el teclado del celular; es invisible.
        AndroidView(
            factory = { ctx ->
                KeyboardCaptureView(ctx).apply {
                    sink = object : KeyboardSink {
                        override fun onText(text: String) = viewModel.type(text)
                        override fun onBackspace(count: Int) = viewModel.backspace(count)
                        override fun onKey(virtualKey: Int) = viewModel.pressKey(virtualKey)
                    }
                    keyboard = this
                }
            },
            modifier = Modifier.size(1.dp),
        )

        Toolbar(
            state = state,
            imeVisible = imeVisible,
            onKeyboard = { if (imeVisible) keyboard?.hideKeyboard() else keyboard?.showKeyboard() },
            onMonitor = viewModel::nextMonitor,
            onQuality = viewModel::setQuality,
            onExit = exit,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        if (imeVisible) {
            SpecialKeys(
                active = state.modifiers,
                onModifier = viewModel::toggleModifier,
                onKey = viewModel::pressKey,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .imePadding(),
            )
        }

        PhaseOverlay(
            phase = state.phase,
            pcName = state.pcName,
            error = state.error,
            hasVideo = video != null,
            onRetry = {
                scope.launch { if (ensureKeyAuth(context, lock)) viewModel.retry() }
            },
            onExit = exit,
        )
    }
}

/**
 * El video ocupa el mayor tamaño posible manteniendo su proporción. Con zoom, la vista sigue al cursor
 * para que nunca quede fuera de la pantalla. El zoom se hace cambiando el tamaño de la SurfaceView: el
 * compositor del teléfono escala la imagen sin costo y sin agregar latencia.
 */
@Composable
private fun ZoomableVideo(viewModel: SessionViewModel, videoWidth: Int, videoHeight: Int, cursor: CursorPosition) {
    var container by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var left by remember { mutableFloatStateOf(0f) }
    var top by remember { mutableFloatStateOf(0f) }
    val gestures = remember { TrackpadGestures() }

    val fit = if (container == IntSize.Zero) {
        1f
    } else {
        minOf(container.width / videoWidth.toFloat(), container.height / videoHeight.toFloat())
    }
    val baseWidth = videoWidth * fit
    val baseHeight = videoHeight * fit

    fun clamp() {
        val w = baseWidth * zoom
        val h = baseHeight * zoom
        left = if (w <= container.width) (container.width - w) / 2 else left.coerceIn(container.width - w, 0f)
        top = if (h <= container.height) (container.height - h) / 2 else top.coerceIn(container.height - h, 0f)
    }

    LaunchedEffect(container, videoWidth, videoHeight) {
        zoom = 1f
        clamp()
    }

    // Con zoom, la vista se desplaza para mantener el cursor visible.
    LaunchedEffect(cursor, zoom, baseWidth, baseHeight) {
        if (zoom <= 1f || !cursor.visible) return@LaunchedEffect
        val margin = minOf(container.width, container.height) * 0.12f
        val cx = left + cursor.x * fit * zoom
        val cy = top + cursor.y * fit * zoom
        if (cx < margin) left += margin - cx else if (cx > container.width - margin) left -= cx - (container.width - margin)
        if (cy < margin) top += margin - cy else if (cy > container.height - margin) top -= cy - (container.height - margin)
        clamp()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { container = it }
            .pointerInput(baseWidth, baseHeight) {
                awaitPointerEventScope {
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val actions = mutableListOf<TrackpadAction>()
                            event.changes.filter { it.pressed && !it.previousPressed }.forEach {
                                actions += gestures.onDown(it.id.value, it.position.x, it.position.y, it.uptimeMillis)
                            }
                            val moving = event.changes.filter { it.pressed && it.previousPressed }
                            if (moving.isNotEmpty()) {
                                actions += gestures.onMove(
                                    moving.associate { it.id.value to (it.position.x to it.position.y) },
                                    moving.maxOf { it.uptimeMillis },
                                )
                            }
                            event.changes.filter { !it.pressed && it.previousPressed }.forEach {
                                actions += gestures.onUp(it.id.value, it.uptimeMillis)
                            }
                            event.changes.forEach { it.consume() }

                            for (action in actions) {
                                if (action is TrackpadAction.Zoom) {
                                    val newZoom = (zoom * action.factor).coerceIn(1f, MAX_ZOOM)
                                    val u = (action.focusX - left) / zoom
                                    val v = (action.focusY - top) / zoom
                                    left = action.focusX - u * newZoom + action.panX
                                    top = action.focusY - v * newZoom + action.panY
                                    zoom = newZoom
                                    clamp()
                                }
                            }
                            viewModel.onTrackpad(actions)
                        }
                    } finally {
                        viewModel.onTrackpad(gestures.onCancel())
                    }
                }
            },
    ) {
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = viewModel.attachSurface(holder.surface)
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                        override fun surfaceDestroyed(holder: SurfaceHolder) = viewModel.detachSurface()
                    })
                }
            },
            update = { view -> view.holder.setFixedSize(videoWidth, videoHeight) },
            modifier = Modifier.layout { measurable, constraints ->
                val w = (baseWidth * zoom).roundToInt().coerceAtLeast(1)
                val h = (baseHeight * zoom).roundToInt().coerceAtLeast(1)
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.place(left.roundToInt(), top.roundToInt())
                }
            },
        )
    }
}

@Composable
private fun Toolbar(
    state: SessionState,
    imeVisible: Boolean,
    onKeyboard: () -> Unit,
    onMonitor: () -> Unit,
    onQuality: (String, StreamQuality) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    var qualityMenu by remember { mutableStateOf(false) }

    Column(modifier = modifier.padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = { expanded = !expanded },
            shape = RoundedCornerShape(50),
            color = Color.Black.copy(alpha = 0.55f),
        ) {
            val stats = buildString {
                state.rttMs?.let { append("$it ms") }
                if (state.phase == Phase.CONNECTED) append(" · ${state.fps} fps")
                if (state.viaTailscale) append(" · Tailscale")
            }
            Text(
                text = if (stats.isBlank()) "•••" else stats,
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
            )
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            Surface(shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.75f)) {
                Row(
                    modifier = Modifier.padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ToolbarButton(if (imeVisible) "Ocultar teclado" else "Teclado") {
                        onKeyboard()
                        expanded = false
                    }
                    if (state.monitors.size > 1) {
                        val current = state.monitors.indexOfFirst { it.index == state.video?.monitor } + 1
                        ToolbarButton("Pantalla $current/${state.monitors.size}", onClick = onMonitor)
                    }
                    Box {
                        ToolbarButton("Calidad: ${state.quality}") { qualityMenu = true }
                        DropdownMenu(expanded = qualityMenu, onDismissRequest = { qualityMenu = false }) {
                            listOf(
                                "Alta" to StreamQuality.LAN,
                                "Media" to StreamQuality.REMOTE,
                                "Baja" to StreamQuality.LOW,
                            ).forEach { (label, quality) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        qualityMenu = false
                                        onQuality(label, quality)
                                    },
                                )
                            }
                        }
                    }
                    ToolbarButton("Terminar", color = MaterialTheme.colorScheme.error, onClick = onExit)
                }
            }
        }
    }
}

@Composable
private fun ToolbarButton(label: String, color: Color = Color.White, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(12.dp), color = Color.White.copy(alpha = 0.08f)) {
        Text(label, color = color, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    }
}

/** Teclas que no tiene el teclado del celular. Ctrl, Alt, Shift y Win quedan activas para la próxima tecla. */
@Composable
private fun SpecialKeys(
    active: Set<KeyModifier>,
    onModifier: (KeyModifier) -> Unit,
    onKey: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF16161A))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        KeyButton("Esc") { onKey(VirtualKeys.ESCAPE) }
        KeyButton("Tab") { onKey(VirtualKeys.TAB) }
        KeyModifier.entries.forEach { mod ->
            KeyButton(mod.label, highlighted = mod in active) { onModifier(mod) }
        }
        KeyButton("←") { onKey(VirtualKeys.LEFT) }
        KeyButton("↑") { onKey(VirtualKeys.UP) }
        KeyButton("↓") { onKey(VirtualKeys.DOWN) }
        KeyButton("→") { onKey(VirtualKeys.RIGHT) }
        KeyButton("Supr") { onKey(VirtualKeys.DELETE) }
        KeyButton("Inicio") { onKey(VirtualKeys.HOME) }
        KeyButton("Fin") { onKey(VirtualKeys.END) }
    }
}

@Composable
private fun KeyButton(label: String, highlighted: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (highlighted) Accent else Color(0xFF2A2A30),
    ) {
        Text(
            text = label,
            color = if (highlighted) Color.Black else Color.White,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .width(52.dp)
                .padding(vertical = 9.dp),
        )
    }
}

@Composable
private fun PhaseOverlay(
    phase: Phase,
    pcName: String,
    error: String?,
    hasVideo: Boolean,
    onRetry: () -> Unit,
    onExit: () -> Unit,
) {
    if (phase == Phase.CONNECTED && hasVideo) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (hasVideo) 0.6f else 1f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            when (phase) {
                Phase.FAILED -> {
                    Text(error ?: "No se pudo conectar.", color = Color.White, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = onExit) { Text("Volver") }
                        Button(onClick = onRetry) { Text("Reintentar") }
                    }
                }
                Phase.NEEDS_AUTH -> {
                    Text("Valida tu huella para conectar.", color = Color.White)
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = onRetry) { Text("Validar") }
                }
                else -> {
                    CircularProgressIndicator(color = Accent)
                    Spacer(Modifier.height(16.dp))
                    val text = when (phase) {
                        Phase.RECONNECTING -> "Reconectando con $pcName…"
                        Phase.CONNECTED -> "Esperando la imagen de $pcName…"
                        else -> "Conectando con ${pcName.ifBlank { "la PC" }}…"
                    }
                    Text(text, color = Color.White)
                    Spacer(Modifier.height(20.dp))
                    OutlinedButton(onClick = onExit) { Text("Cancelar") }
                }
            }
        }
    }
}
