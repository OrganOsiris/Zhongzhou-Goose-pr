/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.utils

import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * @return all extracted files in zip file (including subdirectories)
 */
fun ZipInputStream.extract(destDir: File, maxEntries: Int = 100_000,
                           maxBytes: Long = 2L * 1024 * 1024 * 1024): List<File> {
    var entry = nextEntry
    val canonicalDest = destDir.canonicalFile
    val seen = mutableSetOf<String>()
    var entries = 0
    var totalBytes = 0L
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    val drivePrefix = Regex("^[A-Za-z]:")
    while (entry != null) {
        if (++entries > maxEntries) throw IOException("Too many files in backup.")
        val path = entry.name.replace('\\', '/')
        if (path.startsWith('/') || drivePrefix.containsMatchIn(path)) {
            throw SecurityException("Absolute path in backup.")
        }
        val file = File(destDir, path).canonicalFile
        if (!file.path.startsWith(canonicalDest.path + File.separator)) {
            throw SecurityException("Backup entry is outside the destination directory.")
        }
        if (!seen.add(file.path)) throw IOException("Duplicate path in backup.")
        if (!entry.isDirectory) {
            val parent = file.parentFile!!
            if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Unable to extract backup.")
            file.outputStream().use { output ->
                while (true) {
                    val count = read(buffer)
                    if (count < 0) break
                    totalBytes += count
                    if (totalBytes > maxBytes) throw IOException("Backup exceeds the extraction size limit.")
                    output.write(buffer, 0, count)
                }
            }
        } else {
            if (!file.isDirectory && !file.mkdirs()) throw IOException("Unable to extract backup.")
        }
        entry = nextEntry
    }
    // Return all files recursively (not just top-level)
    return destDir.walkTopDown().filter { it.isFile }.toList()
}

/**
 * Extract a backup so that its payload starts at [destDir].
 *
 * Many packers wrap the whole folder, so the archive often contains a single wrapper
 * directory. Only that case is unwrapped: mixed layouts (a root file next to a directory) and
 * several siblings keep the payload at the root, and the caller's own validation reports the
 * missing metadata instead of silently choosing a subgroup.
 *
 * @return the payload root and the files inside it
 */
fun ZipInputStream.extractSingleTopLevel(destDir: File): Pair<File, List<File>> {
    val files = extract(destDir)
    // Include empty directories, and use the normalized tree produced by the secure extractor.
    val children = destDir.listFiles() ?: throw IOException("Unable to read extracted backup.")
    val wrapper = singleTopLevelDirectory(children.mapTo(mutableSetOf()) { it.name }, children.any { it.isFile })
    return (wrapper?.let { File(destDir, it) } ?: destDir) to files
}

/**
 * Single top-level directory rule shared by every archive import.
 *
 * A packer that stores a whole folder produces one wrapper directory around the payload.
 * [topLevel] holds the first path segment of every member; [hasRootFile] is set when a regular
 * file sits directly at the archive root. Only one winner is accepted, so a mixed layout
 * (root file plus wrapper directory) or several siblings never silently picks a group.
 *
 * @return the wrapper directory name, or null when the payload already starts at the root
 */
internal fun singleTopLevelDirectory(topLevel: Set<String>, hasRootFile: Boolean): String? {
    if (hasRootFile || topLevel.size != 1) return null
    val only = topLevel.single()
    return only.takeIf { it.isNotEmpty() && it != "." && it != ".." }
}
