/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.google.android.material.appbar.MaterialToolbar
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity

/**
 * 特效包管理页：导入 / 启停 / 固定 / 排序 JS 特效包（`.fx.js`），以及自定义光效颜色。
 *
 * 页面内容由 [EffectsSettingsFragment] 提供，偏好项全部是运行时按特效包存储动态生成的。
 */
class EffectsSettingsActivity : SettingsUiActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_effects_settings)

        findViewById<MaterialToolbar>(R.id.toolbar).also { setSupportActionBar(it) }
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.effects_title)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.settings_container, EffectsSettingsFragment())
                .commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        if (supportFragmentManager.backStackEntryCount > 0) {
            supportFragmentManager.popBackStack()
        } else {
            finish()
        }
        return true
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, EffectsSettingsActivity::class.java)
    }
}
