package com.example.engine.common

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.domain.model.DocFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class BatchRenameRule(
    val prefix: String = "",
    val suffix: String = "",
    val findText: String = "",
    val replaceText: String = "",
    val addNumbering: Boolean = false,
    val startNumber: Int = 1,
    val padDigits: Int = 2,
    val preserveExtension: Boolean = true
)

data class BatchRenameCandidate(
    val id: String,
    val uri: Uri,
    val originalName: String,
    val sizeBytes: Long,
    val format: DocFormat,
    val isSelected: Boolean = true,
    val isFromTree: Boolean = false
)

data class BatchRenamePreview(
    val candidate: BatchRenameCandidate,
    val targetName: String,
    val hasChanged: Boolean,
    val hasCollisionAdjusted: Boolean
)

data class BatchRenameSummary(
    val renamedCount: Int,
    val skippedCount: Int,
    val fallbackRequiredUris: List<BatchRenameCandidate>
)

object BatchRenameEngine {

    private val illegalCharsRegex = Regex("[\\\\/:*?\"<>|\\r\\n\\t\\u0000]")

    fun sanitizeSegment(raw: String): String =
        raw.replace(illegalCharsRegex, "_").trim()

    fun splitNameAndExt(fileName: String): Pair<String, String> {
        val lastDot = fileName.lastIndexOf('.')
        return if (lastDot > 0 && lastDot < fileName.length - 1) {
            fileName.substring(0, lastDot) to fileName.substring(lastDot) // includes leading '.'
        } else {
            fileName to ""
        }
    }

    /**
     * Generates collision-free preview target names for all selected candidates.
     */
    fun buildPreviews(
        candidates: List<BatchRenameCandidate>,
        rule: BatchRenameRule,
        existingSiblingNames: Set<String> = emptySet()
    ): List<BatchRenamePreview> {
        val cleanPrefix = sanitizeSegment(rule.prefix)
        val cleanSuffix = sanitizeSegment(rule.suffix)
        val cleanReplace = sanitizeSegment(rule.replaceText)

        // Track names claimed by unselected siblings or already-assigned outputs (case-insensitive)
        val unselectedNames = candidates.filterNot { it.isSelected }.map { it.originalName.lowercase() }
        val reservedLower = (existingSiblingNames.map { it.lowercase() } + unselectedNames).toMutableSet()

        var seqNum = rule.startNumber.coerceAtLeast(0)
        val result = ArrayList<BatchRenamePreview>(candidates.size)

        for (item in candidates) {
            if (!item.isSelected) {
                result += BatchRenamePreview(
                    candidate = item,
                    targetName = item.originalName,
                    hasChanged = false,
                    hasCollisionAdjusted = false
                )
                continue
            }

            val (baseStem, ext) = if (rule.preserveExtension) {
                splitNameAndExt(item.originalName)
            } else {
                item.originalName to ""
            }

            val replacedStem = if (rule.findText.isNotEmpty()) {
                baseStem.replace(rule.findText, cleanReplace)
            } else {
                baseStem
            }

            val numberTag = if (rule.addNumbering) {
                val formatted = seqNum.toString().padStart(rule.padDigits.coerceIn(1, 5), '0')
                seqNum++
                "_$formatted"
            } else {
                ""
            }

            val combinedStem = sanitizeSegment("$cleanPrefix$replacedStem$cleanSuffix$numberTag")
                .ifBlank { "file_${seqNum++}" }

            var finalName = "$combinedStem$ext"
            var collisionAdjusted = false

            // Only treat as collision if target differs from this item's own original name or was already claimed
            val ownLower = item.originalName.lowercase()
            var candidateLower = finalName.lowercase()
            if (candidateLower in reservedLower && candidateLower != ownLower) {
                collisionAdjusted = true
                var counter = 1
                while (true) {
                    val numbered = "${combinedStem}_$counter$ext"
                    val lower = numbered.lowercase()
                    if (lower !in reservedLower || lower == ownLower) {
                        finalName = numbered
                        candidateLower = lower
                        break
                    }
                    counter++
                }
            } else if (candidateLower in reservedLower && candidateLower == ownLower) {
                // Keep own name unchanged; still reserve it so subsequent files don't collide
            }
            reservedLower += candidateLower

            result += BatchRenamePreview(
                candidate = item,
                targetName = finalName,
                hasChanged = finalName != item.originalName,
                hasCollisionAdjusted = collisionAdjusted
            )
        }
        return result
    }

    /**
     * Attempts in-place SAF rename for all changed items. Items whose provider forbids in-place rename
     * are collected in [BatchRenameSummary.fallbackRequiredUris] so the user can export renamed copies
     * into a target folder via OpenDocumentTree.
     */
    suspend fun renameInPlace(
        context: Context,
        previews: List<BatchRenamePreview>,
        onProgress: (done: Int, total: Int, currentName: String) -> Unit
    ): BatchRenameSummary = withContext(Dispatchers.IO) {
        val toRename = previews.filter { it.candidate.isSelected && it.hasChanged }
        var renamed = 0
        var skipped = 0
        val fallback = mutableListOf<BatchRenameCandidate>()

        for ((idx, item) in toRename.withIndex()) {
            coroutineContext.ensureActive()
            onProgress(idx + 1, toRename.size, item.targetName)
            val cand = item.candidate
            val success = runCatching {
                if (cand.isFromTree) {
                    val df = DocumentFile.fromTreeUri(context, cand.uri)
                        ?: DocumentFile.fromSingleUri(context, cand.uri)
                    if (df != null && df.renameTo(item.targetName)) {
                        true
                    } else {
                        DocumentsContract.renameDocument(context.contentResolver, cand.uri, item.targetName) != null
                    }
                } else {
                    val renamedUri = DocumentsContract.renameDocument(
                        context.contentResolver,
                        cand.uri,
                        item.targetName
                    )
                    renamedUri != null
                }
            }.getOrDefault(false)

            if (success) {
                renamed++
            } else {
                skipped++
                fallback += cand
            }
        }

        BatchRenameSummary(
            renamedCount = renamed,
            skippedCount = skipped,
            fallbackRequiredUris = fallback
        )
    }

    /**
     * Writes renamed copies safely into a SAF destination folder via OpenDocumentTree.
     */
    suspend fun exportRenamedCopiesToTree(
        context: Context,
        previews: List<BatchRenamePreview>,
        targetTreeUri: Uri,
        onProgress: (done: Int, total: Int, currentName: String) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val root = DocumentFile.fromTreeUri(context, targetTreeUri)
                ?: throw IllegalStateException("Cannot access destination folder")
            val selected = previews.filter { it.candidate.isSelected }
            var copied = 0
            for ((idx, item) in selected.withIndex()) {
                coroutineContext.ensureActive()
                onProgress(idx + 1, selected.size, item.targetName)
                val mime = context.contentResolver.getType(item.candidate.uri) ?: "application/octet-stream"
                root.findFile(item.targetName)?.delete()
                val outDoc = root.createFile(mime, item.targetName)
                    ?: throw IllegalStateException("Cannot create ${item.targetName}")
                context.contentResolver.openInputStream(item.candidate.uri)?.use { ins ->
                    context.contentResolver.openOutputStream(outDoc.uri)?.use { out ->
                        ins.copyTo(out, 16 * 1024)
                        out.flush()
                    } ?: throw IllegalStateException("Cannot open output stream for ${item.targetName}")
                } ?: throw IllegalStateException("Cannot read ${item.candidate.originalName}")
                copied++
            }
            copied
        }
    }
}
