// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.event

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VietnameseCompositionTest {

    private fun composition(
        raw: String,
        method: VietnameseMethod = VietnameseMethod.VNI,
        style: VietnameseToneStyle = VietnameseToneStyle.TRADITIONAL
    ): VietnameseComposition {
        val composition = VietnameseComposition(method, style)
        var index = 0
        while (index < raw.length) {
            val codePoint = raw.codePointAt(index)
            composition.appendRaw(codePoint)
            index += Character.charCount(codePoint)
        }
        return composition
    }

    @Test fun deleteWholeAccentedVowel() {
        val composition = composition("u74")
        assertEquals("ữ", composition.render())
        assertTrue(composition.deleteLast())
        assertEquals("", composition.render())
    }

    @Test fun deleteKeepsToneOnRemainingVowel() {
        val composition = composition("toan1")
        assertEquals("toán", composition.render())
        assertTrue(composition.deleteLast())
        // deleting the coda must not drag the tone back to o
        assertEquals("toá", composition.render())
    }

    @Test fun deleteToneCarrierRemovesTone() {
        val composition = composition("hoa1", style = VietnameseToneStyle.MODERN)
        assertEquals("hoá", composition.render())
        assertTrue(composition.deleteLast())
        // the deleted vowel carried the tone, so it must not move to o
        assertEquals("ho", composition.render())
    }

    @Test fun escapedLiteralDeletesCleanly() {
        val composition = composition("a11")
        assertEquals("a1", composition.render())
        assertTrue(composition.deleteLast())
        assertEquals("a", composition.render())
    }

    @Test fun deleteOneDisplayedCharacterAtATime() {
        val composition = composition("tie6ng1")
        assertEquals("tiếng", composition.render())

        assertTrue(composition.deleteLast())
        assertEquals("tiến", composition.render())
        assertTrue(composition.deleteLast())
        assertEquals("tiế", composition.render())
        assertTrue(composition.deleteLast())
        assertEquals("ti", composition.render())
        assertTrue(composition.deleteLast())
        assertEquals("t", composition.render())
        assertTrue(composition.deleteLast())
        assertEquals("", composition.render())
        assertFalse(composition.deleteLast())
    }

    @Test fun toneWithoutVowelIsNotConsumed() {
        val composition = composition("vn")
        assertFalse(composition.applyKey('1'.code))
        composition.appendLiteral("1")
        assertEquals("vn1", composition.render())
    }

    @Test fun telexLoneW() {
        assertEquals("ư", composition("w", VietnameseMethod.TELEX).render())
        assertEquals("như", composition("nhw", VietnameseMethod.TELEX).render())
        assertEquals("w", composition("ww", VietnameseMethod.TELEX).render())
    }

    @Test fun telexUoFollowedByLetterBecomesUoHorn() {
        assertEquals("uơ", composition("uow", VietnameseMethod.TELEX).render())
        assertEquals("thuở", composition("thuowr", VietnameseMethod.TELEX).render())
        assertEquals("đường", composition("dduowngf", VietnameseMethod.TELEX).render())
    }
}
