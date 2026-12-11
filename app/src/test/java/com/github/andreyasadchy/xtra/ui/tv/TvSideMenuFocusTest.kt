package com.github.andreyasadchy.xtra.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvSideMenuFocusTest {

    @Test
    fun normalVerticalNavigationMovesAndStopsAtEdges() {
        assertEquals(2, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = 1, selectedSlot = 1, moveDown = true))
        assertEquals(0, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = 1, selectedSlot = 1, moveDown = false))
        assertEquals(-1, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = 4, selectedSlot = 4, moveDown = true))
        assertEquals(-1, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = 0, selectedSlot = 0, moveDown = false))
    }

    @Test
    fun untrackedFocusRecoversFromSelectedSlot() {
        assertEquals(3, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = -1, selectedSlot = 2, moveDown = true))
        assertEquals(1, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = -1, selectedSlot = 2, moveDown = false))
        assertEquals(4, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = -1, selectedSlot = 4, moveDown = true))
        assertEquals(0, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = -1, selectedSlot = 0, moveDown = false))
    }

    @Test
    fun untrackedFocusWithUnknownSelectedSlotFallsBackSafely() {
        assertEquals(1, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = -1, selectedSlot = -1, moveDown = true))
        assertEquals(0, resolveSideMenuVerticalTarget(slotCount = 5, currentSlot = -1, selectedSlot = -1, moveDown = false))
        assertEquals(0, resolveSideMenuVerticalTarget(slotCount = 1, currentSlot = -1, selectedSlot = -1, moveDown = true))
        assertEquals(-1, resolveSideMenuVerticalTarget(slotCount = 0, currentSlot = -1, selectedSlot = -1, moveDown = true))
    }

    @Test
    fun hasFocusedEntryTracksRegularAndNowPlayingStates() {
        val state = TvMenuState()
        assertFalse(state.hasFocusedEntry())

        state.focusedId = 42
        assertTrue(state.hasFocusedEntry())

        state.requestFocusSelected()
        assertFalse(state.hasFocusedEntry())

        state.isNowPlayingOpenFocused = true
        assertTrue(state.hasFocusedEntry())

        state.isNowPlayingOpenFocused = false
        state.isNowPlayingCloseFocused = true
        assertTrue(state.hasFocusedEntry())
    }
}
