/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.effect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * 特效图片素材仓库。
 *
 * 素材不随应用打包，放在应用外部目录 `files/fx/<name>.png`，由特效 JS 通过
 * `image` / `texturePath` 指令的 `src` 字段按名字引用（不带扩展名），
 * 例如 `src: "dragon/head"` 对应 `files/fx/dragon/head.png`。
 * 首次使用时解码并缓存，找不到的名字也缓存下来避免每帧重复读磁盘。
 */
object EffectAssets {
    private val cache = HashMap<String, Bitmap>()
    private val missing = HashSet<String>()
    private var baseDir: File? = null

    /** 只允许字母数字、下划线与路径分隔符，避免越权读取素材目录之外的文件。 */
    private val safeName = Regex("[A-Za-z0-9_\\-/]{1,64}")

    fun init(context: Context) {
        if (baseDir == null) baseDir = context.getExternalFilesDir(null)?.resolve("fx")
        // 每次挂载特效层都重置“未找到”记录：用户中途补放素材后无需重启即可生效
        synchronized(this) { missing.clear() }
    }

    @Synchronized
    fun get(name: String?): Bitmap? {
        if (name.isNullOrEmpty() || !safeName.matches(name)) return null
        cache[name]?.let { return it }
        if (name in missing) return null
        val dir = baseDir ?: return null
        val file = File(dir, "$name.png")
        val bitmap = try {
            if (file.isFile) BitmapFactory.decodeFile(file.absolutePath) else null
        } catch (_: Exception) {
            null
        }
        if (bitmap == null) {
            missing.add(name)
            return null
        }
        cache[name] = bitmap
        return bitmap
    }
}
