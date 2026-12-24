/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.effect

import android.content.Context
import java.io.File
import kotlin.random.Random

/** 特效包在设置页中的归属分组；随机开关只作用于同一分组内的特效包。 */
enum class EffectGroup { KEY, CANDIDATE, TOOLBAR, LANDED }

/**
 * 特效包存储：用户导入的 JS 特效包（`.fx.js`）放在应用私有目录，启用状态保存在 SharedPreferences。
 * 不内置任何特效：按键、候选窗、工具栏与候选栏切换、上屏特效全部由外部 JS 包驱动。
 */
object EffectStore {
    private const val PREFS_NAME = "effect_packages"
    private const val KEY_ENABLED = "enabled_ids"
    private const val KEY_PINNED = "pinned_ids"
    private const val DIR_NAME = "effect_packages"

    private data class Entry(val file: File, val pkg: EffectPackage)

    private val lock = Any()
    private var loadedApp: Context? = null
    private var entries: Map<String, Entry> = emptyMap()

    /** 包集合/启用状态每次变化都会递增，JS 运行时会据此重新加载启用包。 */
    @Volatile
    var version: Long = 0L
        private set

    private fun bumpVersion() {
        version++
    }

    private fun dir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun ensureLoaded(context: Context) {
        val app = context.applicationContext
        if (loadedApp === app) return
        synchronized(lock) {
            if (loadedApp === app) return
            loadLocked(app)
            loadedApp = app
            bumpVersion()
        }
    }

    private fun loadLocked(context: Context) {
        val map = LinkedHashMap<String, Entry>()
        val files = dir(context).listFiles { f -> f.isFile && f.name.endsWith(".fx.js") }
            ?.sortedBy { it.name } ?: emptyList()
        for (file in files) {
            val raw = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            val pkg = try {
                EffectMeta.parse(raw)
            } catch (_: Exception) {
                continue
            }
            map[pkg.id] = Entry(file, pkg)
        }
        entries = map
    }

    private fun reload(context: Context) {
        synchronized(lock) {
            loadLocked(context.applicationContext)
            bumpVersion()
        }
    }

    /** 当前已导入的全部特效包（按名称排序）。 */
    fun all(context: Context): List<EffectPackage> {
        ensureLoaded(context)
        synchronized(lock) {
            return entries.values.map { it.pkg }.sortedBy { it.name.lowercase() }
        }
    }

    fun packageOf(context: Context, id: String): EffectPackage? {
        ensureLoaded(context)
        synchronized(lock) { return entries[id]?.pkg }
    }

    /** 特效包的导入时间（以包文件最后写入时间为准）。 */
    fun importedAt(context: Context, id: String): Long {
        ensureLoaded(context)
        synchronized(lock) { return entries[id]?.file?.lastModified() ?: 0L }
    }

    fun rawJs(context: Context, id: String): String? {
        ensureLoaded(context)
        synchronized(lock) { return entries[id]?.pkg?.rawJs }
    }

    fun isEnabled(context: Context, id: String): Boolean {
        ensureLoaded(context)
        return prefs(context).getStringSet(KEY_ENABLED, emptySet())?.contains(id) == true
    }

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        ensureLoaded(context)
        val p = prefs(context)
        val editor = p.edit()
        val current = (p.getStringSet(KEY_ENABLED, emptySet()) ?: emptySet()).toMutableSet()
        if (enabled) current.add(id) else {
            current.remove(id)
            // 停用后不能继续「固定生效」，否则会出现开关关闭但特效仍在跑的矛盾状态。
            val pinned = (p.getStringSet(KEY_PINNED, emptySet()) ?: emptySet()).toMutableSet()
            pinned.remove(id)
            editor.putStringSet(KEY_PINNED, pinned)
        }
        editor.putStringSet(KEY_ENABLED, current).apply()
        bumpVersion()
    }

    fun isPinned(context: Context, id: String): Boolean {
        ensureLoaded(context)
        return prefs(context).getStringSet(KEY_PINNED, emptySet())?.contains(id) == true
    }

    /**
     * 固定特效：不参与随机抽取，而是在每次输入时持续生效。
     * 打开固定会自动启用该包；关闭启用会自动取消固定。
     */
    fun setPinned(context: Context, id: String, pinned: Boolean) {
        ensureLoaded(context)
        val p = prefs(context)
        val current = (p.getStringSet(KEY_PINNED, emptySet()) ?: emptySet()).toMutableSet()
        if (pinned) current.add(id) else current.remove(id)
        val enabled = (p.getStringSet(KEY_ENABLED, emptySet()) ?: emptySet()).toMutableSet()
        if (pinned) enabled.add(id)
        p.edit()
            .putStringSet(KEY_PINNED, current)
            .putStringSet(KEY_ENABLED, enabled)
            .apply()
        bumpVersion()
    }

    private fun pinnedIds(context: Context): Set<String> {
        ensureLoaded(context)
        val present = synchronized(lock) { entries.keys }
        return (prefs(context).getStringSet(KEY_PINNED, emptySet()) ?: emptySet())
            .filterTo(LinkedHashSet()) { it in present && isEnabled(context, it) }
    }

    private fun enabledIds(context: Context): Set<String> {
        ensureLoaded(context)
        val present = synchronized(lock) { entries.keys }
        return (prefs(context).getStringSet(KEY_ENABLED, emptySet()) ?: emptySet())
            .filterTo(LinkedHashSet()) { it in present }
    }

    fun enabledPackages(context: Context): List<EffectPackage> {
        ensureLoaded(context)
        val ids = enabledIds(context)
        synchronized(lock) {
            return ids.mapNotNull { entries[it]?.pkg }
        }
    }

    /** 导入一个 JS 特效包；校验元数据、脚本语法和注册结果后保存并自动启用。 */
    fun importJs(context: Context, text: String): EffectPackage {
        val pkg = EffectMeta.parse(text)
        EffectJsEngine.validate(pkg, text)
        val safeId = pkg.id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64)
        val fileName = "${safeId}_${Integer.toHexString(pkg.id.hashCode())}.fx.js"
        val file = File(dir(context), fileName)
        synchronized(lock) {
            file.writeText(text)
            val entry = Entry(file, pkg)
            entries = entries.toMutableMap().apply { put(pkg.id, entry) }
        }
        setEnabled(context, pkg.id, true)
        bumpVersion()
        return pkg
    }

    fun delete(context: Context, id: String) {
        ensureLoaded(context)
        synchronized(lock) {
            entries[id]?.file?.delete()
            entries = entries.toMutableMap().apply { remove(id) }
        }
        setEnabled(context, id, false)
        setPinned(context, id, false)
        bumpVersion()
    }

    /** 特效包所属分组：按元数据声明的全部事件归类，保证一个包只属于一个分组。 */
    fun groupOf(pkg: EffectPackage): EffectGroup {
        if (pkg.events.isEmpty()) return EffectGroup.KEY
        return when {
            pkg.events.all { it == "candidate.follow" || it.startsWith("candidate.") } ->
                EffectGroup.CANDIDATE
            pkg.events.all { it == "toolbar.switch" || it.startsWith("toolbar.") } ->
                EffectGroup.TOOLBAR
            pkg.events.all { it == "text.commit" } -> EffectGroup.LANDED
            else -> EffectGroup.KEY
        }
    }

    /**
     * 挑选负责某个事件的包。
     *
     * 开启随机时：同组固定（pin）包优先且始终生效，不进入随机池；否则从本组已启用且
     * 未固定、声明了该事件的包中随机抽一个。关闭随机时按导入顺序取第一个启用的包。
     */
    fun packageForEvent(
        context: Context,
        group: EffectGroup,
        event: String,
        random: Boolean
    ): EffectPackage? {
        val enabled = enabledPackages(context).filter { event in it.events }
        if (enabled.isEmpty()) return null
        if (!random) return enabled.firstOrNull()
        val pinned = pinnedIds(context)
        enabled.firstOrNull { it.id in pinned && groupOf(it) == group }?.let { return it }
        val pool = enabled.filter { groupOf(it) == group && it.id !in pinned }
        return if (pool.isNotEmpty()) pool[Random.nextInt(pool.size)] else enabled.firstOrNull()
    }

    /**
     * 一次按键视觉事件（key.hit / key.trail）要触发的包：
     * 未开随机时触发全部启用的按键视觉包；开随机时固定包全部生效，再随机抽一个未固定包。
     */
    fun keyVisualPackages(context: Context, random: Boolean): List<EffectPackage> {
        val enabled = enabledPackages(context).filter { pkg ->
            pkg.events.any { it == "key.hit" || it == "key.trail" }
        }
        if (!random) return enabled
        val pinned = pinnedIds(context)
        val pinnedPkgs = enabled.filter { it.id in pinned }
        val pool = enabled.filter { it.id !in pinned }
        val extra = if (pool.isNotEmpty()) listOf(pool[Random.nextInt(pool.size)]) else emptyList()
        return pinnedPkgs + extra
    }

    /** 是否有任何启用的上屏特效包（用于决定是否捕获上屏编辑器）。 */
    fun hasLandedEffect(context: Context): Boolean =
        enabledPackages(context).any {
            groupOf(it) == EffectGroup.LANDED && "text.commit" in it.events
        }
}
