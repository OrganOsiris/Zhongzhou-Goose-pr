/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.wm

import android.view.View
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class InputWindowManagerTest {
    @Test fun replacingTheInputViewDetachesItsCurrentWindowOnce() {
        val manager = InputWindowManager()
        val window = Window()
        ReflectionHelpers.setField(manager, "currentWindow", window)

        manager.onScopeTeardown()
        manager.onScopeTeardown()

        assertEquals(1, window.detaches)
        assertNull(manager.currentWindowOrNull())
    }

    private class Window : InputWindow.SimpleInputWindow<Window>(Window::class) {
        var detaches = 0
        override fun onCreateView(): View = error("The old view is already being removed")
        override fun onAttached() {}
        override fun onDetached() { detaches++ }
    }
}
