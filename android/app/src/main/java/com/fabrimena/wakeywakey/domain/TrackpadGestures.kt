package com.fabrimena.wakeywakey.domain

import com.fabrimena.wakeywakey.net.MouseButton
import kotlin.math.abs
import kotlin.math.hypot

/** Lo que el touchpad le pide hacer a la PC (o a la vista, en el caso del zoom). */
sealed interface TrackpadAction {
    /** Mover el cursor, en píxeles de la PC. */
    data class Move(val dx: Int, val dy: Int) : TrackpadAction

    data class Button(val button: MouseButton, val down: Boolean) : TrackpadAction

    /** Rueda en unidades de Windows (120 = una muesca). Positivo = arriba / derecha. */
    data class Scroll(val vertical: Int, val horizontal: Int) : TrackpadAction

    /** Zoom local de la imagen (no se manda a la PC). [factor] > 1 acerca. */
    data class Zoom(val factor: Float, val focusX: Float, val focusY: Float, val panX: Float, val panY: Float) :
        TrackpadAction
}

data class TrackpadSettings(
    /** Píxeles de la PC por píxel del celular cuando el dedo se mueve despacio. */
    val sensitivity: Float = 1.1f,
    /** Cuánto se acelera el cursor con movimientos rápidos. */
    val acceleration: Float = 0.9f,
    /** Unidades de rueda por píxel de desplazamiento con dos dedos. */
    val scrollPerPixel: Float = 3.0f,
    val touchSlop: Float = 10f,
    val tapTimeoutMs: Long = 220,
    val doubleTapWindowMs: Long = 300,
)

/**
 * Convierte toques en acciones de mouse, como el touchpad de una laptop:
 *
 * - Un dedo: mover el cursor (con aceleración). Un toque corto: clic izquierdo.
 * - Tocar dos veces y arrastrar en el segundo toque: mantener el botón izquierdo (arrastrar).
 * - Dos dedos: tocar = clic derecho; deslizar = rueda; pellizcar = zoom de la imagen.
 *
 * No depende de Android: recibe coordenadas y tiempos, así que se prueba en la JVM.
 */
class TrackpadGestures(private val settings: TrackpadSettings = TrackpadSettings()) {

    private enum class State { IDLE, ONE_FINGER, DRAG_PENDING, DRAGGING, TWO_FINGER, SCROLLING, ZOOMING, WAIT_ALL_UP }

    private data class Point(var x: Float, var y: Float)

    private var state = State.IDLE
    private val pointers = linkedMapOf<Long, Point>()
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var lastMoveTime = 0L
    private var remainderX = 0f
    private var remainderY = 0f
    private var scrollRemainderV = 0f
    private var scrollRemainderH = 0f
    private var lastTapEnd = Long.MIN_VALUE / 2
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var twoStartCentroid = Point(0f, 0f)
    private var twoStartDistance = 0f
    private var lastCentroid = Point(0f, 0f)
    private var lastDistance = 0f

    fun onDown(id: Long, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        pointers[id] = Point(x, y)
        return when (pointers.size) {
            1 -> {
                downTime = timeMs
                downX = x
                downY = y
                moved = false
                lastMoveTime = timeMs
                remainderX = 0f
                remainderY = 0f
                val nearLastTap = hypot(x - lastTapX, y - lastTapY) < settings.touchSlop * 6
                state = if (timeMs - lastTapEnd <= settings.doubleTapWindowMs && nearLastTap) {
                    State.DRAG_PENDING
                } else {
                    State.ONE_FINGER
                }
                emptyList()
            }
            2 -> {
                if (state == State.ONE_FINGER || state == State.DRAG_PENDING) {
                    state = State.TWO_FINGER
                    downTime = timeMs
                    twoStartCentroid = centroid()
                    twoStartDistance = spread()
                    lastCentroid = twoStartCentroid.copy()
                    lastDistance = twoStartDistance
                    scrollRemainderV = 0f
                    scrollRemainderH = 0f
                }
                emptyList()
            }
            else -> {
                if (state != State.DRAGGING) state = State.WAIT_ALL_UP
                emptyList()
            }
        }
    }

    fun onMove(positions: Map<Long, Pair<Float, Float>>, timeMs: Long): List<TrackpadAction> {
        val actions = mutableListOf<TrackpadAction>()
        when (state) {
            State.ONE_FINGER, State.DRAG_PENDING, State.DRAGGING -> {
                val (id, point) = pointers.entries.firstOrNull() ?: return actions
                val (x, y) = positions[id] ?: return actions
                if (!moved && hypot(x - downX, y - downY) < settings.touchSlop) return actions
                if (!moved) {
                    moved = true
                    // El tramo dentro del umbral no se cuenta, para que un toque no mueva el cursor.
                    point.x = x
                    point.y = y
                    lastMoveTime = timeMs
                    if (state == State.DRAG_PENDING) {
                        state = State.DRAGGING
                        actions += TrackpadAction.Button(MouseButton.LEFT, true)
                    }
                    return actions
                }
                val dx = x - point.x
                val dy = y - point.y
                point.x = x
                point.y = y
                val dt = (timeMs - lastMoveTime).coerceAtLeast(1)
                lastMoveTime = timeMs
                accelerated(dx, dy, dt)?.let(actions::add)
            }
            State.TWO_FINGER, State.SCROLLING, State.ZOOMING -> {
                positions.forEach { (id, p) -> pointers[id]?.apply { x = p.first; y = p.second } }
                if (pointers.size < 2) return actions
                val c = centroid()
                val d = spread()
                if (state == State.TWO_FINGER) {
                    val pinch = abs(d - twoStartDistance)
                    val pan = hypot(c.x - twoStartCentroid.x, c.y - twoStartCentroid.y)
                    state = when {
                        pinch > settings.touchSlop * 3 && pinch > pan -> State.ZOOMING
                        pan > settings.touchSlop -> State.SCROLLING
                        else -> return actions
                    }
                }
                if (state == State.SCROLLING) {
                    // Desplazamiento natural, como en el celular: el contenido sigue a los dedos.
                    scrollRemainderV += (c.y - lastCentroid.y) * settings.scrollPerPixel
                    scrollRemainderH += -(c.x - lastCentroid.x) * settings.scrollPerPixel
                    val v = scrollRemainderV.toInt()
                    val h = scrollRemainderH.toInt()
                    scrollRemainderV -= v
                    scrollRemainderH -= h
                    if (v != 0 || h != 0) actions += TrackpadAction.Scroll(v, h)
                } else if (lastDistance > 0f) {
                    actions += TrackpadAction.Zoom(d / lastDistance, c.x, c.y, c.x - lastCentroid.x, c.y - lastCentroid.y)
                }
                lastCentroid = c
                lastDistance = d
            }
            else -> Unit
        }
        return actions
    }

    fun onUp(id: Long, timeMs: Long): List<TrackpadAction> {
        val actions = mutableListOf<TrackpadAction>()
        val wasCount = pointers.size
        pointers.remove(id)
        when (state) {
            State.ONE_FINGER -> {
                if (!moved && timeMs - downTime <= settings.tapTimeoutMs) {
                    actions += click(MouseButton.LEFT)
                    lastTapEnd = timeMs
                    lastTapX = downX
                    lastTapY = downY
                }
                state = State.IDLE
            }
            State.DRAG_PENDING -> {
                // Segundo toque sin moverse: es un doble clic (el primer clic ya se envió).
                if (!moved) actions += click(MouseButton.LEFT)
                lastTapEnd = Long.MIN_VALUE / 2
                state = State.IDLE
            }
            State.DRAGGING -> {
                if (pointers.isEmpty()) {
                    actions += TrackpadAction.Button(MouseButton.LEFT, false)
                    state = State.IDLE
                }
            }
            State.TWO_FINGER -> {
                if (wasCount == 2 && timeMs - downTime <= settings.tapTimeoutMs * 2) {
                    actions += click(MouseButton.RIGHT)
                }
                state = if (pointers.isEmpty()) State.IDLE else State.WAIT_ALL_UP
            }
            State.SCROLLING, State.ZOOMING, State.WAIT_ALL_UP -> {
                state = if (pointers.isEmpty()) State.IDLE else State.WAIT_ALL_UP
            }
            State.IDLE -> Unit
        }
        return actions
    }

    /** El sistema canceló el gesto: se suelta cualquier botón que haya quedado presionado. */
    fun onCancel(): List<TrackpadAction> {
        val actions = if (state == State.DRAGGING) {
            listOf(TrackpadAction.Button(MouseButton.LEFT, false))
        } else {
            emptyList()
        }
        pointers.clear()
        state = State.IDLE
        return actions
    }

    private fun accelerated(dx: Float, dy: Float, dtMs: Long): TrackpadAction.Move? {
        val speed = hypot(dx, dy) / dtMs // píxeles del celular por milisegundo
        val gain = settings.sensitivity * (1f + settings.acceleration * (speed - 0.25f).coerceIn(0f, 2.5f))
        remainderX += dx * gain
        remainderY += dy * gain
        val outX = remainderX.toInt()
        val outY = remainderY.toInt()
        remainderX -= outX
        remainderY -= outY
        return if (outX != 0 || outY != 0) TrackpadAction.Move(outX, outY) else null
    }

    private fun click(button: MouseButton) =
        listOf(TrackpadAction.Button(button, true), TrackpadAction.Button(button, false))

    private fun centroid(): Point {
        val points = pointers.values.take(2)
        return Point(points.map { it.x }.average().toFloat(), points.map { it.y }.average().toFloat())
    }

    private fun spread(): Float {
        val points = pointers.values.take(2)
        return if (points.size < 2) 0f else hypot(points[0].x - points[1].x, points[0].y - points[1].y)
    }
}
