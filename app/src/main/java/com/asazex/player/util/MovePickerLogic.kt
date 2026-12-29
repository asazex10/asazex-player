package com.asazex.player.util

/**
 * v3.9 reference-video system, pure logic (no Android), JVM-tested:
 * selection-mode labels, the Move/Copy destination folder tree
 * (Phone Storage breadcrumb over MediaStore relative paths),
 * progress/toast wording, and the mini audio bar title.
 */
object MovePickerLogic {

    const val ROOT_LABEL = "Phone Storage"
    const val PRIVACY_LABEL = "Privacy"

    // ----- Selection mode -----

    /** Top bar title, e.g. "1 / 26 Selected". */
    fun selectionTitle(selected: Int, total: Int): String =
        "$selected / ${total.coerceAtLeast(selected)} Selected"

    fun invertSelection(selected: Set<String>, visible: List<String>): Set<String> =
        visible.filter { it !in selected }.toSet()

    /** Rename is a single-file action in the reference toolbar. */
    fun renameEnabled(selectedCount: Int): Boolean = selectedCount == 1

    // ----- Move / Copy screen -----

    fun screenTitle(mode: FileTransferLogic.Mode): String =
        if (mode == FileTransferLogic.Mode.CUT) "Move" else "Copy"

    /** Grey strip under the title: "1 item selected". */
    fun itemStrip(count: Int): String =
        if (count == 1) "1 item selected" else "$count items selected"

    fun actionButton(mode: FileTransferLogic.Mode): String =
        if (mode == FileTransferLogic.Mode.CUT) "MOVE HERE" else "COPY HERE"

    fun progressTitle(mode: FileTransferLogic.Mode): String =
        if (mode == FileTransferLogic.Mode.CUT) "Moving items" else "Copying items"

    /** 'Moving 1 item(s) from "Camera" to "Apn"' */
    fun progressMessage(
        mode: FileTransferLogic.Mode,
        count: Int,
        fromLabel: String,
        toLabel: String
    ): String {
        val verb = if (mode == FileTransferLogic.Mode.CUT) "Moving" else "Copying"
        return "$verb $count item(s) from \"$fromLabel\" to \"$toLabel\""
    }

    /** '1 Item Moved.' / '3 Items Copied.' */
    fun doneToast(mode: FileTransferLogic.Mode, count: Int): String {
        val noun = if (count == 1) "Item" else "Items"
        val verb = if (mode == FileTransferLogic.Mode.CUT) "Moved" else "Copied"
        return "$count $noun $verb."
    }

    /** Folder row subtitle: "2 folders" / "1 folder" / "No folders". */
    fun subfolderLabel(count: Int): String = when (count) {
        0 -> "No folders"
        1 -> "1 folder"
        else -> "$count folders"
    }

    // ----- Folder tree over relative paths -----

    data class FolderNode(
        val name: String,
        /** Relative path, e.g. "DCIM/Camera"; "" is Phone Storage. */
        val path: String,
        val subfolderCount: Int
    )

    private fun clean(path: String): String = path.trim().trim('/')

    private fun parts(path: String): List<String> =
        clean(path).split('/').filter { it.isNotBlank() }

    /** Every folder path implied by [paths], intermediates included. */
    fun allFolderPaths(paths: Collection<String>): Set<String> {
        val out = linkedSetOf<String>()
        for (raw in paths) {
            val segments = parts(raw)
            for (i in segments.indices) {
                out.add(segments.take(i + 1).joinToString("/"))
            }
        }
        return out
    }

    /**
     * Immediate child folders of [currentPath] ("" = Phone Storage),
     * each with its own immediate-subfolder count, sorted by name.
     */
    fun childrenOf(paths: Collection<String>, currentPath: String): List<FolderNode> {
        val all = allFolderPaths(paths)
        val current = clean(currentPath)
        val depth = if (current.isEmpty()) 0 else parts(current).size
        return all.filter { path ->
            val segments = parts(path)
            segments.size == depth + 1 &&
                (current.isEmpty() ||
                    segments.take(depth).joinToString("/")
                        .equals(current, ignoreCase = true))
        }.map { path ->
            FolderNode(
                name = parts(path).last(),
                path = path,
                subfolderCount = childrenCount(all, path)
            )
        }.sortedBy { it.name.lowercase() }
    }

    private fun childrenCount(all: Set<String>, path: String): Int {
        val depth = parts(path).size
        return all.count { candidate ->
            val segments = parts(candidate)
            segments.size == depth + 1 &&
                segments.take(depth).joinToString("/")
                    .equals(path, ignoreCase = true)
        }
    }

    fun parentPath(path: String): String =
        parts(path).dropLast(1).joinToString("/")

    fun joinPath(parent: String, name: String): String {
        val base = clean(parent)
        val leaf = clean(name)
        return if (base.isEmpty()) leaf else "$base/$leaf"
    }

    fun folderName(path: String): String =
        parts(path).lastOrNull() ?: ROOT_LABEL

    data class Crumb(val label: String, val path: String)

    /** "Phone Storage > DCIM > Camera" as tappable crumbs. */
    fun breadcrumb(path: String): List<Crumb> {
        val crumbs = mutableListOf(Crumb(ROOT_LABEL, ""))
        val segments = parts(path)
        for (i in segments.indices) {
            crumbs.add(
                Crumb(segments[i], segments.take(i + 1).joinToString("/"))
            )
        }
        return crumbs
    }

    fun breadcrumbText(path: String): String =
        breadcrumb(path).joinToString(" > ") { it.label }

    /**
     * Source-folder label for the progress dialog: the folder the
     * items came from ("Camera"), "Privacy" for vault items, or the
     * first item's folder when several are mixed.
     */
    fun sourceLabel(
        relativePaths: List<String>,
        fromVault: Boolean,
        fallback: String
    ): String {
        if (fromVault) return PRIVACY_LABEL
        val first = relativePaths.firstOrNull { it.isNotBlank() }
        return if (first != null) folderName(first) else fallback
    }

    // ----- Mini audio bar -----

    /** "Title - Artist", with Unknown for a missing artist. */
    fun miniBarTitle(title: String?, artist: String?): String {
        val cleanTitle = title?.trim().takeUnless { it.isNullOrBlank() }
            ?: "Unknown"
        val cleanArtist = artist?.trim()
            ?.takeUnless { it.isBlank() || it == "<unknown>" || it == "NS. Player" }
            ?: "Unknown"
        return "$cleanTitle - $cleanArtist"
    }

    /** Horizontal swipe distance that dismisses the mini bar. */
    fun swipeDismissed(deltaX: Float, thresholdPx: Float): Boolean =
        kotlin.math.abs(deltaX) >= thresholdPx
}
