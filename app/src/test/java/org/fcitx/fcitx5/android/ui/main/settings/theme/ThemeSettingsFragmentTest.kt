/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.ViewModelProvider
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28], qualifiers = "w360dp-h640dp-mdpi", application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class],
)
class ThemeSettingsFragmentTest {

    private var restorePreferences: (() -> Unit)? = null

    @Before
    fun rememberSettings() {
        val prefs = ThemeManager.prefs
        val followsSystem = prefs.followSystemDayNightTheme.getValue()
        restorePreferences = {
            prefs.followSystemDayNightTheme.setValue(followsSystem)
        }
    }

    @After
    fun restoreSettings() {
        restorePreferences?.invoke()
    }

    class HostActivity : SettingsUiActivity() {
        lateinit var viewport: NestedScrollView
            private set

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            viewport = NestedScrollView(this)
            viewport.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(View(context), LinearLayout.LayoutParams(MATCH_PARENT, 240))
                addView(
                    FrameLayout(context).apply { id = R.id.theme_keyboard_style_container },
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
                )
            })
            setContentView(viewport)
        }

        fun attachSettings() = ThemeSettingsFragment().also {
            supportFragmentManager.beginTransaction()
                .replace(R.id.theme_keyboard_style_container, it)
                .commitNow()
        }
    }

    @Test
    fun allKeyboardStylePreferencesAreGrouped() {
        val prefs = ThemeManager.prefs
        val managedKeys = prefs.managedPreferencesUi.map { it.key }.sorted()
        Robolectric.buildActivity(HostActivity::class.java).setup().use { controller ->
            for (followsSystem in listOf(true, false)) {
                prefs.followSystemDayNightTheme.setValue(followsSystem)
                val fragment = controller.get().attachSettings()
                val screen = fragment.preferenceScreen
                val groups = (0 until screen.preferenceCount).map(screen::getPreference)
                    .filterIsInstance<PreferenceCategory>()
                assertEquals(8, groups.size)
                val groupedKeys = groups.flatMap { category ->
                    (0 until category.preferenceCount).map { category.getPreference(it).key }
                }
                assertEquals(managedKeys, groupedKeys.filterNot { it == "theme_fixed_appearance_mode" }.sorted())

                val follow = fragment.findPreference<Preference>(prefs.followSystemDayNightTheme.key)!!
                val fixed = fragment.findPreference<Preference>("theme_fixed_appearance_mode")!!
                val light = fragment.findPreference<Preference>(prefs.lightModeTheme.key)!!
                val dark = fragment.findPreference<Preference>(prefs.darkModeTheme.key)!!
                assertEquals(follow.parent, fixed.parent)
                assertEquals(follow.parent, light.parent)
                assertEquals(follow.parent, dark.parent)
                assertEquals(!followsSystem, fixed.isVisible)
                assertEquals(followsSystem, light.isVisible)
                assertEquals(followsSystem, dark.isVisible)
            }
        }
    }

    @Test
    fun searchScrollsTheOuterThemeViewportToTheGroupedRow() {
        Robolectric.buildActivity(HostActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val key = ThemeManager.prefs.landedAllowSymbol.key
            val viewModel = ViewModelProvider(activity)[MainViewModel::class.java]
            viewModel.requestPreferenceScroll(key)
            val fragment = activity.attachSettings()
            val viewport = activity.viewport
            shadowOf(Looper.getMainLooper()).idle()
            viewport.measure(
                MeasureSpec.makeMeasureSpec(360, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY),
            )
            viewport.layout(0, 0, 360, 640)
            shadowOf(Looper.getMainLooper()).idle()

            assertNull(viewModel.peekPendingPreferenceScrollKey())
            val list = fragment.listView
            val positions = list.adapter as PreferenceGroup.PreferencePositionCallback
            val position = positions.getPreferenceAdapterPosition(key)
            val row = checkNotNull(list.layoutManager?.findViewByPosition(position))
            val bounds = Rect(0, 0, row.width, row.height)
            viewport.offsetDescendantRectToMyCoords(row, bounds)
            assertTrue(viewport.scrollY > 0)
            assertTrue("Row $bounds starts above the viewport", bounds.top >= viewport.scrollY)
            assertTrue("Row $bounds extends below the viewport of height ${viewport.height} at ${viewport.scrollY}",
                bounds.bottom <= viewport.scrollY + viewport.height)
        }
    }
}
