/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.R as MaterialR
import org.fcitx.fcitx5.android.data.prefs.SettingsUiPreferences
import org.fcitx.fcitx5.android.ui.main.settings.assistant.rime.RimeAssistantActivity
import org.fcitx.fcitx5.android.utils.settingsColor
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Demo-only table in a real device window; does not edit settings, history or Rime files. */
class AssistantMarkdownTableDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun <T> main(block: () -> T): T =
        FutureTask(block).also(instrumentation::runOnMainSync).get(30, TimeUnit.SECONDS)
    private fun descendants(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(descendants(view.getChildAt(index)))
    }

    @Test fun tablesKeepUnequalHeightCellsFilledAcrossLightDarkAndDynamicThemes() {
        check(context.packageName.endsWith(".debug"))
        val evidence = File(requireNotNull(context.getExternalFilesDir(null)),
            "test-evidence/configuration-assistants/assistant-table-" + UUID.randomUUID())
        check(evidence.mkdirs())
        val intent = Intent(context, RimeAssistantActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        val activity = instrumentation.startActivitySync(intent) as Activity
        try {
            for ((paletteName, palette) in listOf("compat" to SettingsUiPreferences.PALETTE_COMPAT,
                "berry" to SettingsUiPreferences.PALETTE_BERRY, "monet" to SettingsUiPreferences.PALETTE_SYSTEM)) {
                for ((modeName, mode) in listOf("light" to SettingsUiPreferences.MODE_LIGHT,
                    "dark" to SettingsUiPreferences.MODE_DARK)) {
                    lateinit var markdown: AssistantMarkdownView
                    val overlay = main {
                        val themed = SettingsUiPreferences.themedContext(activity,
                            SettingsUiPreferences.Selection(mode = mode, palette = palette))
                        val density = themed.resources.displayMetrics.density
                        val padding = (12 * density).toInt()
                        markdown = AssistantMarkdownView(themed).apply {
                            setPadding(padding, padding, padding, padding)
                            setMarkdown(DEMO)
                        }
                        ScrollView(themed).apply {
                            fitsSystemWindows = true
                            setBackgroundColor(themed.settingsColor(MaterialR.attr.colorSurfaceContainer))
                            addView(markdown, FrameLayout.LayoutParams(-1, -2))
                            activity.addContentView(this, ViewGroup.LayoutParams(-1, -1))
                        }
                    }
                    try {
                        instrumentation.waitForIdleSync()
                        val image = main {
                            assertTrue(markdown.isShown && markdown.width > 0 && markdown.height > 0)
                            val table = descendants(markdown).filterIsInstance<TableLayout>().single()
                            val row = table.getChildAt(4) as TableRow
                            val short = row.getChildAt(0) as TextView
                            val long = row.getChildAt(1) as TextView
                            assertTrue("The fixture must reproduce unequal text heights", long.layout.height > short.layout.height)
                            assertEquals("Short cells must fill the entire row", long.height, short.height)
                            assertEquals(row.height, short.height)
                            val rowColor = (row.background as ColorDrawable).color
                            val tableBitmap = Bitmap.createBitmap(table.width, table.height, Bitmap.Config.ARGB_8888)
                            try {
                                table.draw(Canvas(tableBitmap))
                                assertEquals("No gray gap below the short cell", rowColor,
                                    tableBitmap.getPixel(row.left + short.left + short.paddingLeft,
                                        row.top + row.height - short.paddingBottom / 2))
                            } finally { tableBitmap.recycle() }
                            descendants(table).filterIsInstance<TableRow>().forEach { band ->
                                val fill = (band.background as ColorDrawable).color
                                for (cell in descendants(band).filterIsInstance<TextView>()) {
                                    assertTrue(ColorUtils.calculateContrast(cell.currentTextColor, fill) >= 4.5)
                                    val spans = cell.text as Spanned
                                    spans.getSpans(0, spans.length, BackgroundColorSpan::class.java).forEach { span ->
                                        val codeFill = ColorUtils.compositeColors(span.backgroundColor, fill)
                                        assertTrue(ColorUtils.calculateContrast(cell.currentTextColor, codeFill) >= 4.5)
                                    }
                                }
                            }
                            Bitmap.createBitmap(overlay.width, overlay.height, Bitmap.Config.ARGB_8888)
                                .also { overlay.draw(Canvas(it)) }
                        }
                        try { File(evidence, "table-$paletteName-$modeName.png").outputStream().use {
                            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                        } } finally { image.recycle() }
                        val screen = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                        try { File(evidence, "screen-$paletteName-$modeName.png").outputStream().use {
                            check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
                        } } finally { screen.recycle() }
                    } finally {
                        main { (overlay.parent as ViewGroup).removeView(overlay) }
                    }
                }
            }
        } finally {
            main { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private companion object {
        val DEMO = """
            ## 子方案补丁
            文件与关键内容的只读说明，表格可横向滚动。

            | 文件 | 关键内容 |
            | :--- | :--- |
            | `wanxiang_english.custom.yaml` | 英语混合派生：`english` / 全拼。 |
            | `wanxiang_mixedcode.custom.yaml` | 混合码派生；保持原有拼写接线。 |
            | `wanxiang_abbrev.custom.yaml` | 简拼子方案；保留注释与词库引用。 |
            | `phrase.yaml` | 较长的说明用于检查换行后的整行底色；较长的说明用于检查换行后的整行底色；较长的说明用于检查换行后的整行底色；较长的说明用于检查换行后的整行底色；较长的说明用于检查换行后的整行底色；较长的说明用于检查换行后的整行底色； |
            | `wanxiang_reverse.custom.yaml` | 反查子方案；与主方案保持一致。 |

            正文、**粗体**与 `行内代码` 继续沿用页面主题。
        """.trimIndent()
    }
}
