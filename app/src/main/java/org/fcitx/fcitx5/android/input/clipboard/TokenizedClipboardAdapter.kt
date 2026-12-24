/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.google.android.flexbox.FlexboxLayoutManager
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp

/**
 * 按“拖选起点 → 当前手指位置”的区间更新选中状态。
 *
 * [originalSelections] 记住每个被拖过的词元在本次拖选开始前是否选中，所以手指往回拖时，
 * 已经离开当前区间的词元会恢复原状态，而不是永久保留拖动途中的选中／取消结果。
 * 返回本次真正发生变化的词元下标，供调用方只刷新这些项。
 */
internal fun applyDragSelection(
    selectedIndices: MutableSet<Int>,
    originalSelections: MutableMap<Int, Boolean>,
    selectValue: Boolean,
    previousRange: IntRange?,
    currentRange: IntRange
): Set<Int> {
    currentRange.forEach { index ->
        originalSelections.putIfAbsent(index, index in selectedIndices)
    }

    val changedIndices = linkedSetOf<Int>()
    fun setSelection(index: Int, selected: Boolean) {
        val changed = if (selected) {
            selectedIndices.add(index)
        } else {
            selectedIndices.remove(index)
        }
        if (changed) changedIndices += index
    }

    previousRange?.forEach { index ->
        if (index !in currentRange) {
            setSelection(index, originalSelections[index] ?: (index in selectedIndices))
        }
    }
    currentRange.forEach { index ->
        setSelection(index, selectValue)
    }
    return changedIndices
}

class TokenizedClipboardAdapter(
    private val theme: Theme,
    private val onSelectionChanged: (selectedCount: Int, totalCount: Int) -> Unit
) : RecyclerView.Adapter<TokenizedClipboardAdapter.ViewHolder>() {

    companion object {
        private const val PAYLOAD_SELECTION = "payload_selection"
    }

    class ViewHolder(val tokenUi: TokenizedClipboardTokenUi) : RecyclerView.ViewHolder(tokenUi.root)

    private var tokens: List<ClipboardToken> = emptyList()
    private val selectedIndices = linkedSetOf<Int>()
    private var dragSelecting = false
    private var dragSelectValue = false
    private var lastDragIndex = RecyclerView.NO_POSITION
    private var dragStartIndex = RecyclerView.NO_POSITION
    private var dragActivePointerId = MotionEvent.INVALID_POINTER_ID
    private val originalDragSelections = mutableMapOf<Int, Boolean>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(TokenizedClipboardTokenUi(parent.context, theme)).apply {
            itemView.layoutParams = FlexboxLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(parent.context.dp(3), parent.context.dp(3), parent.context.dp(3), parent.context.dp(3))
            }
        }
    }

    override fun getItemCount(): Int = tokens.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        bindItem(holder, position)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_SELECTION)) {
            holder.tokenUi.setSelected(position in selectedIndices)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindItem(holder: ViewHolder, position: Int) {
        val token = tokens[position]
        holder.tokenUi.setText(token.text)
        holder.tokenUi.setSelected(position in selectedIndices)
        holder.itemView.setOnClickListener {
            if (dragSelecting) return@setOnClickListener
            toggleSelection(position)
        }
        holder.itemView.setOnLongClickListener {
            if (dragSelecting) return@setOnLongClickListener true
            beginDragSelection(position)
            true
        }
    }

    fun submitTokens(newTokens: List<ClipboardToken>) {
        tokens = newTokens
        selectedIndices.clear()
        originalDragSelections.clear()
        notifyDataSetChanged()
        dispatchSelectionChanged()
    }

    fun toggleSelectAll() {
        if (tokens.isEmpty()) return
        if (selectedIndices.size == tokens.size) {
            selectedIndices.clear()
        } else {
            selectedIndices.clear()
            selectedIndices.addAll(tokens.indices)
        }
        notifySelectionChangedForAll()
        dispatchSelectionChanged()
    }

    fun clearSelection() {
        if (selectedIndices.isEmpty()) return
        selectedIndices.clear()
        notifySelectionChangedForAll()
        dispatchSelectionChanged()
    }

    fun invertSelection() {
        if (tokens.isEmpty()) return
        val previous = selectedIndices.toSet()
        selectedIndices.clear()
        tokens.indices.forEach { index ->
            if (index !in previous) {
                selectedIndices.add(index)
            }
        }
        notifySelectionChangedForAll()
        dispatchSelectionChanged()
    }

    /**
     * Refresh only the selected/unselected visual state of every item.
     *
     * notifyDataSetChanged() made the flexbox layout manager re-measure and re-bind every
     * token, which with a few hundred tokens froze the panel on each select-all / invert /
     * clear. The payload path only calls setSelected() on the bound holders.
     */
    private fun notifySelectionChangedForAll() {
        if (tokens.isEmpty()) return
        notifyItemRangeChanged(0, tokens.size, PAYLOAD_SELECTION)
    }

    fun selectedTokens(): List<ClipboardToken> =
        selectedIndices.sorted().map { tokens[it] }

    private fun toggleSelection(index: Int) {
        if (index !in tokens.indices) return
        if (!selectedIndices.add(index)) {
            selectedIndices.remove(index)
        }
        notifySelectionChanged(index)
        dispatchSelectionChanged()
    }

    fun beginDragSelection(index: Int) {
        if (index !in tokens.indices) return
        dragSelecting = true
        dragSelectValue = index !in selectedIndices
        dragStartIndex = index
        lastDragIndex = RecyclerView.NO_POSITION
        originalDragSelections.clear()
        updateDragSelection(index)
    }

    fun updateDragSelection(index: Int) {
        if (!dragSelecting || index !in tokens.indices || index == lastDragIndex) return
        val previousRange = lastDragIndex
            .takeIf { it != RecyclerView.NO_POSITION }
            ?.let { minOf(dragStartIndex, it)..maxOf(dragStartIndex, it) }
        val currentRange = minOf(dragStartIndex, index)..maxOf(dragStartIndex, index)
        lastDragIndex = index
        val changedIndices = applyDragSelection(
            selectedIndices,
            originalDragSelections,
            dragSelectValue,
            previousRange,
            currentRange
        )
        if (changedIndices.isNotEmpty()) {
            val affectedFrom = minOf(previousRange?.first ?: currentRange.first, currentRange.first)
            val affectedTo = maxOf(previousRange?.last ?: currentRange.last, currentRange.last)
            notifyItemRangeChanged(affectedFrom, affectedTo - affectedFrom + 1, PAYLOAD_SELECTION)
            dispatchSelectionChanged()
        }
    }

    fun endDragSelection() {
        dragSelecting = false
        lastDragIndex = RecyclerView.NO_POSITION
        dragStartIndex = RecyclerView.NO_POSITION
        dragActivePointerId = MotionEvent.INVALID_POINTER_ID
        originalDragSelections.clear()
    }

    private fun dispatchSelectionChanged() {
        onSelectionChanged(selectedIndices.size, tokens.size)
    }

    fun handleRecyclerTouch(event: MotionEvent, rv: RecyclerView): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragActivePointerId = event.getPointerId(0)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragSelecting) return false
                val pointerIndex = event.findPointerIndex(dragActivePointerId)
                if (pointerIndex < 0) return false
                val view = rv.findChildViewUnder(event.getX(pointerIndex), event.getY(pointerIndex)) ?: return true
                val index = rv.getChildAdapterPosition(view)
                if (index != RecyclerView.NO_POSITION) {
                    updateDragSelection(index)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragActivePointerId = MotionEvent.INVALID_POINTER_ID
                if (dragSelecting) {
                    endDragSelection()
                    return true
                }
            }
        }
        return false
    }

    private fun notifySelectionChanged(index: Int) {
        notifyItemChanged(index, PAYLOAD_SELECTION)
    }
}
