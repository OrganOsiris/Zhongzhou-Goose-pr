/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.effect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** 特效包格式错误，消息直接展示给用户。 */
class EffectFormatException(message: String) : IllegalArgumentException(message)

/** 一个由用户导入的 JS 特效包（单个 `.fx.js` 文件，逻辑与绘制均由外部脚本提供）。 */
data class EffectPackage(
    val id: String,
    val name: String,
    val description: String,
    /** 脚本会处理的事件名，例如 key.hit / key.trail / key.press / candidate.show / toolbar.switch / text.commit。 */
    val events: List<String>,
    /** 未经修改的原始 JS 源码，用于导出。 */
    val rawJs: String
)

/** 解析 `.fx.js` 顶部的 fx-meta 元数据注释块。 */
object EffectMeta {
    const val FORMAT = "fcitx-fx-js"
    const val VERSION = 1
    const val MAX_SIZE = 1024 * 1024
    private val metaRegex = Regex(
        "^\\s*/\\*fx-meta\\s*(\\{.*?\\})\\s*\\*/",
        RegexOption.DOT_MATCHES_ALL
    )
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(source: String): EffectPackage {
        if (source.length > MAX_SIZE) throw EffectFormatException("文件过大（上限 1MB）")
        val metaText = metaRegex.find(source)?.groupValues?.getOrNull(1)
            ?: throw EffectFormatException("缺少顶部 /*fx-meta {...}*/ 元数据")
        val obj = try {
            json.parseToJsonElement(metaText) as? JsonObject
                ?: throw EffectFormatException("fx-meta 必须是 JSON 对象")
        } catch (e: EffectFormatException) {
            throw e
        } catch (e: Exception) {
            throw EffectFormatException("fx-meta 不是合法 JSON：${e.message}")
        }
        val format = obj.str("format")
        if (format != FORMAT) throw EffectFormatException("format 必须是 \"$FORMAT\"")
        val version = obj.str("version")?.toIntOrNull()
        if (version != VERSION) throw EffectFormatException("不支持的版本：${version ?: "缺失"}")
        val id = obj.str("id")?.trim().orEmpty()
        if (id.isEmpty()) throw EffectFormatException("缺少 id")
        if (id.length > 128) throw EffectFormatException("id 过长")
        val name = obj.str("name")?.trim().orEmpty()
        if (name.isEmpty()) throw EffectFormatException("缺少 name")
        val description = obj.str("description").orEmpty()
        val events = try {
            obj["events"]?.jsonArray?.map { it.jsonPrimitive.content.trim() }?.filter { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }.orEmpty()
        if (events.isEmpty()) throw EffectFormatException("events 不能为空")
        return EffectPackage(id, name, description, events.distinct(), source)
    }

    private fun JsonObject.str(key: String): String? {
        val v = this[key] as? JsonPrimitive ?: return null
        if (v.content == "null") return null
        return v.content
    }
}
