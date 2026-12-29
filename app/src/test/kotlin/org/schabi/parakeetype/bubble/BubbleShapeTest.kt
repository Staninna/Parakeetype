package org.schabi.parakeetype.bubble

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class BubbleShapeTest {

    @Test
    fun `the button has nine scallops`() {
        val cookie = Silhouette.of(MaterialShapes.Cookie9Sided)
        val peaks = (0 until 180).count { cookie[it] >= cookie[(it + 179) % 180] && cookie[it] > cookie[(it + 1) % 180] }
        assertEquals(9, peaks)
        assertTrue((0 until 180).all { cookie[it] in 0.75f..1.1f })
    }

    @Test
    fun `silence and room noise keep the line flat, a voice moves it`() {
        assertEquals(0f, voiceStrength(0f), 0f)
        assertEquals(0f, voiceStrength(0.25f), 0f)
        assertTrue(voiceStrength(0.55f) in 0.4f..0.7f)
        assertEquals(1f, voiceStrength(1f), 0f)
    }
}
