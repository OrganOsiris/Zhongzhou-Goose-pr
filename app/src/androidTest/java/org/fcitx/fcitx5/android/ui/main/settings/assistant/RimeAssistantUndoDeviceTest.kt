/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.RimeAssistantFiles
import org.fcitx.fcitx5.android.input.voice.js.JsVoiceSettingsStore
import org.fcitx.fcitx5.android.ui.main.settings.assistant.rime.RimeAssistantActivity
import org.fcitx.fcitx5.android.ui.main.settings.assistant.rime.RimeAssistantWorkspace
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Uses the Activity's real save/undo closures; only the model reply is supplied locally. */
class RimeAssistantUndoDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private data class Session(
        val page: RimeAssistantActivity,
        val panel: AssistantPanel,
        val workspace: RimeAssistantWorkspace,
        val currentTarget: suspend () -> RimeAssistantFiles.Target,
    )

    private class Fixture(val target: RimeAssistantFiles.Target) {
        private val id = UUID.randomUUID().toString()
        val name = "zzg_assistant_device_${id}.yaml"
        val root = File(target.path)
        val file = File(root, name)
        // No schema, patch, include, dictionary or runtime-state keys: deployment cannot select it.
        val content = "zzg_assistant_device_fixture:\n  id: \"$id\"\n  value: native-save-undo-reapply\n"
        val bytes = content.toByteArray(Charsets.UTF_8)
        val sha256 = RimeAssistantFiles.digest(bytes)

        fun verifyIdentity() {
            check(UUID.fromString(id).toString() == id)
            check(name == "zzg_assistant_device_${id}.yaml" && RimeAssistantFiles.allowed(name))
            check(root.isDirectory && root.canonicalPath == target.path) { "The locked Rime directory changed" }
            check(file.canonicalFile == File(root.canonicalFile, name)) { "The UUID fixture path changed" }
            check(file.canonicalFile.parentFile == root.canonicalFile) { "The UUID fixture left the locked root" }
        }

        fun absent() = Files.notExists(file.toPath(), NOFOLLOW_LINKS)

        fun verifyBytes() {
            verifyIdentity()
            check(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) { "UUID fixture is not a regular file: $name" }
            check(file.length() == bytes.size.toLong()) { "UUID fixture was externally changed: $name" }
            check(RimeAssistantFiles.digest(file.readBytes()) == sha256) { "UUID fixture was externally changed: $name" }
        }
    }

    private fun <T> main(block: () -> T): T {
        val task = FutureTask(block)
        check(Handler(Looper.getMainLooper()).post(task)) { "Cannot schedule the Rime assistant UI check" }
        return try {
            task.get(15, TimeUnit.SECONDS)
        } catch (error: TimeoutException) {
            task.cancel(false)
            throw AssertionError("Rime assistant main-thread action exceeded 15 seconds", error)
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        }
    }

    private fun <T> bounded(stage: String, action: suspend () -> T): T = try {
        runBlocking { withTimeout(30_000) { withContext(Dispatchers.Main) { action() } } }
    } catch (error: TimeoutCancellationException) {
        throw AssertionError("$stage exceeded 30 seconds", error)
    }

    private fun await(message: String, timeoutMs: Long = 45_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            if (condition()) return
            SystemClock.sleep(40)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("$message (timeout ${timeoutMs / 1000} seconds)")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(owner: Any, name: String): T =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T

    private fun idle(session: Session): Boolean =
        !field<Boolean>(session.page, "saving") && !field<Boolean>(session.panel, "applying") &&
            !field<Boolean>(session.panel, "busy") && field<Job?>(session.panel, "job")?.isActive != true

    private fun awaitIdle(session: Session, stage: String) {
        try {
            await("$stage did not finish its native transaction", 90_000) { main { idle(session) } }
        } catch (error: AssertionError) {
            val state = main {
                "saving=${field<Boolean>(session.page, "saving")}, busy=${field<Boolean>(session.panel, "busy")}, " +
                    "canUndo=${session.workspace.canUndo()}, status=${field<TextView>(session.panel, "status").text}"
            }
            throw AssertionError("${error.message}; $state", error)
        }
    }

    private fun assertTarget(session: Session, fixture: Fixture) {
        assertEquals("The active Rime target must stay locked throughout the test", fixture.target,
            bounded("Read the unchanged Rime target", session.currentTarget))
        fixture.verifyIdentity()
    }

    private fun visible(view: View): Boolean {
        val bounds = Rect()
        return view.isShown && view.width > 0 && view.height > 0 && view.getGlobalVisibleRect(bounds) &&
            bounds.width() == view.width && bounds.height() == view.height
    }

    private fun click(button: MaterialButton, stage: String) {
        main { button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true) }
        await("$stage control is not enabled and visible") { main { button.isEnabled && visible(button) } }
        main { assertTrue("$stage must use its actual panel control", button.performClick()) }
    }

    private fun views(root: View): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }

    private fun saveScreenEvidence(fixture: Fixture, state: String) {
        instrumentation.waitForIdleSync()
        val folder = File(context.getExternalFilesDir(null), "test-evidence/rime-assistant-undo/" + fixture.name.removeSuffix(".yaml"))
        check(folder.isDirectory || folder.mkdirs()) { "Cannot create the test screenshot directory" }
        val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "Cannot capture the actual Rime assistant screen" }
        try {
            File(folder, "$state.png").outputStream().use { output ->
                check(screen.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)) { "Cannot encode the Rime assistant screen" }
            }
        } finally {
            screen.recycle()
        }
    }

    /** Backs up exactly the five non-secret fields; never requests or changes the saved credential. */
    private fun isolateConnection(): () -> Unit {
        val owner = "configuration-assistants"
        val names = listOf("endpoint", "model", "protocol", "revision", "approved")
        val original = names.associateWith { JsVoiceSettingsStore.value(owner, it) }
        val restore = {
            val preferences = context.getSharedPreferences("js_voice_plugins", android.content.Context.MODE_PRIVATE)
            val editor = preferences.edit()
            names.forEach { name ->
                val key = JsVoiceSettingsStore.valueKey(owner, name)
                val value = original[name]
                if (value == null) editor.remove(key) else editor.putString(key, value)
            }
            check(editor.commit()) { "Cannot persist restored assistant connection metadata" }
            check(names.all { JsVoiceSettingsStore.value(owner, it) == original[it] }) {
                "Assistant connection metadata did not restore"
            }
        }
        try {
            JsVoiceSettingsStore.setValue(owner, "endpoint", "https://offline.invalid/v1")
            JsVoiceSettingsStore.setValue(owner, "model", "offline-device-fixture")
            JsVoiceSettingsStore.setValue(owner, "protocol", "chat")
            JsVoiceSettingsStore.setValue(owner, "revision", UUID.randomUUID().toString())
            AssistantConfigStore.approve(AssistantConfigStore.load())
        } catch (error: Throwable) {
            try { restore() } catch (restoreError: Throwable) { error.addSuppressed(restoreError) }
            throw error
        }
        return restore
    }

    private fun showOfflineProposal(session: Session, snapshot: AssistantSnapshot, proposal: AssistantProposal) = main {
        val gate = field<AssistantRequestGate>(session.panel, "gate")
        val ticket = gate.begin()
        val pendingType = AssistantPanel::class.java.declaredClasses.single { it.simpleName == "Pending" }
        val constructor = pendingType.declaredConstructors.single { it.parameterCount == 4 }.apply { isAccessible = true }
        val pending = constructor.newInstance(snapshot, proposal, ticket, AssistantConfigStore.load())
        AssistantPanel::class.java.getDeclaredMethod("showProposal", pendingType)
            .apply { isAccessible = true }.invoke(session.panel, pending)
    }

    private fun assertSaved(session: Session, fixture: Fixture, original: Map<String, String>): RimeAssistantFiles.UndoRecord {
        assertTarget(session, fixture)
        val record = main {
            assertTrue("A completed native save must supply workspace undo", session.workspace.canUndo())
            assertTrue("The panel must retain the successfully applied proposal", session.panel.hasAppliedProposal())
            requireNotNull(field<RimeAssistantFiles.UndoRecord?>(session.workspace, "lastUndo"))
        }
        assertEquals(fixture.target, record.target)
        assertEquals("Only the UUID fixture may be created", setOf(fixture.name), record.created)
        assertTrue("No existing user configuration may be replaced", record.replaced.isEmpty())
        assertEquals(original + (fixture.name to fixture.sha256), record.expectedAfter)
        bounded("Verify native save receipt and unchanged user configuration") { withContext(Dispatchers.IO) {
            fixture.verifyBytes()
            record.verify(fixture.root)
        } }
        return record
    }

    private fun assertUndone(session: Session, fixture: Fixture, original: Map<String, String>) {
        assertTarget(session, fixture)
        assertTrue("Native undo must remove its created UUID file: ${fixture.name}", fixture.absent())
        assertFalse("Successful native undo must consume its receipt", main { session.workspace.canUndo() })
        bounded("Verify native undo restored the original configuration inventory") { withContext(Dispatchers.IO) {
            val restored = RimeAssistantFiles.capture(fixture.target)
            assertEquals("All allowed YAML names and hashes must equal the complete pre-save inventory", original, restored.expected)
        } }
    }

    /** Fallback deletion always fails the test; it is cleanup, never evidence of a native undo. */
    private fun cleanupFixture(session: Session, fixture: Fixture) {
        awaitIdle(session, "Cleanup waiting for the current save/undo")
        var undoError: Throwable? = null
        if (main { session.workspace.canUndo() }) {
            try {
                assertTarget(session, fixture)
                click(main { field(session.panel, "undoDraft") }, "Cleanup native undo")
                awaitIdle(session, "Cleanup native undo")
                check(fixture.absent() && !main { session.workspace.canUndo() }) {
                    "Cleanup native undo did not consume its receipt and remove ${fixture.name}"
                }
            } catch (error: Throwable) { undoError = error }
        }
        // A timed-out NonCancellable owner transaction must never race with fallback file removal.
        check(main { idle(session) }) { "Native transaction still active; UUID fixture retained: ${fixture.name}" }
        if (fixture.absent()) {
            undoError?.let { throw it }
            return
        }
        try {
            assertTarget(session, fixture)
            fixture.verifyBytes() // Refuse symlinks, moved targets and any external content change.
            Files.delete(fixture.file.toPath())
            check(fixture.absent()) { "Guarded fixture cleanup did not remove ${fixture.name}" }
        } catch (error: Throwable) {
            undoError?.let(error::addSuppressed)
            throw error
        }
        throw AssertionError("Native undo did not remove ${fixture.name}; guarded fallback cleanup was required", undoError)
    }

    @Test(timeout = 600_000)
    fun currentTargetNativeSaveUndoReapplyAndUndoPreserveExistingConfiguration() {
        check(context.packageName.endsWith(".debug")) { "This preserving-data fixture requires the debug application" }
        var page: RimeAssistantActivity? = null
        var session: Session? = null
        var fixture: Fixture? = null
        var applyAttempted = false
        var failure: Throwable? = null
        val restoreConnection = isolateConnection()
        try {
            val opened = instrumentation.startActivitySync(Intent(context, RimeAssistantActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)) as RimeAssistantActivity
            page = opened
            await("The real Rime assistant did not load the current target") {
                main { opened.hasWindowFocus() && field<AssistantPanel?>(opened, "panel")?.isShown == true &&
                    field<RimeAssistantWorkspace?>(opened, "workspace") != null }
            }
            val live = main {
                val workspace = requireNotNull(field<RimeAssistantWorkspace?>(opened, "workspace"))
                val panel = requireNotNull(field<AssistantPanel?>(opened, "panel"))
                assertSame("Use the workspace installed by the real Activity", workspace, field<AssistantWorkspace>(panel, "workspace"))
                Session(opened, panel, workspace, field(workspace, "currentTarget"))
            }
            session = live
            val snapshot = bounded("Capture the actual current Rime workspace") { live.workspace.capture() }
            val target = RimeAssistantFiles.Target(snapshot.context.getValue("profile").jsonPrimitive.content,
                snapshot.context.getValue("canonicalPath").jsonPrimitive.content)
            val demo = Fixture(target)
            fixture = demo
            assertTarget(live, demo)
            assertTrue("The UUID fixture must not pre-exist: ${demo.name}", demo.absent())
            val capturedInventory = snapshot.context.getValue("files").jsonArray.associate { element ->
                val document = element.jsonObject
                document.getValue("path").jsonPrimitive.content to document.getValue("expectedSha256").jsonPrimitive.content
            }
            val original = bounded("Capture the complete pre-save YAML inventory") { withContext(Dispatchers.IO) {
                RimeAssistantFiles.capture(target).expected
            } }
            assertEquals("The proposal must capture the complete current YAML inventory", original, capturedInventory)
            assertFalse("The captured inventory must not contain the UUID fixture", demo.name in original)
            val response = buildJsonObject {
                put("message", "Native undo fixture ${demo.name}")
                put("operations", buildJsonArray { add(buildJsonObject {
                    put("type", "write_file"); put("path", demo.name)
                    put("expectedSha256", JsonNull); put("content", demo.content)
                }) })
            }
            val proposal = requireNotNull(bounded("Validate the offline UUID proposal") { live.workspace.propose(response, snapshot) })
            val canReapply = requireNotNull(proposal.canReapply)
            assertTrue("Review must not create the UUID fixture", demo.absent())
            assertFalse("Review must not issue an undo receipt", main { live.workspace.canUndo() })
            showOfflineProposal(live, snapshot, proposal)
            val apply = main { field<MaterialButton>(live.panel, "apply") }
            val undo = main { field<MaterialButton>(live.panel, "undoDraft") }
            assertTrue("The reviewed snapshot must still match the actual target", bounded("Recheck the initial target") {
                live.workspace.isCurrent(snapshot)
            })
            assertTrue("The UUID fixture must still be absent immediately before save", demo.absent())
            applyAttempted = true
            click(apply, "Footer native save")
            awaitIdle(live, "Footer native save")
            val firstReceipt = assertSaved(live, demo, original)
            saveScreenEvidence(demo, "after-apply")
            assertFalse("A saved proposal cannot be re-applied before undo", bounded("Check saved proposal availability", canReapply))

            click(undo, "Footer native undo")
            awaitIdle(live, "Footer native undo")
            assertUndone(live, demo, original)
            assertTrue("Native undo must restore the exact base for re-apply", bounded("Check the restored proposal base", canReapply))
            await("The last reply did not offer re-apply after native undo") { main {
                field<MaterialButton?>(live.panel, "proposalApply")?.let { it.isShown && it.isEnabled } == true
            } }
            val reapply = main {
                val host = field<ViewGroup>(live.panel, "proposalView")
                val button = requireNotNull(field<MaterialButton?>(live.panel, "proposalApply"))
                assertTrue("Re-apply must belong to the last reviewed reply", button in views(host))
                assertEquals(opened.getString(R.string.assistant_reapply), button.text.toString())
                assertEquals("The footer must not duplicate re-apply", View.GONE, apply.visibility)
                button
            }
            saveScreenEvidence(demo, "reapply-available")
            click(reapply, "Last-reply native re-apply")
            awaitIdle(live, "Last-reply native re-apply")
            val secondReceipt = assertSaved(live, demo, original)
            saveScreenEvidence(demo, "after-reapply")
            assertNotSame("Re-apply must create a fresh native save receipt", firstReceipt, secondReceipt)
            assertFalse("Re-apply must consume the restored base again", bounded("Check re-applied proposal availability", canReapply))
            click(undo, "Final footer native undo")
            awaitIdle(live, "Final footer native undo")
            assertUndone(live, demo, original)
            assertTrue("The reviewed proposal remains bound to its restored base", bounded("Check the final restored base", canReapply))
            saveScreenEvidence(demo, "after-final-undo")
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            var cleanupFailure: Throwable? = null
            fun cleanup(action: () -> Unit) {
                try { action() } catch (error: Throwable) {
                    if (cleanupFailure == null) cleanupFailure = error else cleanupFailure!!.addSuppressed(error)
                }
            }
            cleanup { if (applyAttempted) cleanupFixture(requireNotNull(session), requireNotNull(fixture)) }
            cleanup {
                page?.let { opened ->
                    main {
                        session?.let { check(idle(it)) { "Native transaction is still active; its Activity is retained for recovery" } }
                        if (!opened.isFinishing && !opened.isDestroyed) opened.finish()
                    }
                    await("The test-owned Rime assistant did not close", 30_000) { main { opened.isDestroyed } }
                }
            }
            cleanup(restoreConnection)
            cleanupFailure?.let { error -> failure?.addSuppressed(error) ?: throw error }
        }
    }
}
