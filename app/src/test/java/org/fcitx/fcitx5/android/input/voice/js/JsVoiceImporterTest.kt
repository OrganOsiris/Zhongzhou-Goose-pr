/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 导入识别的分支覆盖：**故意写坏**的样例脚本 + 真实的内置脚本。
 *
 * 用真实 QuickJS 跑而不是 mock：导入的价值就在于「脚本真的能在这个宿主里跑起来」，
 * 换成 mock 之后测的是 mock 的假设。
 */
class JsVoiceImporterTest {

    private val scriptDir = File("src/main/assets/bundled/js-voice")

    private fun inspect(script: String, builtInIds: Set<String> = setOf("js:qwen-asr", "js:doubao-asr", "js:tencent-asr"), imported: Set<String> = emptySet()) =
        runBlocking { JsVoiceImporter.inspect(script, "zh-CN", builtInIds, imported) }

    private val validScript = """
        foxy.plugin.register({
          id: "demo-asr",
          name: "Demo ASR",
          version: "1.0",
          hosts: ["example.com"],
          features: [{ type: "voice.asr", id: "asr", label: "ASR", sampleRate: 16000 }],
          configure: function (ui, locale) {
            ui.text("endpoint", "Endpoint", "wss://example.com/asr");
            ui.secret("apiKey", "API key");
          },
          start: function (ctx) { return "handle"; },
          audio: function (ctx) {},
          stop: function (ctx) {}
        });
    """.trimIndent()

    @Test(timeout = 10000)
    fun anUnregisteredTopLevelPromiseDoesNotHangInspection() {
        // quickjs-kt returns this Promise as a value; it still has no registered plugin.
        assertEquals(JsVoiceImportResult.Failure.Reason.NO_PLUGIN,
            failureReason(inspect("new Promise(function () {});")))
    }

    @Test(timeout = 10000)
    fun rejectsAllocationBeyondTheEngineHeapBudget() {
        assertEquals(JsVoiceImportResult.Failure.Reason.LOAD_FAILED,
            failureReason(inspect("globalThis.buffer = new ArrayBuffer(64 * 1024 * 1024);")))
    }

    @Test(timeout = 10000)
    fun rejectsAnInfiniteTopLevelLoop() {
        assertEquals(JsVoiceImportResult.Failure.Reason.LOAD_FAILED, failureReason(inspect("while (true) {}")))
    }

    @Test fun importsDocumentedLocalCounter() {
        val result = inspect("""
            foxy.plugin.register({ id: "local-sync-demo", name: "本地同步示例", version: "1" });
            foxy.clipboardSync.register({
              id: "counter",
              label: "统计本地文本变化次数",
              permissions: ["clipboard.read"],
              onLocalEntry(entry) {
                if (entry.type === "text") {
                  const count = foxy.storage.get("count") || 0;
                  foxy.storage.set("count", count + 1);
                }
              }
            });
        """.trimIndent()) as JsVoiceImportResult.Success
        assertEquals(setOf("clipboard.read"), result.meta.clipboardSync.single().permissions)
    }

    @Test fun importsFoxySyncWithoutSettingsOrLifecycleHooks() {
        val script = """
            foxy.plugin.register({id:"sync-only", name:"Sync"});
            foxy.clipboardSync.register({id:"mirror", onLocalEntry:function(entry){}});
        """.trimIndent()
        val result = inspect(script) as JsVoiceImportResult.Success
        val sync = result.meta.clipboardSync.single()
        assertEquals("mirror", sync.label)
        assertEquals(setOf("clipboard.read", "clipboard.write"), sync.permissions)
        assertEquals(setOf("onLocalEntry"), sync.callbacks)
        assertEquals(0, result.fieldCount)
    }

    @Test
    fun acceptsWellFormedPlugin() {
        val result = inspect(validScript)
        assertTrue(result is JsVoiceImportResult.Success)
        result as JsVoiceImportResult.Success
        assertEquals("js:demo-asr", result.meta.providerId)
        assertEquals("Demo ASR", result.meta.displayName)
        assertEquals(listOf("example.com"), result.meta.hosts)
        assertEquals(16000, result.meta.sampleRate)
        assertEquals(2, result.fieldCount)
        assertTrue(!result.replacesExisting)
    }

    @Test
    fun importsClipboardSyncDeclarationOnlyAfterValidatingConfigureKeys() {
        fun syncScript(endpointKey: String) = validScript + "\n" + """
            foxy.clipboardSync.register({
              id: "default",
              label: "Clipboard sync",
              permissions: ["clipboard.read"],
              endpointSettings: [{ key: "$endpointKey", activeWhen: { key: "endpoint", value: "wss://example.com/asr" } }],
              onStart: function () {},
              onLocalEntry: function () {},
              onTick: function () {},
              onRemoteDeleted: function () {},
              onStop: function () {}
            });
        """.trimIndent()
        val imported = inspect(syncScript("endpoint"))
        val result = imported as? JsVoiceImportResult.Success
            ?: error("Expected import success, got $imported")
        assertEquals("default", result.meta.clipboardSync.single().id)
        assertEquals(setOf("endpoint", "apiKey"), result.meta.clipboardSyncSettings)
        assertEquals(
            JsVoiceImportResult.Failure.Reason.INVALID_SYNC_DECLARATION,
            failureReason(inspect(syncScript("missing"))),
        )
    }

    @Test
    fun importsSyncOnlyPluginAndRetainsSafeDefaultSettingsForEndpointConsent() {
        val script = """
            foxy.plugin.register({
              id: "static-sync",
              name: "Static clipboard sync",
              configure: function (ui) {
                ui.switch("enabled", "Enabled", true);
                ui.text("endpoint", "Endpoint", "wss://sync.example/socket", {
                  defaultWhen:{key:"enabled", values:{"false":"https://disabled.example/"}}
                });
                ui.secret("password", "Password");
              }
            });
            foxy.clipboardSync.register({
              id: "provider", label: "Provider", permissions: ["network.request"],
              endpointSettings: [{key:"endpoint", activeWhen:{key:"enabled", value:"true"}}],
              onStart:function(){}, onStop:function(){}, onTick:function(){}
            });
        """.trimIndent()
        val result = inspect(script) as? JsVoiceImportResult.Success
            ?: error("Expected sync-only import to succeed")

        assertEquals("static-sync", result.meta.id)
        val fields = JsVoiceFields.parseArray(requireNotNull(result.meta.clipboardSyncDefaults))
        assertEquals(mapOf("enabled" to "true", "endpoint" to "wss://sync.example/socket"),
            JsVoiceFields.currentValues(fields, emptyMap()))
        assertEquals("https://disabled.example/",
            JsVoiceFields.currentValues(fields, mapOf("enabled" to "false"))["endpoint"])
        assertTrue(fields.none { it.key == "password" })

        val record = JsVoicePluginRecord(result.meta, "static-sync.js", 1L, scriptDigest = "a".repeat(64))
        val restored = requireNotNull(JsVoicePluginRecord.decode(record.encode()))
        assertEquals(result.meta.clipboardSyncDefaults, restored.meta.clipboardSyncDefaults)
    }

    @Test
    fun flagsReplacementWhenSameIdAlreadyImported() {
        val result = inspect(validScript, imported = setOf("demo-asr"))
        assertTrue((result as JsVoiceImportResult.Success).replacesExisting)
    }

    @Test
    fun rejectsScriptWithoutRegistration() {
        val result = inspect("var x = 1;")
        assertEquals(JsVoiceImportResult.Failure.Reason.NO_PLUGIN, failureReason(result))
    }

    @Test
    fun rejectsScriptThatIsNotVoiceAsr() {
        val result = inspect(
            """
            foxy.plugin.register({
              id: "demo-text",
              hosts: ["example.com"],
              features: [{ type: "text.transform", id: "x", label: "X" }],
              configure: function (ui) {}
            });
            """.trimIndent()
        )
        assertEquals(JsVoiceImportResult.Failure.Reason.NO_VOICE_FEATURE, failureReason(result))
    }

    @Test
    fun rejectsSyntaxError() {
        val result = inspect("foxy.plugin.register({ id: ")
        assertEquals(JsVoiceImportResult.Failure.Reason.LOAD_FAILED, failureReason(result))
    }

    @Test
    fun rejectsOversizedScriptBeforeEvaluating() {
        val oversized = "// " + "x".repeat(JsVoicePluginMeta.MAX_SCRIPT_BYTES + 16)
        val result = inspect(oversized)
        assertEquals(JsVoiceImportResult.Failure.Reason.TOO_LARGE, failureReason(result))
    }

    @Test
    fun rejectsIdReservedByBuiltIn() {
        val result = inspect(validScript.replace("demo-asr", "qwen-asr"))
        assertEquals(JsVoiceImportResult.Failure.Reason.RESERVED_ID, failureReason(result))
    }

    @Test
    fun rejectsMalformedId() {
        val result = inspect(validScript.replace("demo-asr", "demo asr"))
        assertEquals(JsVoiceImportResult.Failure.Reason.INVALID_ID, failureReason(result))
    }

    @Test
    fun rejectsScriptWithoutHosts() {
        val result = inspect(validScript.replace("hosts: [\"example.com\"],", "hosts: [],"))
        assertEquals(JsVoiceImportResult.Failure.Reason.NO_HOSTS, failureReason(result))
    }

    @Test
    fun builtInQwenScriptIsImportable() {
        val script = File(scriptDir, "qwen-asr.js").readText()
        val result = inspect(script, builtInIds = emptySet())
        assertTrue(result is JsVoiceImportResult.Success)
        result as JsVoiceImportResult.Success
        assertEquals("js:qwen-asr", result.meta.providerId)
        assertEquals(3, result.meta.hosts.size)
        assertTrue(result.fieldCount > 0)
    }

    @Test
    fun builtInDoubaoScriptIsImportable() {
        val script = File(scriptDir, "doubao-asr.js").readText()
        val result = inspect(script, builtInIds = emptySet())
        assertTrue(result is JsVoiceImportResult.Success)
        result as JsVoiceImportResult.Success
        assertEquals("js:doubao-asr", result.meta.providerId)
        assertEquals(listOf("openspeech.bytedance.com"), result.meta.hosts)
    }

    @Test
    fun builtInTencentScriptIsDescribedWithoutAttemptingToSignOrConnect() {
        val script = File(scriptDir, "tencent-asr.js").readText()
        val result = inspect(script, builtInIds = emptySet())
        assertTrue(result is JsVoiceImportResult.Success)
        result as JsVoiceImportResult.Success
        assertEquals("js:tencent-asr", result.meta.providerId)
        assertEquals(listOf("asr.cloud.tencent.com"), result.meta.hosts)
        assertEquals(16, result.fieldCount)
        assertEquals(JsVoiceImportResult.Failure.Reason.RESERVED_ID, failureReason(inspect(script)))
    }

    private fun target(script: String, spec: JsVoiceProviders.Spec) = runBlocking {
        JsVoiceImporter.inspect(script, "zh-CN", setOf(spec.id),
            targetPluginId = spec.id, targetSpec = spec)
    }

    private fun targetSpec(
        id: String,
        hasVoice: Boolean,
        apps: List<JsPluginApp> = emptyList(),
        builtIn: Boolean = true,
        overridesBuiltIn: Boolean = false,
    ) =
        JsVoiceProviders.Spec(id, "Target", "999.0", emptySet(), 16000,
            JsVoiceProviders.Source.Asset("unused.js"), builtIn, "unused.js", hasVoice, apps,
            overridesBuiltIn)

    @Test
    fun explicitTargetAcceptsTheRealBundledAssistantWithoutVersionGate() {
        val script = File("src/main/assets/bundled/js-apps/llm-assistant.js").readText()
        val spec = targetSpec("js:llm-assistant", false,
            listOf(JsPluginApp("llm_assistant", "AI", emptySet())))
        val result = target(script, spec) as JsVoiceImportResult.Success
        assertTrue(result.replacesExisting)
        assertEquals("llm-assistant", result.meta.id)
        assertEquals(JsVoiceImportResult.Failure.Reason.RESERVED_ID,
            failureReason(inspect(script, setOf(spec.id))))
    }

    @Test
    fun explicitTargetRejectsAnotherPluginAndLostVoiceOrAppEntrypoints() {
        val assistant = targetSpec("js:llm-assistant", false,
            listOf(JsPluginApp("llm_assistant", "AI", emptySet())))
        assertEquals(JsVoiceImportResult.Failure.Reason.TARGET_MISMATCH,
            failureReason(target(validScript, assistant)))
        assertEquals(JsVoiceImportResult.Failure.Reason.INCOMPATIBLE_TARGET,
            failureReason(target(validScript.replace("demo-asr", "llm-assistant"), assistant)))

        val voice = targetSpec("js:demo-asr", true)
        val appOnly = """
            foxy.plugin.register({id:'demo-asr', hosts:[], features:[]});
            foxy.app.register({id:'different',permissions:[],onOpen:function(){return {close:true};}});
        """.trimIndent()
        assertEquals(JsVoiceImportResult.Failure.Reason.INCOMPATIBLE_TARGET,
            failureReason(target(appOnly, voice)))
        assertEquals(JsVoiceImportResult.Failure.Reason.INCOMPATIBLE_TARGET,
            failureReason(target(appOnly.replace("demo-asr", "llm-assistant"), assistant)))
        assertEquals(JsVoiceImportResult.Failure.Reason.NO_HOSTS,
            failureReason(target(validScript.replace("hosts: [\"example.com\"],", "hosts: [],"), voice)))
        val hybridWithoutHosts = validScript.replace("hosts: [\"example.com\"],", "hosts: [],") +
            "\nfoxy.app.register({id:'tool',permissions:[],onOpen:function(){return {close:true};}});"
        assertEquals(JsVoiceImportResult.Failure.Reason.NO_HOSTS,
            failureReason(target(hybridWithoutHosts, voice)))
    }

    @Test
    fun importedPluginUpgradeMayChangeItsCapabilitiesWhileBundledOverrideMayNot() {
        val importedVoice = targetSpec("js:demo-asr", true, builtIn = false)
        val appOnly = """
            foxy.plugin.register({id:'demo-asr', hosts:[], features:[]});
            foxy.app.register({id:'tool',permissions:[],onOpen:function(){return {close:true};}});
        """.trimIndent()
        assertEquals(
            JsVoiceImportResult.Failure.Reason.INCOMPATIBLE_TARGET,
            failureReason(target(appOnly, importedVoice)),
        )

        val importedApp = targetSpec(
            "js:demo-asr",
            hasVoice = false,
            apps = listOf(JsPluginApp("old-tool", "Old", emptySet())),
            builtIn = false,
        )
        assertTrue(target(appOnly, importedApp) is JsVoiceImportResult.Success)

        val overriddenBundled = targetSpec(
            id = "js:llm-assistant",
            hasVoice = false,
            apps = listOf(JsPluginApp("llm_assistant", "AI", emptySet())),
            builtIn = false,
            overridesBuiltIn = true,
        )
        assertEquals(
            JsVoiceImportResult.Failure.Reason.INCOMPATIBLE_TARGET,
            failureReason(target(appOnly.replace("demo-asr", "llm-assistant"), overriddenBundled)),
        )
    }

    private fun failureReason(result: JsVoiceImportResult): JsVoiceImportResult.Failure.Reason {
        assertTrue("expected failure, got " + result, result is JsVoiceImportResult.Failure)
        return (result as JsVoiceImportResult.Failure).reason
    }

    @Test fun settingsOnlyPluginMustActuallyDeclareAField() {
        val result = inspect("""foxy.plugin.register({id:"config-only",name:"Config",version:"1",
            configure(ui) { ui.text("name", "Name", ""); }});""")
        assertEquals(1, (result as JsVoiceImportResult.Success).fieldCount)
    }
}
