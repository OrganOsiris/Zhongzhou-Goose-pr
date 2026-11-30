/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.utils

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import java.util.Locale

object Locales {

    /**
     * 应用内界面唯一使用的语言：简体中文。
     *
     * 中州鹅界面只提供简体中文（`values-zh-rCN` 与 `values-zh` 的简体文案、其余语言的
     * 字符串资源已移除），因此不再跟随系统语言，也不在应用内提供语言切换入口。
     */
    val uiLocale: Locale = Locale.SIMPLIFIED_CHINESE

    /**
     * 把给定资源配置就地钉成 [uiLocale]，不改动创建 context 的配置对象。
     *
     * 这里只更新资源配置而不替换 context：替换会生成新的 ContextImpl，使 Direct Boot
     * 的存储包装、测试注入的 base context 等既有语义失效。
     */
    fun pinSimplifiedChinese(base: Context, resources: Resources) {
        val configuration = Configuration(base.resources.configuration)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            configuration.setLocales(android.os.LocaleList(uiLocale))
        } else {
            @Suppress("DEPRECATION")
            configuration.locale = uiLocale
        }
        @Suppress("DEPRECATION")
        configuration.setLayoutDirection(uiLocale)
        @Suppress("DEPRECATION")
        resources.updateConfiguration(configuration, resources.displayMetrics)
    }

    /** 取配置里的语言列表；API 24 以下退回单值 locale。 */
    fun configurationLocales(configuration: Configuration): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val list = configuration.locales
            (0 until list.size()).map { list[it].toLanguageTag() }
        } else {
            @Suppress("DEPRECATION")
            listOf(configuration.locale.toLanguageTag())
        }
    }

    lateinit var fcitxLocale: String
        private set

    lateinit var language: String
        private set

    lateinit var languageWithCountry: String
        private set

    fun onLocaleChange(configuration: Configuration) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val locales = LinkedHashSet<String>()
            val localeList = configuration.locales
            for (i in 0..<localeList.size()) {
                val it = localeList[i]
                locales.add("${it.language}_${it.country}")
                // fcitx5 only has zh_CN for simplified Chinese and zh_TW for traditional
                if (it.language == "zh") {
                    if (it.script == "Hans" && it.country != "CN") {
                        locales.add("zh_CN")
                    } else if (it.script == "Hant" && it.country != "TW") {
                        locales.add("zh_TW")
                    }
                }
                locales.add("${it.language}")
                // since there is not an `en.mo` file, `en` must be the only locale
                // in order to use default English translation
                if (i == 0 && it.language == "en") break
            }
            languageWithCountry = locales.firstOrNull() ?: ""
            language = languageWithCountry.substringBefore(':')
            fcitxLocale = locales.joinToString(":")
        } else {
            @Suppress("DEPRECATION")
            val it = configuration.locale
            languageWithCountry = "${it.language}_${it.country}"
            language = it.language
            fcitxLocale = "$languageWithCountry:$language"
        }
    }

}