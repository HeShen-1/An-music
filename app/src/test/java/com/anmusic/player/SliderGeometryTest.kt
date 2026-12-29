package com.anmusic.player

import com.anmusic.player.ui.components.sliderValueAt
import org.junit.Assert.assertEquals
import org.junit.Test

class SliderGeometryTest {
    @Test
    fun visualEndpointsMapToExactSeekPositions() {
        val timeline = 0f..600_000f
        assertEquals(0f, sliderValueAt(7f, 200f, 7f, timeline), 0f)
        assertEquals(300_000f, sliderValueAt(100f, 200f, 7f, timeline), 0f)
        assertEquals(600_000f, sliderValueAt(193f, 200f, 7f, timeline), 0f)
        assertEquals(600_000f, sliderValueAt(240f, 200f, 7f, timeline), 0f)
    }

    @Test
    fun volumeUnityMatchesTheCenterTickAtDifferentDensities() {
        assertEquals(100f, sliderValueAt(150f, 300f, 21f, 0f..200f), 0f)
    }
}
