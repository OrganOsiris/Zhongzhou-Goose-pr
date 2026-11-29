package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MenuItem
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.descendants
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputLayout
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.config.UserConfigFiles
import org.fcitx.fcitx5.android.ui.main.settings.behavior.adapter.KeyboardLayoutAdapter
import org.fcitx.fcitx5.android.ui.main.settings.behavior.data.LayoutDataManager
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorKeyPosition
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.KeyboardCanvasOverlay
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.KeyboardKeyInspector
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LayoutSwipeWorkspaceDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun <T> main(block: () -> T): T = FutureTask(block).also(instrumentation::runOnMainSync).get()

    private fun await(message: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        do {
            if (condition()) return
            SystemClock.sleep(40)
        } while (SystemClock.elapsedRealtime() < end)
        fail(message)
    }

    private fun chooseMenuItem(title: Int) {
        val text = context.getString(title)
        await("Cannot select $text in the editor popup") {
            if (Build.VERSION.SDK_INT >= 29 && main {
                val lists = WindowInspector.getGlobalWindowViews().asSequence().filterIsInstance<ViewGroup>()
                    .flatMap { it.descendants }.filterIsInstance<ListView>().filter { it.isShown }
                for (list in lists) for (index in 0 until list.count) {
                    val item = list.getItemAtPosition(index) as? MenuItem ?: continue
                    if (item.itemId != title || !item.isEnabled) continue
                    val child = list.getChildAt(index - list.firstVisiblePosition) ?: continue
                    return@main list.performItemClick(child, index, list.getItemIdAtPosition(index))
                }
                false
            }) return@await true
            val window = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
            window.packageName == context.packageName && window.findAccessibilityNodeInfosByText(text).any { found ->
                found.text?.toString() == text && generateSequence(found) { it.parent }
                    .takeWhile { it.packageName == context.packageName }
                    .any { it.isEnabled && it.isClickable && it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            }
        }
        instrumentation.waitForIdleSync()
    }

    private fun macro(value: String) = mapOf("macro" to listOf(mapOf("type" to "text", "text" to value)))

    private fun key(label: String) = mutableMapOf<String, Any?>(
        "type" to "MacroKey", "label" to label, "tap" to macro(label),
        "swipeUp" to macro("up-$label"), "swipeDown" to macro("down-$label"),
        "swipeUpLabel" to "Up-$label", "swipeDownLabel" to "Down-$label"
    )

    private fun tapPreview(preview: NestedScrollView, overlay: KeyboardCanvasOverlay, position: EditorKeyPosition) {
        val bounds = RectF(overlay.boundsProvider().single { it.position == position }.rect)
        val visible = Rect()
        assertTrue(overlay.getLocalVisibleRect(visible) && bounds.intersect(RectF(visible)))
        val source = IntArray(2).also(overlay::getLocationOnScreen)
        val origin = IntArray(2).also(preview::getLocationOnScreen)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.centerX() + source[0] - origin[0], bounds.centerY() + source[1] - origin[1], 0)
            try { assertTrue(preview.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
    }

    private fun swipeProperties(page: TextKeyboardLayoutEditorActivity, properties: NestedScrollView, upward: Boolean = true) {
        val area = main { visibleWindowBounds(properties) }
        val horizontal = area.left + minOf(8 * context.resources.displayMetrics.density, area.width() / 4f)
        val start = area.top + area.height() * if (upward) 0.8f else 0.25f
        val end = area.top + area.height() * if (upward) 0.25f else 0.8f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, vertical: Float) = main {
            check(page.hasWindowFocus())
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, horizontal, vertical, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(page.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, start)
        for (step in 1..8) {
            SystemClock.sleep(20)
            send(MotionEvent.ACTION_MOVE, start + (end - start) * step / 8)
        }
        SystemClock.sleep(150)
        send(MotionEvent.ACTION_MOVE, end)
        send(MotionEvent.ACTION_UP, end)
    }

    private fun macroSwipeGroups(inspector: KeyboardKeyInspector, swapped: Boolean): List<MaterialCardView> {
        fun group(heading: Int, hint: Int, event: Int, payload: String): MaterialCardView {
            val field = inspector.descendants.filterIsInstance<TextInputLayout>().single { it.hint == context.getString(hint) }
            assertEquals(payload.replaceFirstChar { it.uppercase() }, field.editText?.text?.toString())
            val card = generateSequence(field.parent as? View) { it.parent as? View }.filterIsInstance<MaterialCardView>().first()
            val labels = card.descendants.filterIsInstance<TextView>().toList()
            assertTrue(labels.any { it.text == context.getString(heading) && ViewCompat.isAccessibilityHeading(it) })
            assertTrue(labels.any { it.text == "text:\"$payload\"" })
            val editLabel = context.getString(R.string.edit)
            val edit = labels.single { it.contentDescription == "${context.getString(event)} · $editLabel" }
            assertEquals(editLabel, edit.text.toString())
            assertTrue(edit.isEnabled && edit.isClickable && edit.hasOnClickListeners())
            return card
        }
        val up = group(R.string.swipe_up, R.string.text_keyboard_layout_swipe_up_label,
            R.string.text_keyboard_layout_macro_swipe_up_event, if (swapped) "down-Alpha" else "up-Alpha")
        val down = group(R.string.swipe_down, R.string.text_keyboard_layout_swipe_down_label,
            R.string.text_keyboard_layout_macro_swipe_down_event, if (swapped) "up-Alpha" else "down-Alpha")
        assertNotSame(up, down)
        return listOf(up, down)
    }

    private fun windowBounds(view: View): Rect {
        val location = IntArray(2).also(view::getLocationInWindow)
        return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    private fun visibleWindowBounds(view: View): Rect {
        val origin = IntArray(2).also(view.rootView::getLocationInWindow)
        return Rect().also { assertTrue(view.getGlobalVisibleRect(it)); it.offset(origin[0], origin[1]) }
    }

    private fun awaitDrawnFrame(page: TextKeyboardLayoutEditorActivity) {
        val frame = CountDownLatch(1)
        main {
            val decor = page.window.decorView
            check(decor.isAttachedToWindow && page.hasWindowFocus())
            decor.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    decor.viewTreeObserver.removeOnPreDrawListener(this)
                    if (Build.VERSION.SDK_INT >= 29 && decor.isHardwareAccelerated) {
                        decor.viewTreeObserver.registerFrameCommitCallback { frame.countDown() }
                    } else {
                        decor.postOnAnimation { decor.postOnAnimation { frame.countDown() } }
                    }
                    return true
                }
            })
            decor.postInvalidateOnAnimation()
        }
        assertTrue("Editor did not submit its requested frame", frame.await(5, TimeUnit.SECONDS))
    }

    private fun assertTextPixels(view: TextView, captured: Bitmap, crop: Rect) {
        val (bounds, mask) = main {
            windowBounds(view) to Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            assertTrue("Text ${view.text} is outside $crop: $bounds", crop.contains(bounds))
            val width = mask.width
            val height = mask.height
            val expected = IntArray(width * height).also { mask.getPixels(it, 0, width, 0, 0, width, height) }
            val actual = IntArray(expected.size).also { captured.getPixels(it, 0, width,
                bounds.left - crop.left, bounds.top - crop.top, width, height) }
            val background = actual.asSequence().groupingBy { it }.eachCount().maxBy { it.value }.key
            val threshold = expected.maxOf { Color.alpha(it) } * 3 / 4
            assertTrue("No reference ink for ${view.text}", threshold > 0)
            fun contrasts(pixel: Int) = maxOf(kotlin.math.abs(Color.red(pixel) - Color.red(background)),
                kotlin.math.abs(Color.green(pixel) - Color.green(background)),
                kotlin.math.abs(Color.blue(pixel) - Color.blue(background))) >= 24
            var marked = 0
            var matched = 0
            for (index in expected.indices) {
                if (Color.alpha(expected[index]) < threshold) continue
                marked++
                val column = index % width
                if (contrasts(actual[index]) || (column > 0 && contrasts(actual[index - 1])) ||
                    (column < width - 1 && contrasts(actual[index + 1])) ||
                    (index >= width && contrasts(actual[index - width])) ||
                    (index + width < actual.size && contrasts(actual[index + width]))) matched++
            }
            assertTrue("PixelCopy did not capture ${view.text} at $bounds: $matched/$marked ink pixels", marked > 0 && matched * 4 >= marked * 3)
        } finally { mask.recycle() }
    }

    private fun captureMacroSwipeGroups(page: TextKeyboardLayoutEditorActivity, inspector: KeyboardKeyInspector,
                                       properties: NestedScrollView, preview: NestedScrollView, profile: String) {
        if (Build.VERSION.SDK_INT < 26) return
        val groups = main { macroSwipeGroups(inspector, swapped = true) }
        val pinned = main { windowBounds(preview) to preview.scrollY }
        fun span(cards: List<MaterialCardView>) = Rect().apply { cards.forEach { union(windowBounds(it)) } }
        fun capture(cards: List<MaterialCardView>, name: String) {
            fun visible() = visibleWindowBounds(properties).contains(span(cards))
            for (attempt in 1..3) {
                main { properties.scrollBy(0, span(cards).centerY() - visibleWindowBounds(properties).centerY()) }
                awaitDrawnFrame(page)
                awaitDrawnFrame(page)
                if (main { visible() }) break
            }
            val (area, texts) = main {
                val area = span(cards)
                assertTrue("Cards not fully in properties viewport: cards=$area viewport=${windowBounds(properties)} scroll=${properties.scrollY}", visible())
                assertEquals(pinned, windowBounds(preview) to preview.scrollY)
                check(page.hasWindowFocus())
                val texts = cards.flatMap { card ->
                    val labels = card.descendants.filterIsInstance<TextView>().toList()
                    listOf(labels.single { ViewCompat.isAccessibilityHeading(it) },
                        labels.single { it.text.toString().startsWith("text:\"") })
                }
                area to texts
            }
            screenshot(page, area, profile, name, texts)
        }
        if (main { span(groups).height() <= visibleWindowBounds(properties).height() }) {
            capture(groups, "macro-swipe-groups.png")
        } else {
            capture(listOf(groups.first()), "macro-swipe-up.png")
            capture(listOf(groups.last()), "macro-swipe-down.png")
        }
    }

    private fun screenshot(page: TextKeyboardLayoutEditorActivity, area: Rect, profile: String, name: String = "editor-scrolled.png",
                           verifyTexts: List<TextView> = emptyList()) {
        if (Build.VERSION.SDK_INT < 26) return
        val crop = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
        try {
            val done = CountDownLatch(1)
            val result = AtomicInteger(-1)
            PixelCopy.request(page.window, Rect(area), crop, { result.set(it); done.countDown() }, Handler(Looper.getMainLooper()))
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(PixelCopy.SUCCESS, result.get())
            verifyTexts.forEach { assertTextPixels(it, crop, area) }
            val directory = File(requireNotNull(context.getExternalFilesDir(null)), "test-evidence/layout-swipe-workspace/$profile")
            check(directory.isDirectory || directory.mkdirs())
            val image = File(directory, name)
            check(image.createNewFile())
            image.outputStream().use { check(crop.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { crop.recycle() }
    }

    @Test fun swapMenusAndPinnedPreviewStayInTheUnsavedFixture() {
        check(BuildConfig.DEBUG && context.packageName.endsWith(".debug"))
        val profile = "swipe-workspace-${UUID.randomUUID()}"
        val preference = AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile
        val previous = preference.getValue()
        check(previous != profile && UserConfigFiles.normalizeTextKeyboardLayoutProfile(profile) == profile)
        val file = requireNotNull(UserConfigFiles.textKeyboardLayoutJson(profile))
        val document = LayoutDataManager(context).apply {
            entries["rime"] = mutableListOf(mutableListOf(key("Alpha"), key("Beta")), mutableListOf(key("Gamma")))
        }.exportCurrentJsonCompact().toByteArray()
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        check(file.createNewFile())
        var opened: TextKeyboardLayoutEditorActivity? = null
        try {
            file.writeBytes(document)
            val page = instrumentation.startActivitySync(Intent(context, TextKeyboardLayoutEditorActivity::class.java)
                .putExtra(TextKeyboardLayoutEditorActivity.EXTRA_INITIAL_PROFILE, profile)
                .putExtra(TextKeyboardLayoutEditorActivity.EXTRA_INITIAL_LAYOUT, "rime")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)) as TextKeyboardLayoutEditorActivity
            opened = page
            val root = page.window.decorView as ViewGroup
            val preview = main { page.findViewById<NestedScrollView>(R.id.layout_editor_preview_scroll) }
            val properties = main { page.findViewById<NestedScrollView>(R.id.layout_editor_properties_scroll) }
            val overlay = main { root.descendants.filterIsInstance<KeyboardCanvasOverlay>().single() }
            val inspector = main { root.descendants.filterIsInstance<KeyboardKeyInspector>().single() }
            fun draft() = (page.javaClass.getDeclaredField("dataManager").apply { isAccessible = true }.get(page) as LayoutDataManager)
                .entries.getValue("rime")
            fun checkKey(label: String, at: Int, swapped: Boolean, row: Int = 0) {
                val item = draft()[row][at]
                val up = if (swapped) "down" else "up"
                val down = if (swapped) "up" else "down"
                assertEquals(macro("$up-$label"), item["swipeUp"])
                assertEquals(macro("$down-$label"), item["swipeDown"])
                assertEquals("${up.replaceFirstChar { it.uppercase() }}-$label", item["swipeUpLabel"])
                assertEquals("${down.replaceFirstChar { it.uppercase() }}-$label", item["swipeDownLabel"])
                assertEquals(macro(label), item["tap"])
            }
            fun upLabel() = inspector.descendants.filterIsInstance<TextInputLayout>().firstOrNull {
                it.hint?.toString() == page.getString(R.string.text_keyboard_layout_swipe_up_label)
            }?.editText?.text?.toString()
            fun select(at: Int) = tapPreview(preview, overlay, EditorKeyPosition(0, at))
            await("Inactive fixture preview did not load") { main {
                page.hasWindowFocus() && overlay.boundsProvider().map { it.label } == listOf("Alpha", "Beta", "Gamma")
            } }
            main { select(0) }
            await("Alpha inspector did not open") { main { upLabel() == "Up-Alpha" } }
            main {
                macroSwipeGroups(inspector, swapped = false)
                val more = inspector.descendants.single { it.contentDescription == page.getString(R.string.layout_editor_key_menu) }
                more.requestRectangleOnScreen(Rect(0, 0, more.width, more.height), true)
                assertTrue(more.performClick())
            }
            chooseMenuItem(R.string.layout_editor_swap_key_swipes)
            await("Swapped Alpha form did not rebind and lay out its gesture groups") { main {
                upLabel() == "Down-Alpha" && macroSwipeGroups(inspector, swapped = true).all {
                    it.isLaidOut && it.width > 0 && it.height > 0
                }
            } }
            main { checkKey("Alpha", 0, true); checkKey("Beta", 1, false) }
            assertArrayEquals(document, file.readBytes())
            val (initial, previewScroll) = main {
                properties.scrollTo(0, 0)
                assertEquals(0, properties.scrollY)
                visibleWindowBounds(preview) to preview.scrollY
            }
            val toolbar = main { page.findViewById<MaterialToolbar>(R.id.layout_editor_top_bar) }
            val appBar = main { page.findViewById<AppBarLayout>(R.id.layout_editor_app_bar) }
            fun statusTop(): Int {
                val insets = requireNotNull(ViewCompat.getRootWindowInsets(root))
                assertTrue(insets.isVisible(WindowInsetsCompat.Type.statusBars()))
                return insets.getInsets(WindowInsetsCompat.Type.statusBars()).top.also { assertTrue(it > 0) }
            }
            fun assertSaveVisible() {
                assertEquals(page.getString(R.string.edit_text_keyboard_layout), toolbar.title.toString())
                val item = (0 until toolbar.menu.size()).map(toolbar.menu::getItem).single { it.title == page.getString(R.string.layout_editor_save) }
                val action = requireNotNull(toolbar.findViewById<View>(item.itemId))
                assertTrue(item.isEnabled && action.isShown && action.isClickable)
                assertTrue(visibleWindowBounds(toolbar).contains(visibleWindowBounds(action)))
            }
            val (expandedTop, range, systemTop) = main {
                assertSaveVisible()
                Triple(windowBounds(appBar).top, appBar.totalScrollRange.also { assertTrue(it > 0) }, statusTop())
            }
            val expandedProperties = main { visibleWindowBounds(properties) }
            captureMacroSwipeGroups(page, inspector, properties, preview, profile)
            main { properties.scrollTo(0, 0) }
            swipeProperties(page, properties)
            await("Title bar did not collapse after the first upward list drag") { main {
                windowBounds(appBar).top == expandedTop - range && properties.scrollY > 0
            } }
            val (collapsed, firstScroll) = main {
                val pinned = visibleWindowBounds(preview)
                assertEquals(previewScroll, preview.scrollY)
                assertEquals(initial.width(), pinned.width())
                assertEquals(initial.height(), pinned.height())
                assertEquals(range, initial.top - pinned.top)
                assertEquals(range, visibleWindowBounds(properties).height() - expandedProperties.height())
                assertEquals(systemTop, statusTop())
                assertTrue(pinned.top >= systemTop)
                assertFalse("The toolbar must no longer occupy visible app pixels below the status bar",
                    toolbar.getGlobalVisibleRect(Rect()) && visibleWindowBounds(toolbar).bottom > systemTop)
                assertTrue(properties.canScrollVertically(1))
                pinned to properties.scrollY
            }
            swipeProperties(page, properties)
            awaitDrawnFrame(page)
            main {
                assertTrue("Continuing past the collapsed header must scroll the list", properties.scrollY > firstScroll)
                assertEquals(collapsed, visibleWindowBounds(preview))
                assertEquals(previewScroll, preview.scrollY)
                assertEquals(expandedTop - range, windowBounds(appBar).top)
                assertEquals(EditorKeyPosition(0, 0), overlay.selected)
                checkKey("Alpha", 0, true)
            }
            screenshot(page, collapsed, profile, "toolbar-collapsed.png")
            val beforeReverse = main {
                val mid = (properties.getChildAt(0).height - visibleWindowBounds(properties).height()) / 2
                assertTrue(mid > visibleWindowBounds(properties).height() / 2)
                properties.scrollTo(0, mid)
                assertTrue(properties.canScrollVertically(-1) && properties.canScrollVertically(1))
                assertEquals(expandedTop - range, windowBounds(appBar).top)
                properties.scrollY
            }
            swipeProperties(page, properties, upward = false)
            await("Downward list drag from the middle did not restore the title and save action") { main {
                windowBounds(appBar).top == expandedTop && visibleWindowBounds(preview) == initial
            } }
            awaitDrawnFrame(page)
            val restoredCrop = main {
                assertTrue("Toolbar must return before reaching the first list item", properties.scrollY in 1 until beforeReverse)
                assertSaveVisible()
                assertEquals(systemTop, statusTop())
                assertEquals(previewScroll, preview.scrollY)
                assertEquals(expandedProperties, visibleWindowBounds(properties))
                assertEquals(EditorKeyPosition(0, 0), overlay.selected)
                assertEquals("Down-Alpha", upLabel())
                checkKey("Alpha", 0, true)
                Rect(initial).apply { top = maxOf(visibleWindowBounds(toolbar).top, systemTop) }
            }
            screenshot(page, restoredCrop, profile, "toolbar-restored.png")
            val crop = main {
                assertTrue("The window must route an upward drag to the properties list", properties.scrollY > 0)
                assertEquals(previewScroll, preview.scrollY)
                assertEquals(initial, visibleWindowBounds(preview))
                properties.scrollTo(0, properties.getChildAt(0).height)
                assertTrue(properties.scrollY > 0)
                assertEquals(previewScroll, preview.scrollY)
                assertEquals(initial, visibleWindowBounds(preview))
                val formArea = visibleWindowBounds(inspector)
                val propertyArea = visibleWindowBounds(properties)
                check(page.hasWindowFocus())
                Rect(initial).apply { if (formArea.top == propertyArea.top) union(formArea) }
            }
            instrumentation.waitForIdleSync()
            screenshot(page, crop, profile)
            main { select(1) }
            await("Beta cannot be selected after scrolling the properties") { main { upLabel() == "Up-Beta" } }
            main {
                val tabs = root.descendants.filterIsInstance<TabLayout>().single { bar ->
                    bar.getTabAt(1)?.text == page.getString(R.string.layout_editor_structure)
                }
                tabs.getTabAt(1)!!.select()
            }
            await("Structure row is not attached") { main {
                root.descendants.filterIsInstance<RecyclerView>().filter { it.isShown }.any {
                    it.findViewHolderForAdapterPosition(0) is KeyboardLayoutAdapter.RowViewHolder
                }
            } }
            main {
                val row = root.descendants.filterIsInstance<RecyclerView>().filter { it.isShown }
                    .mapNotNull { it.findViewHolderForAdapterPosition(0) as? KeyboardLayoutAdapter.RowViewHolder }.single()
                row.editButton.requestRectangleOnScreen(Rect(0, 0, row.editButton.width, row.editButton.height), true)
                assertTrue(row.editButton.performClick())
            }
            chooseMenuItem(R.string.layout_editor_swap_row_swipes)
            main {
                checkKey("Alpha", 0, false); checkKey("Beta", 1, true); checkKey("Gamma", 0, false, row = 1)
            }
            assertArrayEquals(document, file.readBytes())
            main {
                val undo = root.descendants.single { it.isShown && it.contentDescription == page.getString(R.string.layout_editor_undo) }
                undo.requestRectangleOnScreen(Rect(0, 0, undo.width, undo.height), true)
                assertTrue(undo.isEnabled && undo.performClick())
            }
            instrumentation.waitForIdleSync()
            main {
                checkKey("Alpha", 0, true); checkKey("Beta", 1, false); checkKey("Gamma", 0, false, row = 1)
            }
            assertArrayEquals(document, file.readBytes())
            assertEquals(previous, preference.getValue())
        } finally {
            try {
                main { opened?.finish() }
                instrumentation.waitForIdleSync()
                assertArrayEquals(document, file.readBytes())
            } finally {
                check(preference.getValue() != profile && file.delete()) { "Cannot remove the inactive test fixture" }
            }
        }
    }
}
