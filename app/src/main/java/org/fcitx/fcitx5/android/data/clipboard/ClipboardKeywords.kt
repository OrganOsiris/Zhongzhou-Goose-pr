/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.clipboard

import java.net.Inet6Address
import java.net.InetAddress
import java.util.TreeMap

/** 可提取的字串类别，顺序即展示与存储顺序。 */
enum class ClipboardKeywordType { Number, Phone, Ip, Url, Email }

/** 带原文位置的提取结果，供自动入库保留出现顺序。 */
data class ClipboardKeyword(
    val type: ClipboardKeywordType,
    val value: String,
    val start: Int,
)

/** 从复制的文字中提取数字、电话、IP、网址与电邮。 */
object ClipboardKeywords {
    const val SOURCE = "keyword"
    const val URL_TIMEOUT_MILLIS = 15_000L

    private val email = Regex("""[A-Za-z0-9.!#$%&'*+/=?^_\x60{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+""")
    private val url = Regex("""(?i)(?<![A-Za-z0-9_@])https?://[\p{L}\p{N}\[\]][^\s<>\"'，。；：！？、【】（）「」《》]*""")
    private val domain = Regex("""(?i)(?<![A-Za-z0-9_@.-])(?:[\p{L}\p{N}](?:[\p{L}\p{N}-]*[\p{L}\p{N}])?\.)+[\p{L}]{2,63}(?::[0-9]+)?(?:[/?#][^\s<>\"'，。；：！？、【】（）「」《》]*)?""")
    private val phone = Regex("""(?<![0-9])(?:\+?86[ -]?)?1[3-9][0-9][ -]?[0-9]{4}[ -]?[0-9]{4}(?![0-9])""")
    private val ipv4 = Regex("""(?<![0-9.])(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?![0-9.])""")
    private val ipv6 = Regex("""(?<![0-9A-Za-z:])[0-9A-Fa-f]*:[0-9A-Fa-f:.]+(?![0-9A-Za-z:])""")
    private val number = Regex("""(?<![0-9])[+-]?[0-9]+(?:\.[0-9]+)?(?![0-9])""")

    /** 已占用区间按起点索引，加入新匹配时只看前后相邻区间。 */
    private class OccupiedRanges {
        private val ranges = TreeMap<Int, Int>()

        fun addIfFree(start: Int, endExclusive: Int): Boolean {
            val previous = ranges.floorEntry(start)
            if (previous != null && previous.value > start) return false
            val next = ranges.ceilingEntry(start)
            if (next != null && next.key < endExclusive) return false
            ranges[start] = endExclusive
            return true
        }
    }

    /** 按原文位置返回提取结果，重复的类别和值只保留首次出现。 */
    fun extractInOrder(text: String): List<ClipboardKeyword> {
        val occupied = OccupiedRanges()
        val matches = mutableListOf<ClipboardKeyword>()

        fun collect(
            type: ClipboardKeywordType,
            pattern: Regex,
            valid: (String) -> Boolean = { true },
            transform: (String) -> String = { it },
        ) {
            pattern.findAll(text).forEach { match ->
                val start = match.range.first
                val endExclusive = match.range.last + 1
                if (valid(match.value) && occupied.addIfFree(start, endExclusive)) {
                    matches += ClipboardKeyword(type, transform(match.value), start)
                }
            }
        }

        // 显式网址优先于电邮和裸域名，长结构优先于其中的数字片段。
        collect(ClipboardKeywordType.Url, url, ::isValidUrl, ::trimUrl)
        collect(ClipboardKeywordType.Email, email)
        collect(ClipboardKeywordType.Url, domain, ::isValidUrl, ::trimUrl)
        collect(
            ClipboardKeywordType.Ip,
            ipv4,
            valid = { it.split('.').all { part -> part.toInt() <= 255 } },
        )
        collect(
            ClipboardKeywordType.Ip,
            ipv6,
            valid = {
                it.count { c -> c == ':' } >= 2 &&
                    runCatching { InetAddress.getByName(it) is Inet6Address }.getOrDefault(false)
            },
        )
        collect(ClipboardKeywordType.Phone, phone)
        collect(ClipboardKeywordType.Number, number)

        val seen = HashSet<Pair<ClipboardKeywordType, String>>()
        return matches.sortedBy { it.start }.filter { seen.add(it.type to it.value) }
    }

    /** 按类别归类返回，类别内保持原文出现顺序。 */
    fun extract(text: String): Map<ClipboardKeywordType, List<String>> {
        val result = LinkedHashMap<ClipboardKeywordType, MutableList<String>>()
        extractInOrder(text).forEach { keyword ->
            result.getOrPut(keyword.type) { mutableListOf() }.add(keyword.value)
        }
        return ClipboardKeywordType.entries.mapNotNull { type ->
            result[type]?.let { type to it.toList() }
        }.toMap()
    }

    /** 复制后 [URL_TIMEOUT_MILLIS] 内文本中的首个网址，只扫描网址规则。 */
    fun recentUrl(text: String, copiedAt: Long, now: Long): String? {
        if (now - copiedAt !in 0 until URL_TIMEOUT_MILLIS) return null
        val occupied = OccupiedRanges()
        val matches = mutableListOf<ClipboardKeyword>()
        fun collect(pattern: Regex) {
            pattern.findAll(text).forEach { match ->
                val start = match.range.first
                val endExclusive = match.range.last + 1
                if (isValidUrl(match.value) && occupied.addIfFree(start, endExclusive)) {
                    matches += ClipboardKeyword(ClipboardKeywordType.Url, trimUrl(match.value), start)
                }
            }
        }
        collect(url)
        collect(domain)
        return matches.sortedBy { it.start }.firstOrNull()?.value
    }

    private fun isValidUrl(value: String): Boolean {
        val host = value.substringAfter("://", value)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .trim('[', ']')
        return host.isNotEmpty() && host != "." && host != "www."
    }

    /** 去掉网址末尾标点，并按括号配对清掉多余的收尾括号。 */
    private fun trimUrl(value: String): String {
        var url = value.trimEnd('.', ',', ';', '!', '?', ':', 96.toChar())
        for ((open, close) in listOf('(' to ')', '[' to ']', '{' to '}')) {
            while (url.endsWith(close) && url.count { it == close } > url.count { it == open }) {
                url = url.dropLast(1)
            }
        }
        return url
    }
}
