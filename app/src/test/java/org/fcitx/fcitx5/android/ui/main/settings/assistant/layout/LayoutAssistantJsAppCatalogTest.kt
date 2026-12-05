/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant.layout

import org.fcitx.fcitx5.android.input.voice.js.JsAppButtonBinding
import org.fcitx.fcitx5.android.input.voice.js.JsPluginApp
import org.fcitx.fcitx5.android.input.voice.js.JsVoiceProviders
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LayoutAssistantJsAppCatalogTest {
    private fun spec() = JsVoiceProviders.Spec("js:tools", "Text tools", "1", emptySet(), 16000,
        JsVoiceProviders.Source.Asset("tools.js"), true, "tools.js", hasVoice = false,
        apps = listOf(JsPluginApp("format", "Format text", emptySet())))

    @Test fun onlyCurrentWellFormedAppPairsWithReadableScriptsBecomeBindable() {
        val tools = spec()
        val voiceOnly = tools.copy(id = "js:voice-only", apps = emptyList(), hasVoice = true)
        val broken = tools.copy(id = "js:broken")
        val blank = tools.copy(id = "js:blank")
        val malformed = tools.copy(id = "not-a-plugin")
        val malformedApp = tools.copy(id = "js:bad-app", apps = listOf(JsPluginApp("bad/app", "Format text", emptySet())))
        val reads = mutableListOf<String>()
        val catalog = LayoutAssistantJsAppCatalog.capture({ listOf(tools, voiceOnly, broken, blank, malformed, malformedApp) }, {
            reads += it.id
            when (it.id) {
                broken.id -> error("Script unavailable")
                blank.id -> " "
                else -> "private source body"
            }
        })
        val action = catalog.actions.single()
        assertEquals("js_app:js:tools/format", action.id)
        assertEquals(JsAppButtonBinding.Target(tools.id, "format"), JsAppButtonBinding.decode(action.id))
        assertEquals(setOf(tools.id, broken.id, blank.id), reads.toSet())
        assertFalse(action.json().toString().contains("private source body"))
        assertFalse(action.json().toString().contains("tools.js"))
        assertTrue(catalog.isCurrent())
    }

    @Test fun equalStableIdsStillCarryDifferentScriptSourceAndPermissionFingerprints() {
        val original = spec()
        fun capture(value: JsVoiceProviders.Spec, script: String = "original") =
            LayoutAssistantJsAppCatalog.capture({ listOf(value) }, { script }).actions.single()
        val baseline = capture(original)
        val changed = listOf(
            capture(original, "different script"),
            capture(original.copy(source = JsVoiceProviders.Source.Asset("other.js"))),
            capture(original.copy(source = JsVoiceProviders.Source.Imported(File("tools.js")), builtIn = false)),
            capture(original.copy(version = "2")),
            capture(original.copy(hosts = setOf("example.com"))),
            capture(original.copy(label = "Renamed tools")),
            capture(original.copy(apps = listOf(original.apps.single().copy(label = "Renamed app")))),
            capture(original.copy(apps = listOf(original.apps.single().copy(permissions = setOf("editor.commit"))))),
        )
        changed.forEach {
            assertEquals(baseline.id, it.id)
            assertNotEquals(baseline.sourceFingerprint, it.sourceFingerprint)
        }
        assertEquals(baseline, capture(original))
    }

    @Test fun capturedCatalogIdentityDetectsRemovalAndSourceSwitchWithoutReadingScriptAgain() {
        val original = spec()
        var specs = listOf(original)
        var reads = 0
        val catalog = LayoutAssistantJsAppCatalog.capture({ specs }, { reads++; "script" })
        assertEquals(1, reads)
        assertTrue(catalog.isCurrent())
        specs = listOf(original.copy(source = JsVoiceProviders.Source.Imported(File("replacement.js"))))
        assertFalse(catalog.isCurrent())
        specs = emptyList()
        assertFalse(catalog.isCurrent())
        assertEquals(1, reads)
    }

    @Test fun duplicateStablePairsCannotAuthorizeAnAmbiguousAppBinding() {
        val original = spec()
        val catalog = LayoutAssistantJsAppCatalog.capture({ listOf(original, original.copy(label = "Duplicate")) }, { "script" })
        assertTrue(catalog.actions.isEmpty())
    }
}
