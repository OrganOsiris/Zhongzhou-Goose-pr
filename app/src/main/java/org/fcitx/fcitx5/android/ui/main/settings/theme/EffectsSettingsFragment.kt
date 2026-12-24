/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.CompoundButton
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceUi
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.effect.EffectGroup
import org.fcitx.fcitx5.android.input.effect.EffectPackage
import org.fcitx.fcitx5.android.input.effect.EffectStore
import java.util.Locale

/**
 * 特效动画。
 *
 * 作为「主题」页的第三个标签内嵌使用（标签文本见 `R.string.effects_title`）。
 * 不内置任何动效，所有特效均通过「导入特效」分组导入 JS 包（`.fx.js`）：
 * - 「导入特效」置顶单独成组，只放导入入口；
 * - 「按键特效」放随机开关、按键特效包、自定义光效颜色开关与调色板；
 * - 「候选窗动画」「工具栏与候选栏」「上屏特效」各自列出对应类型的特效包，
 *   未导入时保持空列表，不提供内置回退动画；
 * - 每个分组在导入超过一个特效包时才显示本组的「随机使用特效」开关，
 *   且「固定」选框仅在随机开关开启时显示。
 */
class EffectsSettingsFragment : ManagedPreferenceFragment(ThemeManager.prefs) {

    private val prefs = ThemeManager.prefs
    private var effectColorDialog: AlertDialog? = null

    private var importCategory: PreferenceCategory? = null
    private var keyCategory: PreferenceCategory? = null
    private var candidateCategory: PreferenceCategory? = null
    private var toolbarCategory: PreferenceCategory? = null
    private var landedCategory: PreferenceCategory? = null
    private var pendingExportName = "effect.fx.js"
    private var pendingExportContent = ""

    private enum class SortMode(val key: String, @StringRes val label: Int) {
        NAME("name", R.string.effects_sort_name),
        TYPE("type", R.string.effects_sort_type),
        IMPORTED("imported", R.string.effects_sort_time)
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val ctx = context ?: return@registerForActivityResult
        val text = try {
            ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        } catch (_: Exception) {
            null
        }
        if (text.isNullOrBlank()) {
            Toast.makeText(ctx, R.string.effects_package_import_failed_read, Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        try {
            val pkg = EffectStore.importJs(ctx, text)
            Toast.makeText(ctx, getString(R.string.effects_package_imported, pkg.name), Toast.LENGTH_SHORT).show()
            rebuildPackages()
        } catch (e: Exception) {
            Toast.makeText(
                ctx,
                getString(R.string.effects_package_import_failed, e.message ?: ""),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/javascript")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val ctx = context ?: return@registerForActivityResult
        try {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(pendingExportContent.toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(ctx, getString(R.string.effects_package_exported, pendingExportName), Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(ctx, R.string.effects_package_export_failed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroyView() {
        effectColorDialog?.dismiss()
        effectColorDialog = null
        super.onDestroyView()
    }

    private fun addManagedRow(group: PreferenceGroup, ui: ManagedPreferenceUi<*>) {
        group.addPreference(ui.createUi(group.context).apply { isEnabled = ui.isEnabled() })
    }

    /** 只有分组内导入了不止一个特效包时才添加本组的「随机使用特效」开关。 */
    private fun addRandomRowIfMultiple(group: PreferenceGroup, packageCount: Int, key: String) {
        if (packageCount <= 1) return
        val ui = prefs.managedPreferencesUi.firstOrNull { it.key == key } ?: return
        val pref = ui.createUi(group.context).apply { isEnabled = ui.isEnabled() }
        // 随机开关决定本组「固定」选框是否显示，切换后重建列表。
        pref.setOnPreferenceChangeListener { _, _ ->
            view?.post { rebuildPackages() }
            true
        }
        group.addPreference(pref)
    }

    private fun sortPrefs(ctx: Context) =
        ctx.getSharedPreferences("effect_sort_modes", Context.MODE_PRIVATE)

    private fun sortModeOf(ctx: Context, group: EffectGroup): SortMode {
        val raw = sortPrefs(ctx).getString(group.name, SortMode.NAME.key)
        return SortMode.values().firstOrNull { it.key == raw } ?: SortMode.NAME
    }

    private fun setSortMode(ctx: Context, group: EffectGroup, mode: SortMode) {
        sortPrefs(ctx).edit().putString(group.name, mode.key).apply()
    }

    private fun typeRank(pkg: EffectPackage): Int =
        pkg.events.minOfOrNull { event ->
            when {
                event == "key.press" -> 0
                event == "key.hit" -> 1
                event == "key.trail" -> 2
                event.startsWith("candidate.") && event != "candidate.follow" -> 3
                event == "candidate.follow" -> 4
                event.startsWith("toolbar.") -> 5
                event == "text.commit" -> 6
                else -> 7
            }
        } ?: Int.MAX_VALUE

    private fun sortPackages(
        ctx: Context,
        group: EffectGroup,
        packages: List<EffectPackage>
    ): List<EffectPackage> = when (sortModeOf(ctx, group)) {
        SortMode.NAME -> packages.sortedBy { it.name.lowercase(Locale.ROOT) }
        SortMode.TYPE -> packages.sortedWith(
            compareBy<EffectPackage> { typeRank(it) }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
        SortMode.IMPORTED -> packages.sortedByDescending { EffectStore.importedAt(ctx, it.id) }
    }

    /** 分组内导入超过两个特效包时才显示排序按钮。 */
    private fun addSortRowIfEnough(
        group: PreferenceGroup,
        ctx: Context,
        effectGroup: EffectGroup,
        packageCount: Int
    ) {
        if (packageCount <= 2) return
        group.addPreference(Preference(ctx).apply {
            key = "effect_sort_${effectGroup.name.lowercase(Locale.ROOT)}"
            title = getString(R.string.effects_sort_title)
            summary = getString(sortModeOf(ctx, effectGroup).label)
            isIconSpaceReserved = false
            isSingleLineTitle = false
            setOnPreferenceClickListener {
                showSortDialog(ctx, effectGroup)
                true
            }
        })
    }

    private fun showSortDialog(ctx: Context, group: EffectGroup) {
        val modes = SortMode.values()
        val current = sortModeOf(ctx, group)
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.effects_sort_title)
            .setSingleChoiceItems(
                modes.map { getString(it.label) }.toTypedArray(),
                modes.indexOf(current)
            ) { dialog, which ->
                setSortMode(ctx, group, modes[which])
                dialog.dismiss()
                rebuildPackages()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun populatePreferenceScreen(screen: PreferenceScreen) {
        val context = screen.context

        fun addCategory(@StringRes title: Int): PreferenceCategory {
            val category = PreferenceCategory(context).apply {
                setTitle(title)
                isIconSpaceReserved = false
                isSingleLineTitle = false
            }
            screen.addPreference(category)
            return category
        }

        // 导入入口单独置于最上方；所有特效包按类型分到各自分组。
        importCategory = addCategory(R.string.effects_import_group_title)
        keyCategory = addCategory(R.string.effects_key_effect_title)
        candidateCategory = addCategory(R.string.effects_candidate_animation)
        toolbarCategory = addCategory(R.string.effects_toolbar_animation)
        landedCategory = addCategory(R.string.theme_style_landed_effects)
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        rebuildPackages()
    }

    private fun refreshEffectColor(preference: Preference) {
        preference.summaryProvider = Preference.SummaryProvider<Preference> {
            val stored = prefs.keyEffectCustomColor.getValue().trim()
            val selected = parseEffectColor(stored)
            when {
                stored.isEmpty() -> getString(R.string.key_effect_color_random)
                selected != null -> formatEffectColor(selected)
                else -> getString(R.string.key_effect_color_theme)
            }
        }
    }

    private fun showEffectColorPicker(preference: Preference) {
        val builder = MaterialAlertDialogBuilder(preference.context)
        val savedColor = parseEffectColor(prefs.keyEffectCustomColor.getValue().trim())
        val picker = EffectColorPickerView(
            builder.context,
            savedColor ?: ThemeManager.activeTheme.accentKeyBackgroundColor,
        )
        fun saveColor(value: String) {
            prefs.keyEffectCustomColor.setValue(value)
            refreshEffectColor(preference)
        }
        effectColorDialog = builder
            .setTitle(R.string.key_effect_custom_color)
            .setView(ScrollView(builder.context).apply { addView(picker) })
            .setNeutralButton(R.string.key_effect_color_random) { _, _ -> saveColor("") }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ -> saveColor(formatEffectColor(picker.color)) }
            .setOnDismissListener { effectColorDialog = null }
            .show()
    }

    private fun parseEffectColor(value: String): Int? {
        if (value.isEmpty()) return null
        return try {
            Color.parseColor(value)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun formatEffectColor(color: Int) = String.format(Locale.ROOT, "#%08X", color)

    private fun rebuildPackages() {
        val importGroup = importCategory ?: return
        val keyGroup = keyCategory ?: return
        val candGroup = candidateCategory ?: return
        val toolbarGroup = toolbarCategory ?: return
        val landedGroup = landedCategory ?: return
        val ctx = context ?: return
        importGroup.removeAll()
        keyGroup.removeAll()
        candGroup.removeAll()
        toolbarGroup.removeAll()
        landedGroup.removeAll()

        // 最上方独立分组：只放导入入口，所有类型的特效包都从这里导入。
        importGroup.addPreference(createImportPreference(ctx))

        val packages = EffectStore.all(ctx)
        val candidatePackages = packages.filter { EffectStore.groupOf(it) == EffectGroup.CANDIDATE }
        val toolbarPackages = packages.filter { EffectStore.groupOf(it) == EffectGroup.TOOLBAR }
        val landedPackages = packages.filter { EffectStore.groupOf(it) == EffectGroup.LANDED }
        val keyPackages = packages.filter { EffectStore.groupOf(it) == EffectGroup.KEY }

        // 按键特效：随机开关（仅多包） + 排序按钮（多于两包） + 按键特效包 + 自定义光效颜色开关与调色板。
        addRandomRowIfMultiple(keyGroup, keyPackages.size, prefs.keyEffectRandomEnabled.key)
        addSortRowIfEnough(keyGroup, ctx, EffectGroup.KEY, keyPackages.size)
        addPackagesOrEmpty(
            keyGroup, ctx, sortPackages(ctx, EffectGroup.KEY, keyPackages),
            allowPin = keyPackages.size > 1 && prefs.keyEffectRandomEnabled.getValue()
        )
        prefs.managedPreferencesUi.firstOrNull { it.key == prefs.keyEffectCustomColorEnabled.key }
            ?.let { addManagedRow(keyGroup, it) }
        prefs.managedPreferencesUi.firstOrNull { it.key == prefs.keyEffectCustomColor.key }
            ?.let { keyGroup.addPreference(createColorPreference(ctx, it)) }

        // 其余分组：本组随机开关与排序按钮（按数量显示） + 各自导入的包；未导入时显示空占位。
        addRandomRowIfMultiple(
            candGroup, candidatePackages.size, prefs.candidateEffectRandomEnabled.key
        )
        addSortRowIfEnough(candGroup, ctx, EffectGroup.CANDIDATE, candidatePackages.size)
        addPackagesOrEmpty(
            candGroup, ctx, sortPackages(ctx, EffectGroup.CANDIDATE, candidatePackages),
            allowPin = candidatePackages.size > 1 && prefs.candidateEffectRandomEnabled.getValue()
        )
        addRandomRowIfMultiple(
            toolbarGroup, toolbarPackages.size, prefs.toolbarEffectRandomEnabled.key
        )
        addSortRowIfEnough(toolbarGroup, ctx, EffectGroup.TOOLBAR, toolbarPackages.size)
        addPackagesOrEmpty(
            toolbarGroup, ctx, sortPackages(ctx, EffectGroup.TOOLBAR, toolbarPackages),
            allowPin = toolbarPackages.size > 1 && prefs.toolbarEffectRandomEnabled.getValue()
        )
        addRandomRowIfMultiple(
            landedGroup, landedPackages.size, prefs.landedEffectRandomEnabled.key
        )
        addSortRowIfEnough(landedGroup, ctx, EffectGroup.LANDED, landedPackages.size)
        addPackagesOrEmpty(
            landedGroup, ctx, sortPackages(ctx, EffectGroup.LANDED, landedPackages),
            allowPin = landedPackages.size > 1 && prefs.landedEffectRandomEnabled.getValue()
        )
    }

    private fun createImportPreference(ctx: Context): Preference = Preference(ctx).apply {
        key = "effect_package_import"
        title = getString(R.string.effects_package_import)
        summary = getString(R.string.effects_package_import_summary)
        isIconSpaceReserved = false
        isSingleLineTitle = false
        setOnPreferenceClickListener {
            importLauncher.launch(
                arrayOf("application/javascript", "text/javascript", "text/plain", "*/*")
            )
            true
        }
    }

    private fun addPackagesOrEmpty(
        group: PreferenceGroup,
        ctx: Context,
        packages: List<EffectPackage>,
        allowPin: Boolean
    ) {
        if (packages.isEmpty()) {
            group.addPreference(Preference(ctx).apply {
                key = "effect_package_empty_${group.title}"
                title = getString(R.string.effects_package_empty)
                isSelectable = false
                isIconSpaceReserved = false
                isSingleLineTitle = false
            })
        } else {
            for (pkg in packages) group.addPreference(createPackagePreference(ctx, pkg, allowPin))
        }
    }

    private fun createColorPreference(ctx: Context, colorUi: ManagedPreferenceUi<*>): Preference =
        Preference(ctx).apply {
            key = colorUi.key
            setTitle(R.string.key_effect_custom_color)
            isIconSpaceReserved = false
            isSingleLineTitle = false
            isEnabled = colorUi.isEnabled()
            refreshEffectColor(this)
            setOnPreferenceClickListener {
                showEffectColorPicker(this)
                true
            }
        }

    private fun createPackagePreference(
        ctx: Context,
        pkg: EffectPackage,
        allowPin: Boolean
    ): Preference {
        return object : Preference(ctx) {
            override fun onBindViewHolder(holder: PreferenceViewHolder) {
                super.onBindViewHolder(holder)
                val switchView = holder.findViewById(R.id.effectPackageSwitch) as? CompoundButton ?: return
                val pinView = holder.findViewById(R.id.effectPackagePin) as? CompoundButton ?: return
                val moreView = holder.findViewById(R.id.effectPackageMore) ?: return
                switchView.isChecked = EffectStore.isEnabled(ctx, pkg.id)
                pinView.visibility = if (allowPin) View.VISIBLE else View.GONE
                pinView.isChecked = allowPin && EffectStore.isPinned(ctx, pkg.id)
                switchView.setOnCheckedChangeListener { _, checked ->
                    EffectStore.setEnabled(ctx, pkg.id, checked)
                    if (!checked) pinView.isChecked = false
                    summary = packageSummary(ctx, pkg, allowPin)
                }
                pinView.setOnCheckedChangeListener { _, checked ->
                    if (!allowPin) return@setOnCheckedChangeListener
                    EffectStore.setPinned(ctx, pkg.id, checked)
                    if (checked) switchView.isChecked = true
                    summary = packageSummary(ctx, pkg, allowPin)
                }
                moreView.setOnClickListener { anchor -> showPackageMenu(anchor, pkg, allowPin) }
            }
        }.apply {
            key = "effect_package_${pkg.id}"
            title = pkg.name
            summary = packageSummary(ctx, pkg, allowPin)
            widgetLayoutResource = R.layout.preference_effect_package
            isIconSpaceReserved = false
            isSingleLineTitle = false
        }
    }

    private fun packageSummary(ctx: Context, pkg: EffectPackage, allowPin: Boolean): String = buildString {
        append(eventSummary(pkg))
        append(" · ")
        append(getString(if (EffectStore.isEnabled(ctx, pkg.id)) R.string.effects_package_enabled else R.string.effects_package_disabled))
        if (allowPin && EffectStore.isPinned(ctx, pkg.id)) {
            append(" · ")
            append(getString(R.string.effects_package_pinned))
        }
    }

    private fun eventSummary(pkg: EffectPackage): String =
        pkg.events.joinToString(" / ")

    private fun showPackageMenu(anchor: View, pkg: EffectPackage, allowPin: Boolean) {
        val ctx = context ?: return
        val pinned = EffectStore.isPinned(ctx, pkg.id)
        PopupMenu(ctx, anchor).apply {
            if (allowPin) {
                menu.add(0, MENU_PIN, 0, if (pinned) R.string.effects_package_unpin else R.string.effects_package_pin)
            }
            menu.add(0, MENU_EXPORT, 1, R.string.effects_package_export)
            menu.add(0, MENU_DELETE, 2, R.string.effects_package_delete)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_PIN -> {
                        EffectStore.setPinned(ctx, pkg.id, !pinned)
                        rebuildPackages()
                        true
                    }
                    MENU_EXPORT -> {
                        pendingExportName = pkg.id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".fx.js"
                        pendingExportContent = EffectStore.rawJs(ctx, pkg.id).orEmpty()
                        exportLauncher.launch(pendingExportName)
                        true
                    }
                    MENU_DELETE -> {
                        MaterialAlertDialogBuilder(ctx)
                            .setTitle(R.string.effects_package_delete_confirm_title)
                            .setMessage(getString(R.string.effects_package_delete_confirm_message, pkg.name))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.effects_package_delete) { _, _ ->
                                EffectStore.delete(ctx, pkg.id)
                                rebuildPackages()
                            }
                            .show()
                        true
                    }
                    else -> false
                }
            }
        }.show()
    }

    private companion object {
        const val MENU_PIN = 1
        const val MENU_EXPORT = 2
        const val MENU_DELETE = 3
    }
}
