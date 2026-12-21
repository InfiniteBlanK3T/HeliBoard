// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.event

import android.text.InputType
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.isEmoji
import helium314.keyboard.latin.settings.Settings
import java.text.Normalizer
import java.util.ArrayList

/** Which Vietnamese typing convention a [VietnameseCombiner] implements. */
enum class VietnameseMethod { VNI, TELEX }

/** Where the tone mark goes in the ambiguous open syllables `oa`, `oe`, `uy`. */
enum class VietnameseToneStyle { TRADITIONAL, MODERN }

/**
 * Vietnamese input combiner, supporting both VNI and Telex.
 *
 * VNI uses digits after the vowel/syllable:
 *   1 sắc   2 huyền   3 hỏi   4 ngã   5 nặng
 *   6 â/ê/ô   7 ơ/ư   8 ă   9 đ   0 remove diacritics
 *
 * Telex uses letters:
 *   s sắc   f huyền   r hỏi   x ngã   j nặng
 *   w → ơ/ư/ă (lone w → ư)   z remove diacritics   doubled vowel → â/ê/ô   dd → đ
 *
 * The composition is stored as displayed letters, not as raw keystrokes. This makes
 * backspace delete one whole character (including its tone/shape marks) and gives the
 * repeat-to-escape sequences (`a11`, `o77`) a natural meaning. Tone placement is still
 * recomputed as the syllable grows.
 */
class VietnameseCombiner(
    private val method: VietnameseMethod
) : Combiner {

    private val composition = VietnameseComposition(method, VietnameseToneStyle.TRADITIONAL)

    override fun processEvent(previousEvents: ArrayList<Event>?, event: Event): Event {
        composition.toneStyle = currentToneStyle()
        // Numeric and password fields rely on the normal commit / key-event paths
        // (see InputLogic.handleNonSeparatorEvent, workaround for issue #585). Composing
        // text is fragile there (OTP fields, maxLength, focus changes), so do not combine.
        if (!isCombiningAllowed()) return event

        // Switching between alphabet / symbols / numpad must not end the composition:
        // VNI users need to reach the digit modifiers on another page.
        if (event.keyCode in NON_COMMITTING_KEYS) return event

        // Text restored from the editor (recorrection, resumed suggestions) is already
        // displayed text. Replaying it as raw keystrokes would re-apply modifiers and turn
        // e.g. "test" into "tét" or reopen escaped literals. Keep it as-is instead.
        if (event.isAlreadyTyped) {
            val codePoint = event.codePoint
            if (codePoint != Event.NOT_A_CODE_POINT && Character.isValidCodePoint(codePoint)) {
                composition.appendDisplayText(codePoint)
                return Event.createConsumedEvent(event)
            }
            return event
        }

        if (event.keyCode == KeyCode.DELETE) {
            if (composition.deleteLast()) {
                if (composition.isEmpty) composition.clear()
                // The consumed DELETE is handled by InputLogic.handleConsumedEvent, which clears
                // the composing span when the composition becomes empty.
                return Event.createConsumedEvent(event)
            }
            // no composing state -> let backspace propagate to the editor
            return event
        }

        val codePoint = event.codePoint
        val isValidCodePoint = codePoint != Integer.MAX_VALUE && Character.isValidCodePoint(codePoint)
        val isWhitespace = isValidCodePoint && Character.isWhitespace(codePoint)

        if (event.isFunctionalKeyEvent || isWhitespace) {
            return commitAndReset(event)
        }
        if (!isValidCodePoint) return Event.createConsumedEvent(event)

        // Emoji behave like separators: commit the word, then insert the emoji.
        if (isEmoji(codePoint)) {
            return if (composition.isEmpty) event else commitAndReset(event)
        }

        // With an empty composition there is nothing a digit or punctuation could modify.
        // Let the normal InputLogic path handle it, including sendDownUpKeyEvent in number fields.
        if (composition.isEmpty && !isAsciiLetter(codePoint)) return event

        // Let normal separator handling commit the word and insert the punctuation, so
        // auto-space / double-space / history keep working.
        if (composition.isNotEmpty && isSeparator(codePoint)) return commitAndReset(event)

        if (composition.applyKey(codePoint)) return Event.createConsumedEvent(event)

        // A modifier that cannot apply (e.g. a tone digit in a syllable without a vowel)
        // is kept as a literal instead of silently disappearing.
        composition.appendLiteral(String(Character.toChars(codePoint)))
        return Event.createConsumedEvent(event)
    }

    override val combiningStateFeedback: CharSequence
        get() {
            composition.toneStyle = currentToneStyle()
            return composition.render()
        }

    override fun reset() {
        composition.clear()
    }

    private fun currentToneStyle(): VietnameseToneStyle =
        if (runCatching { Settings.getValues()?.mVietnameseModernTone }.getOrNull() == true)
            VietnameseToneStyle.MODERN
        else
            VietnameseToneStyle.TRADITIONAL

    private fun commitAndReset(event: Event): Event {
        val converted = composition.render()
        composition.clear()
        return Event.createSoftwareTextEvent(converted, KeyCode.MULTIPLE_CODE_POINTS, event)
    }

    private fun isCombiningAllowed(): Boolean {
        val settings = runCatching { Settings.getValues() }.getOrNull() ?: return true
        val attributes = settings.mInputAttributes
        val inputClass = attributes.mInputType and InputType.TYPE_MASK_CLASS
        return inputClass == InputType.TYPE_CLASS_TEXT && !attributes.mIsPasswordField
    }

    private fun isSeparator(codePoint: Int): Boolean {
        val settings = runCatching { Settings.getValues() }.getOrNull() ?: return false
        return settings.mSpacingAndPunctuations.isWordSeparator(codePoint)
    }

    companion object {
        private val NON_COMMITTING_KEYS = setOf(
            KeyCode.SHIFT,
            KeyCode.CAPS_LOCK,
            KeyCode.ALPHA,
            KeyCode.SYMBOL,
            KeyCode.SYMBOL_ALPHA,
            KeyCode.NUMPAD
        )

        private fun isAsciiLetter(codePoint: Int) =
            codePoint in 'a'.code..'z'.code || codePoint in 'A'.code..'Z'.code
    }
}

/**
 * Pure conversion from a raw Vietnamese keystroke sequence to the display string.
 * Kept as a thin wrapper for the unit tests; the combiner uses [VietnameseComposition]
 * directly so that backspace can delete displayed characters.
 */
object VietnameseConverter {
    fun convert(raw: String, method: VietnameseMethod, toneStyle: VietnameseToneStyle): String {
        val composition = VietnameseComposition(method, toneStyle)
        var index = 0
        while (index < raw.length) {
            val codePoint = raw.codePointAt(index)
            composition.appendRaw(codePoint)
            index += Character.charCount(codePoint)
        }
        return composition.render()
    }
}

/**
 * Stateful Vietnamese composition, free of Android dependencies so it can be unit tested
 * on the JVM.
 *
 * A composition is a sequence of [Run]s (a run is a maximal sequence of letters, carrying
 * at most one tone) and [Literal]s (digits/punctuation that cannot be interpreted). Every
 * displayed Vietnamese letter is one [Unit] (base + shape + optional tone), so deleting the
 * last unit deletes exactly one displayed character.
 */
class VietnameseComposition(
    private val method: VietnameseMethod,
    var toneStyle: VietnameseToneStyle
) {
    private sealed interface Element
    private class Run : Element {
        val units = ArrayList<Unit>()
        var tone = Tone.NONE
        var pinnedToneTarget: Unit? = null
    }
    private class Literal(val text: String) : Element

    private class Unit(
        val base: Char,
        var shape: Shape = Shape.NONE,
        val upper: Boolean = false,
        val syntheticHorn: Boolean = false,
        var autoHorn: Boolean = false
    )

    private enum class Shape { NONE, CIRCUMFLEX, BREVE, HORN, STROKE }
    private enum class Tone { NONE, ACUTE, GRAVE, HOOK, TILDE, DOT }

    private val elements = ArrayList<Element>()

    val isEmpty: Boolean get() = elements.isEmpty()
    val isNotEmpty: Boolean get() = !elements.isEmpty()

    fun clear() {
        elements.clear()
    }

    fun appendLiteral(text: String) {
        elements.add(Literal(text))
    }

    /**
     * Applies one keystroke. Returns false when the keystroke cannot modify the composition;
     * the caller then decides whether to keep it as a literal or pass it through.
     */
    fun applyKey(codePoint: Int): Boolean {
        val c = if (codePoint in 0..0xFFFF) codePoint.toChar() else null
        if (c != null && (c in 'a'..'z' || c in 'A'..'Z')) {
            if (method == VietnameseMethod.VNI) {
                appendLetter(c.lowercaseChar(), c.isUpperCase())
                return true
            }
            return applyTelexKey(c)
        }
        return if (method == VietnameseMethod.VNI) applyVniKey(codePoint) else false
    }

    /** Appends one raw code point, keeping anything that cannot be interpreted as a literal. */
    fun appendRaw(codePoint: Int) {
        if (!applyKey(codePoint)) {
            appendLiteral(String(Character.toChars(codePoint)))
        }
    }

    /**
     * Appends one already displayed code point without interpreting it as a keystroke.
     * Letters (including precomposed Vietnamese ones) become units so later typing and
     * deletion continue to work on the syllable structure.
     */
    fun appendDisplayText(codePoint: Int) {
        val c = if (codePoint in 0..0xFFFF) codePoint.toChar() else null
        if (c != null && Character.isLetter(c)) {
            val decomposed = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
            val baseChar = decomposed[0].lowercaseChar()
            var shape = Shape.NONE
            var tone = Tone.NONE
            for (i in 1 until decomposed.length) {
                when (decomposed[i]) {
                    COMBINING_CIRCUMFLEX -> shape = Shape.CIRCUMFLEX
                    COMBINING_BREVE -> shape = Shape.BREVE
                    COMBINING_HORN -> shape = Shape.HORN
                    COMBINING_ACUTE -> tone = Tone.ACUTE
                    COMBINING_GRAVE -> tone = Tone.GRAVE
                    COMBINING_HOOK_ABOVE -> tone = Tone.HOOK
                    COMBINING_TILDE -> tone = Tone.TILDE
                    COMBINING_DOT_BELOW -> tone = Tone.DOT
                }
            }
            if (baseChar == 'd' && c.toString() == "đ") {
                shape = Shape.STROKE
            }
            if (baseChar in 'a'..'z') {
                val run = currentRun
                val toneFits = tone != Tone.NONE && run != null && run.tone == Tone.NONE
                val startRun = tone == Tone.NONE || toneFits
                if (startRun) {
                    appendLetter(baseChar, c.isUpperCase(), shape)
                    if (toneFits) run.tone = tone
                } else {
                    // A precomposed letter carrying its own tone that cannot share the current
                    // run's tone: keep it separate so neither tone is lost or moved.
                    val newRun = Run()
                    newRun.units.add(Unit(baseChar, shape, c.isUpperCase()))
                    newRun.tone = tone
                    elements.add(newRun)
                }
                return
            }
        }
        appendLiteral(String(Character.toChars(codePoint)))
    }

    /** Deletes the last displayed character. Returns false if the composition is empty. */
    fun deleteLast(): Boolean {
        val last = elements.lastOrNull() ?: return false
        when (last) {
            is Literal -> elements.removeAt(elements.lastIndex)
            is Run -> {
                if (last.units.isEmpty()) {
                    elements.removeAt(elements.lastIndex)
                    return true
                }
                val target = toneTargetUnit(last)
                val removed = last.units.removeAt(last.units.lastIndex)
                if (last.units.isEmpty()) {
                    elements.removeAt(elements.lastIndex)
                } else if (target != null && target === removed) {
                    // The deleted character carried the tone, so it must not move the
                    // mark onto a different remaining character.
                    last.tone = Tone.NONE
                    last.pinnedToneTarget = null
                } else {
                    last.pinnedToneTarget = if (last.tone != Tone.NONE) target else null
                }
            }
        }
        return true
    }

    fun render(): String {
        val sb = StringBuilder()
        for (element in elements) {
            when (element) {
                is Literal -> sb.append(element.text)
                is Run -> renderRun(element, sb)
            }
        }
        return sb.toString()
    }

    // ---- Telex ----

    private fun applyTelexKey(c: Char): Boolean {
        val lc = c.lowercaseChar()
        val upper = c.isUpperCase()
        val run = currentRun
        val last = run?.units?.lastOrNull()

        // doubled vowel -> circumflex (aa ee oo)
        if (last != null && lc in "aeo" && last.base == lc) {
            when (last.shape) {
                Shape.NONE -> {
                    last.shape = Shape.CIRCUMFLEX
                    run.pinnedToneTarget = null
                    return true
                }
                Shape.CIRCUMFLEX -> {
                    last.shape = Shape.NONE
                    run.pinnedToneTarget = null
                    appendLetter(lc, upper)
                    return true
                }
                else -> {}
            }
        }

        // dd -> đ
        if (last != null && lc == 'd' && last.base == 'd') {
            when (last.shape) {
                Shape.NONE -> {
                    last.shape = Shape.STROKE
                    run.pinnedToneTarget = null
                    return true
                }
                Shape.STROKE -> {
                    last.shape = Shape.NONE
                    run.pinnedToneTarget = null
                    appendLetter(lc, upper)
                    return true
                }
                else -> {}
            }
        }

        // w -> breve (a), horn (o/u), or ư when it stands alone / follows a consonant
        if (lc == 'w') {
            if (last != null && last.base == 'u' && last.shape == Shape.HORN && last.syntheticHorn) {
                // "ww" should give a literal w, not "uw"
                run.units.removeAt(run.units.lastIndex)
                if (run.units.isEmpty()) elements.removeAt(elements.lastIndex)
                appendLetter(lc, upper)
                return true
            }
            if (last != null && last.base in "aou") {
                val target = if (last.base == 'a') Shape.BREVE else Shape.HORN
                if (last.shape == target) {
                    last.shape = Shape.NONE
                    run.pinnedToneTarget = null
                    appendLetter(lc, upper)
                } else {
                    last.shape = target
                    run.pinnedToneTarget = null
                    promoteUoHorns(run)
                }
                return true
            }
            appendLetter('u', upper, Shape.HORN, synthetic = true)
            return true
        }

        // z -> remove diacritics
        if (lc == 'z') {
            if (run != null && run.tone != Tone.NONE) {
                run.tone = Tone.NONE
                run.pinnedToneTarget = null
                return true
            }
            if (run != null) {
                val shaped = run.units.lastOrNull { it.shape != Shape.NONE }
                if (shaped != null) {
                    shaped.shape = Shape.NONE
                    run.pinnedToneTarget = null
                    return true
                }
            }
            appendLetter(lc, upper)
            return true
        }

        // s f r x j -> tones (only when the current syllable already has a vowel)
        if (lc in "sfrxj") {
            if (run == null || run.units.none { it.base in VOWELS }) {
                appendLetter(lc, upper)
                return true
            }
            val tone = when (lc) {
                's' -> Tone.ACUTE
                'f' -> Tone.GRAVE
                'r' -> Tone.HOOK
                'x' -> Tone.TILDE
                else -> Tone.DOT
            }
            if (run.tone == tone) {
                run.tone = Tone.NONE
                run.pinnedToneTarget = null
                appendLetter(lc, upper)
            } else {
                run.tone = tone
                run.pinnedToneTarget = null
            }
            return true
        }

        appendLetter(lc, upper)
        return true
    }

    // ---- VNI ----

    private fun applyVniKey(codePoint: Int): Boolean {
        if (codePoint !in '0'.code..'9'.code) return false
        val run = currentRun ?: return false
        return when (codePoint.toChar()) {
            '0' -> applyVniRemove(run)
            in '1'..'5' -> applyVniTone(run, codePoint.toChar())
            else -> applyVniShape(run, codePoint.toChar())
        }
    }

    private fun applyVniTone(run: Run, c: Char): Boolean {
        // A tone digit with no vowel in the syllable must not be swallowed.
        if (run.units.none { it.base in VOWELS }) return false
        val tone = when (c) {
            '1' -> Tone.ACUTE
            '2' -> Tone.GRAVE
            '3' -> Tone.HOOK
            '4' -> Tone.TILDE
            else -> Tone.DOT
        }
        if (run.tone == tone) {
            run.tone = Tone.NONE
            run.pinnedToneTarget = null
            appendLiteral(c.toString())
        } else {
            run.tone = tone
            run.pinnedToneTarget = null
        }
        return true
    }

    private fun applyVniShape(run: Run, c: Char): Boolean {
        val shape = when (c) {
            '6' -> Shape.CIRCUMFLEX
            '7' -> Shape.HORN
            '8' -> Shape.BREVE
            else -> Shape.STROKE
        }
        val validBases = when (c) {
            '6' -> "aeo"
            '7' -> "ou"
            '8' -> "a"
            else -> "d"
        }
        val units = run.units
        if (units.isEmpty()) return false

        // VNI marks may be typed anywhere in the word (viet65, vie65t, duo9ng2),
        // so search the current syllable instead of only looking at the last letter.
        // Do not horn the glide u of a leading "qu".
        val glideUIndex = if (c == '7' && units.size >= 2 && units[0].base == 'q' && units[1].base == 'u') 1 else -1

        var targetIndex = -1
        for (i in units.indices.reversed()) {
            if (i == glideUIndex) continue
            val unit = units[i]
            if (unit.base !in validBases) continue
            if (unit.shape != shape || (shape == Shape.HORN && unit.base == 'u' && unit.autoHorn)) {
                targetIndex = i
                break
            }
        }
        if (targetIndex == -1) {
            // All eligible letters already carry this shape: repeating the digit
            // reverts the rightmost one and inserts the digit literally.
            for (i in units.indices.reversed()) {
                if (i == glideUIndex) continue
                if (units[i].base in validBases) {
                    targetIndex = i
                    break
                }
            }
        }
        if (targetIndex == -1) return false

        val target = units[targetIndex]
        if (target.shape == shape && !(shape == Shape.HORN && target.base == 'u' && target.autoHorn)) {
            target.shape = Shape.NONE
            run.pinnedToneTarget = null
            appendLiteral(c.toString())
        } else {
            target.shape = shape
            if (shape == Shape.HORN && target.base == 'u') target.autoHorn = false
            run.pinnedToneTarget = null
            promoteUoHorns(run)
        }
        return true
    }

    private fun applyVniRemove(run: Run): Boolean {
        if (run.tone != Tone.NONE) {
            run.tone = Tone.NONE
            run.pinnedToneTarget = null
            return true
        }
        val shaped = run.units.lastOrNull { it.shape != Shape.NONE } ?: return false
        shaped.shape = Shape.NONE
        run.pinnedToneTarget = null
        return true
    }

    // ---- shared ----

    private val currentRun: Run?
        get() = elements.lastOrNull() as? Run

    private fun appendLetter(
        base: Char,
        upper: Boolean,
        shape: Shape = Shape.NONE,
        synthetic: Boolean = false
    ) {
        val unit = Unit(base, shape, upper, synthetic)
        val run = currentRun
        if (run == null) {
            val newRun = Run()
            newRun.units.add(unit)
            elements.add(newRun)
        } else {
            run.units.add(unit)
            run.pinnedToneTarget = null
            promoteUoHorns(run)
        }
    }

    /**
     * "uơ" followed by another letter is spelled "ươ" (e.g. duowng / duong7 -> dương),
     * while a final "uơ" stays as in thuở. Do not touch the glide u of "qu".
     * Store the horn on the u once the syllable grows, so deleting trailing
     * characters later does not revert ư back to u.
     */
    private fun promoteUoHorns(run: Run) {
        val glideUIndex = if (run.units.size >= 2 && run.units[0].base == 'q' && run.units[1].base == 'u') 1 else -1
        for (i in 0 until run.units.size - 2) {
            if (i == glideUIndex) continue
            val u = run.units[i]
            val o = run.units[i + 1]
            if (u.base == 'u' && u.shape == Shape.NONE && o.base == 'o' && o.shape == Shape.HORN) {
                u.shape = Shape.HORN
                u.autoHorn = true
            }
        }
    }

    private fun renderRun(run: Run, sb: StringBuilder) {
        val target = toneTargetUnit(run)
        for (i in run.units.indices) {
            val unit = run.units[i]
            val tone = if (unit === target) run.tone else Tone.NONE
            sb.append(renderUnit(unit, unit.shape, tone))
        }
    }

    private fun renderUnit(unit: Unit, shape: Shape, tone: Tone): String {
        if (unit.base == 'd' && shape == Shape.STROKE) {
            return if (unit.upper) "Đ" else "đ"
        }
        val sb = StringBuilder(3)
        sb.append(unit.base)
        when (shape) {
            Shape.CIRCUMFLEX -> sb.append(COMBINING_CIRCUMFLEX)
            Shape.BREVE -> sb.append(COMBINING_BREVE)
            Shape.HORN -> sb.append(COMBINING_HORN)
            Shape.NONE, Shape.STROKE -> {}
        }
        when (tone) {
            Tone.ACUTE -> sb.append(COMBINING_ACUTE)
            Tone.GRAVE -> sb.append(COMBINING_GRAVE)
            Tone.HOOK -> sb.append(COMBINING_HOOK_ABOVE)
            Tone.TILDE -> sb.append(COMBINING_TILDE)
            Tone.DOT -> sb.append(COMBINING_DOT_BELOW)
            Tone.NONE -> {}
        }
        val composed = Normalizer.normalize(sb.toString(), Normalizer.Form.NFC)
        return if (unit.upper) composed.map { it.uppercaseChar() }.joinToString("") else composed
    }

    private fun toneTargetUnit(run: Run): Unit? {
        val pinned = run.pinnedToneTarget
        if (pinned != null) {
            if (run.units.any { it === pinned }) return pinned
        }
        val index = toneTargetIndex(run)
        return if (index >= 0) run.units[index] else null
    }

    private fun toneTargetIndex(run: Run): Int {
        val units = run.units
        val vowels = units.indices.filter { units[it].base in VOWELS }
        if (vowels.isEmpty()) return -1

        // exclude the glide vowel of a leading 'qu' or 'gi'
        var nucleus = vowels
        if (units.size >= 3 && vowels.first() == 1) {
            val prefix = "${units[0].base}${units[1].base}"
            if (prefix == "qu" || prefix == "gi") nucleus = vowels.drop(1)
        }
        if (nucleus.isEmpty()) nucleus = vowels

        val shaped = nucleus.filter { units[it].shape != Shape.NONE }
        if (shaped.isNotEmpty()) return shaped.last()

        val lastVowel = nucleus.last()
        val hasCoda = (lastVowel + 1 until units.size).any { units[it].base !in VOWELS }
        if (hasCoda) return lastVowel

        if (nucleus.size >= 2) {
            if (toneStyle == VietnameseToneStyle.MODERN) {
                val pair = "${units[nucleus[nucleus.size - 2]].base}${units[nucleus.last()].base}"
                if (pair == "oa" || pair == "oe" || pair == "uy") return nucleus.last()
            }
            return nucleus[nucleus.size - 2]
        }
        return nucleus[0]
    }

    companion object {
        private const val VOWELS = "aeiouy"

        private const val COMBINING_CIRCUMFLEX = '\u0302'
        private const val COMBINING_BREVE = '\u0306'
        private const val COMBINING_HORN = '\u031B'
        private const val COMBINING_ACUTE = '\u0301'
        private const val COMBINING_GRAVE = '\u0300'
        private const val COMBINING_HOOK_ABOVE = '\u0309'
        private const val COMBINING_TILDE = '\u0303'
        private const val COMBINING_DOT_BELOW = '\u0323'
    }
}
