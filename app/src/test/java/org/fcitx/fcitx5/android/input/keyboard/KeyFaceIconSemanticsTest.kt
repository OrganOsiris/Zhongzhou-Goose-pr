package org.fcitx.fcitx5.android.input.keyboard

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.Key
import org.fcitx.fcitx5.android.ui.main.settings.behavior.utils.LayoutJsonUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyFaceIconSemanticsTest {
    private fun tap(code: String) = MacroAction(listOf(MacroStep.Tap(listOf(KeyRef.Fcitx(code)))))

    @Test fun numericIconsFollowLiteralMacroKeyNamesButKeepNumPadSymAliases() {
        fun parseKey(json: String): KeyDef = requireNotNull(LayoutJsonUtils.createKeyDef(
            requireNotNull(LayoutJsonUtils.parseKeyJson(Json.parseToJsonElement(json).jsonObject))))
        fun checkTap(label: String, code: String, sym: Int, slot: String?) {
            val macro = parseKey("""{"type":"MacroKey","label":"$label","tap":{"macro":[{"type":"tap","keys":[{"fcitx":"$code"}]}]}}""") as MacroKey
            assertEquals(code, macro.tap.singleFcitxTapCode())
            assertEquals(code, sym, Key.parse(code).sym)
            assertEquals(code, slot, macro.effectiveIconSlot)
        }
        checkTap("1", "1", '1'.code, "keys.numpad.1")
        checkTap("1", "KP_1", FcitxKeyMapping.FcitxKey_KP_1, "keys.numpad.1")
        checkTap("1", "kp_1", Key.None.sym, null)
        checkTap("/", "KP_Divide", FcitxKeyMapping.FcitxKey_KP_Divide, "keys.numpad.divide")
        checkTap("/", "KP_DIVIDE", Key.None.sym, null)
        val numpad = parseKey("""{"type":"NumPadKey","label":"/","sym":"KP_DIVIDE"}""") as NumPadKey
        assertEquals(FcitxKeyMapping.FcitxKey_KP_Divide, numpad.sym)
        assertEquals("keys.numpad.divide", numpad.effectiveIconSlot)
    }

    @Test fun alphabetPairKeepsTheFullLabelAndOriginalInput() {
        val key = AlphabetKey("W", "\"", displayText = "w E")
        assertEquals("keys.letter.w" to "keys.letter.e", key.effectiveLetterIconPair)
        assertNull(key.effectiveIconSlot)
        assertEquals("w E", (key.appearance as KeyDef.Appearance.AltText).displayText)
        assertEquals(KeyAction.FcitxKeyAction("W"), key.behaviors.filterIsInstance<KeyDef.Behavior.Press>().single().action)
        assertEquals(KeyAction.FcitxKeyAction("\""), key.behaviors.filterIsInstance<KeyDef.Behavior.Swipe>().single().action)
    }

    @Test fun singleLettersRequireTheSameAsciiLetterAsTheInput() {
        assertEquals("keys.letter.w", AlphabetKey("W", "1").effectiveIconSlot)
        assertEquals("keys.letter.w", AlphabetKey("W", "1", displayText = "w").effectiveIconSlot)
        assertNull(AlphabetKey("W", "1", displayText = "E").effectiveIconSlot)
        assertNull(AlphabetKey("K", "1", displayText = "K").effectiveIconSlot)
        assertNull(MacroKey(label = "W", tap = tap("E")).effectiveIconSlot)
    }

    @Test fun onlyTwoSeparatedAsciiLettersQualifyInOrder() {
        listOf("WE", "W/E", "W  E", "W\tE", "W\nE", " W E", "W E ", "W E R", "W 2", "W Ｅ", "E W").forEach { label ->
            val alphabet = AlphabetKey("W", "1", displayText = label)
            val macro = MacroKey(label = "W", displayText = label, tap = tap("W"))
            for (key in listOf(alphabet, macro)) {
                assertNull(label, key.effectiveLetterIconPair)
                assertNull(label, key.effectiveIconSlot)
            }
        }
    }

    @Test fun macroPairUsesTheVisibleLabelWithoutChangingItsActions() {
        val press = tap("x")
        val copy = MacroAction(listOf(MacroStep.Edit("copy")))
        val key = MacroKey(label = "X", displayText = "X C", tap = press, swipeUpLabel = "复制", swipeUp = copy)
        val expected = "keys.letter.x" to "keys.letter.c"
        assertEquals(expected, key.effectiveLetterIconPair)
        assertNull(key.effectiveIconSlot)
        assertEquals(press, key.behaviors.filterIsInstance<KeyDef.Behavior.Press>().single().action)
        assertEquals(copy, key.behaviors.filterIsInstance<KeyDef.Behavior.Swipe>().single().upMacro)
        assertEquals(expected, MacroKey(label = "X C", tap = press).effectiveLetterIconPair)
    }

    @Test fun shortcutTextAndroidAndMultistepMacrosAreNotLetterPairs() {
        val letter = KeyRef.Fcitx("X")
        val other = KeyRef.Fcitx("C")
        val single = MacroStep.Tap(listOf(letter))
        listOf(
            listOf(MacroStep.Shortcut(listOf(KeyRef.Fcitx("Control_L")), letter)),
            listOf(MacroStep.Text("X")), listOf(MacroStep.Tap(listOf(KeyRef.Android(52)))),
            listOf(MacroStep.Tap(listOf(letter, other))), listOf(single, single),
            listOf(MacroStep.Down(listOf(letter)), MacroStep.Up(listOf(letter)))
        ).forEach { steps ->
            val key = MacroKey(label = "X C", tap = MacroAction(steps))
            assertNull(steps.toString(), key.effectiveIconSlot)
            assertNull(steps.toString(), key.effectiveLetterIconPair)
        }
    }

    @Test fun explicitSlotTakesPrecedenceEvenWhenTheThemeDoesNotHaveIt() {
        val expected = "keys.letter.b" to "keys.letter.n"
        val keys = listOf(AlphabetKey("B", "1", "B N"), MacroKey(label = "B N", tap = tap("B")))
        keys.forEach { key ->
            key.iconSlotOverride = "keys.custom.bn"
            assertEquals("keys.custom.bn", key.effectiveIconSlot)
            assertNull(key.effectiveLetterIconPair)
            key.iconSlotOverride = null
            assertNull(key.effectiveIconSlot)
            assertEquals(expected, key.effectiveLetterIconPair)
        }
    }
}
