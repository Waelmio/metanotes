package app.metanotes.ui.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListTintTest {
    private fun rgb(v: Long) = (0xFF000000 or v).toInt()
    private val white = rgb(0xFFFFFF)
    private val dark = rgb(0x131316)
    private val black = rgb(0x000000)
    private val any = listOf(white, black, rgb(0xFFFFF0), rgb(0xFFFF00), rgb(0x4F76F0), rgb(0x0000FF), rgb(0x808080), rgb(0xD9571C), rgb(0x131316))

    @Test fun readsWhatNextcloudWrites() {
        assertEquals(rgb(0x0082C9), ListTint.parse("#0082C9"))
        assertEquals(rgb(0x0082C9), ListTint.parse("#0082c9FF"))
        for (bad in listOf(null, "", "#", "red", "#12345", "#GGGGGG")) assertNull(ListTint.parse(bad))
    }

    @Test fun mixes() {
        assertEquals(white, ListTint.mix(black, white, 0f))
        assertEquals(black, ListTint.mix(black, white, 1f))
        assertEquals(rgb(0xCCCCCC), ListTint.mix(black, white, 0.2f))
    }

    @Test fun contrastIsTheStandardOne() {
        assertEquals(21.0, ListTint.contrast(black, white), 0.01)
        assertEquals(1.0, ListTint.contrast(white, white), 0.0)
    }

    @Test fun aStripeIsAlwaysSeen() {
        for (c in any) for (surface in listOf(white, dark)) assertTrue(ListTint.contrast(ListTint.stripe(c, surface), surface) >= 3.0)
        // A colour that is visible stays as it is.
        assertEquals(rgb(0x4F76F0), ListTint.stripe(rgb(0x4F76F0), white))
    }

    /** The names stand on at most this much of the list's colour: readable for every colour (4.5:1). */
    @Test fun namesStayReadableOnTheTint() {
        for (c in any) {
            assertTrue(ListTint.contrast(ListTint.mix(c, white, 0.20f), rgb(0x1C1B1F)) >= 4.5)
            assertTrue(ListTint.contrast(ListTint.mix(c, dark, 0.36f), rgb(0xECEBEF)) >= 4.5)
        }
    }
}
