/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.picker

import android.content.res.ColorStateList
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doOnTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.voice.VoiceInputProviderManager
import org.fcitx.fcitx5.android.input.voice.js.JsAppDialog
import org.fcitx.fcitx5.android.input.voice.js.JsAppEditText
import org.fcitx.fcitx5.android.input.voice.js.JsAppInputConnection
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.settingsColor
import org.fcitx.fcitx5.android.utils.toast
import splitties.dimensions.dp
import timber.log.Timber

internal val SymbolCatalogType.searchHint: Int
    get() = when (this) {
        SymbolCatalogType.Symbols -> R.string.search
        SymbolCatalogType.Emoji -> R.string.symbol_panel_search_emoji
        SymbolCatalogType.Kaomoji -> R.string.symbol_panel_search_kaomoji
    }

// CLDR annotations and supplemental aliases from boomker/fcitx5-android.
private val emojiAnnotations: Map<String, List<String>> by lazy {
    runCatching {
        appContext.assets.open("bundled/symbols/emoji-search.json").bufferedReader().use {
            Json.decodeFromString<Map<String, List<String>>>(it.readText())
        }
    }.onFailure { Timber.w(it, "Failed to load emoji search annotations") }.getOrDefault(emptyMap())
}

internal fun searchCatalog(
    catalog: SymbolCatalog,
    query: String,
    annotations: Map<String, List<String>> = emptyMap()
): List<String> {
    val term = query.trim()
    if (term.isEmpty()) return emptyList()
    fun matches(value: String) = value.contains(term, ignoreCase = true)
    return buildSet {
        for (group in catalog.groups) {
            val groupMatches = group.searchNames.any(::matches)
            for (symbol in group.symbols) {
                if (groupMatches || matches(symbol) ||
                    catalog.keywords[symbol].orEmpty().any(::matches) ||
                    annotations[symbol].orEmpty().any(::matches)
                ) {
                    add(symbol)
                }
            }
        }
    }.toList()
}

/** The same IME-local editor used by clipboard search, with results from the current picker. */
internal class PickerSearch(
    private val service: FcitxInputMethodService,
    private val catalogType: SymbolCatalogType,
    private val panel: SymbolPanelUi,
    keyboardView: () -> View? = { service.inputView?.keyboardView },
    private val present: (JsAppDialog) -> Unit = { service.showDialog(it) },
    private val onClosed: () -> Unit
) {
    private val editorToken = service.editorSession.capture()
    private val connection = service.applicationInputConnection
    private var closed = false
    private var searchJob: Job? = null
    private val dialog = JsAppDialog(service, { _, _ -> }, ::close, keyboardView)
    private val dismiss: () -> Unit = { dialog.dismiss() }
    private val context = dialog.panelContext
    private val color = context.settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
    private val results = panel.createSearchResults(::pick)
    private val message = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(color)
        textSize = 14f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun hasCurrentEditor(): Boolean =
        editorToken?.isCurrent() == true && connection != null &&
            service.applicationInputConnection === connection

    private fun ownsEditor(): Boolean = !closed && service.jsAppDismiss === dismiss && hasCurrentEditor()

    fun show() {
        if (!hasCurrentEditor()) {
            dialog.dismiss()
            return
        }
        try {
            if (VoiceInputProviderManager.isActive()) VoiceInputProviderManager.stop(service)
            if (service.speechVoice.isActive()) service.speechVoice.cancel()
            service.jsAppDismiss?.invoke()
            service.finishComposing()
            service.jsAppInputConnection = JsAppInputConnection.blocked(service)
            service.jsAppDismiss = dismiss
            service.resetJsAppEditorState(rebindInputSession = true)
            val query = JsAppEditText(context).apply {
                hint = context.getString(catalogType.searchHint)
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine(true)
                filters = arrayOf(InputFilter.LengthFilter(128))
                doOnTextChanged { text, _, _, _ -> updateResults(text?.toString().orEmpty()) }
            }
            val searchBox = dialog.nativeInputBox(query).apply {
                endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
                setEndIconOnClickListener {
                    if (!ownsEditor()) return@setEndIconOnClickListener
                    service.resetJsAppEditorState(rebindInputSession = true)
                    query.setText("")
                }
            }
            val closeButton = MaterialButton(context).apply {
                contentDescription = context.getString(R.string.cancel)
                setIconResource(R.drawable.ic_baseline_arrow_back_24)
                iconTint = ColorStateList.valueOf(color)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                iconPadding = 0
                setPadding(context.dp(12), 0, context.dp(12), 0)
                insetTop = 0
                insetBottom = 0
                backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
                setOnClickListener { dialog.dismiss() }
            }
            val heading = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(closeButton, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
                addView(searchBox, LinearLayout.LayoutParams(0, -2, 1f))
            }
            val body = FrameLayout(context).apply {
                addView(results.view, FrameLayout.LayoutParams(-1, -1))
                addView(message, FrameLayout.LayoutParams(-1, -1))
            }
            dialog.setNativeContent(body, View(context).apply { visibility = View.GONE }, query, heading)
            updateResults("")
            present(dialog)
            if (!dialog.isShowing) dialog.dismiss()
        } catch (error: Exception) {
            dialog.dismiss()
            Timber.w(error, "Unable to open picker search")
            service.toast(service.getString(R.string.unknown_error))
        }
    }

    private fun updateResults(rawQuery: String) {
        searchJob?.cancel()
        if (closed) return
        if (!ownsEditor()) {
            dialog.dismiss()
            return
        }
        val query = rawQuery.trim()
        if (query.isEmpty()) {
            render(null, R.string.symbol_panel_no_recent)
            return
        }
        render(emptyList(), R.string.loading)
        searchJob = service.lifecycleScope.launch {
            val matches = withContext(Dispatchers.Default) {
                searchCatalog(results.catalog, query,
                    if (catalogType == SymbolCatalogType.Emoji) emojiAnnotations else emptyMap())
            }
            if (ownsEditor()) render(matches, R.string.symbol_panel_search_empty)
        }
    }

    private fun render(items: List<String>?, emptyMessage: Int) {
        val count = results.render(items)
        message.setText(emptyMessage)
        message.isVisible = count == 0
    }

    private fun pick(text: String) {
        if (!ownsEditor()) {
            dialog.dismiss()
            return
        }
        dialog.dismiss()
        if (hasCurrentEditor() && service.jsAppInputConnection == null) panel.commit(text)
    }

    private fun close() {
        closed = true
        searchJob?.cancel()
        if (service.jsAppDismiss === dismiss) {
            service.jsAppDismiss = null
            service.jsAppInputConnection = null
            if (hasCurrentEditor()) service.resetJsAppEditorState(rebindInputSession = true)
        }
        onClosed()
    }
}
