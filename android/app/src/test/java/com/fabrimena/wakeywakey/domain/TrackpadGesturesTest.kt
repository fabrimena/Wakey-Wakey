package com.fabrimena.wakeywakey.domain

import com.fabrimena.wakeywakey.net.MouseButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadGesturesTest {

    private val settings = TrackpadSettings(sensitivity = 1f, acceleration = 0f)

    @Test
    fun shortTap_isLeftClick() {
        val g = TrackpadGestures(settings)
        g.onDown(1, 100f, 100f, 0)
        val actions = g.onUp(1, 100)
        assertEquals(click(MouseButton.LEFT), actions)
    }

    @Test
    fun longPressWithoutMoving_isNotClick() {
        val g = TrackpadGestures(settings)
        g.onDown(1, 100f, 100f, 0)
        assertTrue(g.onUp(1, 1_000).isEmpty())
    }

    @Test
    fun moveWithinSlop_doesNothing() {
        val g = TrackpadGestures(settings)
        g.onDown(1, 100f, 100f, 0)
        assertTrue(g.onMove(mapOf(1L to (105f to 103f)), 16).isEmpty())
    }

    @Test
    fun oneFingerMove_movesCursorAfterSlop() {
        val g = TrackpadGestures(settings)
        g.onDown(1, 100f, 100f, 0)
        g.onMove(mapOf(1L to (120f to 100f)), 16) // cruza el umbral: no mueve
        val actions = g.onMove(mapOf(1L to (150f to 110f)), 32)
        assertEquals(listOf(TrackpadAction.Move(30, 10)), actions)
        // Un movimiento no es un clic al soltar.
        assertTrue(g.onUp(1, 100).isEmpty())
    }

    @Test
    fun fractionalMoves_accumulate() {
        val g = TrackpadGestures(settings.copy(sensitivity = 0.5f))
        g.onDown(1, 0f, 0f, 0)
        g.onMove(mapOf(1L to (20f to 0f)), 16)
        val first = g.onMove(mapOf(1L to (21f to 0f)), 32)
        val second = g.onMove(mapOf(1L to (22f to 0f)), 48)
        assertTrue(first.isEmpty())
        assertEquals(listOf(TrackpadAction.Move(1, 0)), second)
    }

    @Test
    fun fastMoves_areAccelerated() {
        val slow = TrackpadGestures(TrackpadSettings(sensitivity = 1f, acceleration = 1f))
        val fast = TrackpadGestures(TrackpadSettings(sensitivity = 1f, acceleration = 1f))
        listOf(slow, fast).forEach {
            it.onDown(1, 0f, 0f, 0)
            it.onMove(mapOf(1L to (20f to 0f)), 1)
        }
        val slowMove = slow.onMove(mapOf(1L to (40f to 0f)), 200).single() as TrackpadAction.Move
        val fastMove = fast.onMove(mapOf(1L to (40f to 0f)), 3).single() as TrackpadAction.Move
        assertTrue(fastMove.dx > slowMove.dx)
    }

    @Test
    fun doubleTapAndDrag_holdsLeftButton() {
        val g = TrackpadGestures(settings)
        g.onDown(1, 100f, 100f, 0)
        g.onUp(1, 80)
        g.onDown(2, 102f, 101f, 200)
        val start = g.onMove(mapOf(2L to (130f to 101f)), 216)
        assertEquals(listOf(TrackpadAction.Button(MouseButton.LEFT, true)), start)
        val drag = g.onMove(mapOf(2L to (150f to 101f)), 232)
        assertEquals(listOf(TrackpadAction.Move(20, 0)), drag)
        assertEquals(listOf(TrackpadAction.Button(MouseButton.LEFT, false)), g.onUp(2, 300))
    }

    @Test
    fun doubleTap_isDoubleClick() {
        val g = TrackpadGestures(settings)
        g.onDown(1, 100f, 100f, 0)
        val first = g.onUp(1, 80)
        g.onDown(2, 100f, 100f, 200)
        val second = g.onUp(2, 260)
        assertEquals(click(MouseButton.LEFT), first)
        assertEquals(click(MouseButton.LEFT), second)
    }

    @Test
    fun twoFingerTap_isRightClick() {
        val g = TrackpadGestures(settings)
        g.onDown(1, 100f, 100f, 0)
        g.onDown(2, 200f, 100f, 20)
        val actions = g.onUp(1, 120) + g.onUp(2, 130)
        assertEquals(click(MouseButton.RIGHT), actions)
    }

    @Test
    fun twoFingerDrag_scrollsNaturally() {
        val g = TrackpadGestures(settings.copy(scrollPerPixel = 2f))
        g.onDown(1, 100f, 300f, 0)
        g.onDown(2, 200f, 300f, 10)
        g.onMove(mapOf(1L to (100f to 280f), 2L to (200f to 280f)), 30) // decide desplazamiento
        val actions = g.onMove(mapOf(1L to (100f to 270f), 2L to (200f to 270f)), 46)
        // Dedos hacia arriba: el contenido sube, la página baja (rueda negativa).
        assertEquals(listOf(TrackpadAction.Scroll(-20, 0)), actions)
        assertTrue((g.onUp(1, 100) + g.onUp(2, 110)).isEmpty())
    }

    @Test
    fun pinch_zoomsView() {
        val g = TrackpadGestures(settings)
        g.onDown(1, 100f, 100f, 0)
        g.onDown(2, 200f, 100f, 10)
        g.onMove(mapOf(1L to (60f to 100f), 2L to (240f to 100f)), 30) // decide zoom
        val actions = g.onMove(mapOf(1L to (40f to 100f), 2L to (260f to 100f)), 46)
        val zoom = actions.single() as TrackpadAction.Zoom
        assertTrue(zoom.factor > 1f)
    }

    @Test
    fun cancelWhileDragging_releasesButton() {
        val g = TrackpadGestures(settings)
        g.onDown(1, 100f, 100f, 0)
        g.onUp(1, 80)
        g.onDown(2, 100f, 100f, 200)
        g.onMove(mapOf(2L to (140f to 100f)), 216)
        assertEquals(listOf(TrackpadAction.Button(MouseButton.LEFT, false)), g.onCancel())
    }

    private fun click(button: MouseButton) =
        listOf(TrackpadAction.Button(button, true), TrackpadAction.Button(button, false))
}
