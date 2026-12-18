package com.example.engine.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.example.domain.model.DocFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class ResolvedUriInfo(
    val uri: Uri,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val format: DocFormat
)

object SafeFileOps {
    const val MAX_OFFICE_EDIT_BYTES = 35L * 1024L * 1024L // 35 MB guard for XML/text on 2GB RAM phones
    const val MAX_GENERAL_FILE_BYTES = 180L * 1024L * 1024L // 180 MB guard

    fun resolveUriInfo(context: Context, uri: Uri): ResolvedUriInfo {
        var name: String? = null
        var size = -1L
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()

        if (uri.scheme == "content") {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIdx >= 0) name = cursor.getString(nameIdx)
                            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                        }
                    }
            }
        }
        val finalName = name
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "document"

        val format = DocFormat.fromFileNameAndMime(finalName, mime)
        return ResolvedUriInfo(
            uri = uri,
            displayName = finalName,
            mimeType = mime,
            sizeBytes = size.coerceAtLeast(0L),
            format = format
        )
    }

    fun tryTakePersistablePermission(context: Context, uri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }.onFailure {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    suspend fun copyUriToWorkingFile(
        context: Context,
        uri: Uri,
        prefix: String = "work_",
        suffix: String = ".tmp",
        maxBytes: Long = MAX_GENERAL_FILE_BYTES
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val outDir = File(context.cacheDir, "working").apply { mkdirs() }
            val outFile = File.createTempFile(prefix, suffix, outDir)
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot open input stream for URI")

            var totalCopied = 0L
            input.use { ins ->
                FileOutputStream(outFile).use { outs ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = ins.read(buffer)
                        if (read == -1) break
                        totalCopied += read
                        if (totalCopied > maxBytes) {
                            outFile.delete()
                            throw IllegalStateException("File exceeds safe memory limit (${maxBytes / (1024 * 1024)} MB)")
                        }
                        outs.write(buffer, 0, read)
                    }
                    outs.flush()
                }
            }
            if (outFile.length() == 0L && totalCopied == 0L) {
                // Allow empty text files, caller validates format-specific headers
            }
            outFile
        }
    }

    /**
     * Writes verified tempFile to a target SAF Uri safely without corrupting original on error.
     */
    suspend fun atomicWriteTempToUri(
        context: Context,
        tempFile: File,
        targetUri: Uri,
        validator: (File) -> Boolean = { it.exists() }
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(validator(tempFile)) { "Output verification failed; original file left untouched." }
            val resolver = context.contentResolver
            val stream = runCatching { resolver.openOutputStream(targetUri, "wt") }.getOrNull()
                ?: resolver.openOutputStream(targetUri, "w")
                ?: throw IllegalStateException("Destination is read-only or unavailable")

            stream.use { out ->
                FileInputStream(tempFile).use { ins ->
                    ins.copyTo(out, bufferSize = 16 * 1024)
                }
                out.flush()
            }
        }
    }

    /**
     * Safely replaces local targetFile with verified tempFile.
     */
    fun atomicReplaceLocalFile(tempFile: File, targetFile: File, validator: (File) -> Boolean = { it.exists() && it.length() > 0 }): Boolean {
        if (!validator(tempFile)) return false
        val backup = File(targetFile.parentFile, "${targetFile.name}.bak")
        if (targetFile.exists()) {
            targetFile.copyTo(backup, overwrite = true)
        }
        return try {
            tempFile.copyTo(targetFile, overwrite = true)
            backup.delete()
            true
        } catch (_: Throwable) {
            if (backup.exists()) {
                backup.copyTo(targetFile, overwrite = true)
                backup.delete()
            }
            false
        }
    }

    fun openInExternalApp(context: Context, uri: Uri?, localFile: File?, fileName: String, mimeType: String?): Boolean {
        return runCatching {
            val shareUri = when {
                localFile != null && localFile.exists() -> {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", localFile)
                }
                uri != null -> uri
                else -> return false
            }
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val resolvedMime = mimeType
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "*/*"

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(shareUri, resolvedMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, fileName).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun createLocalDocFile(context: Context, fileName: String): File {
        val docsDir = File(context.filesDir, "documents").apply { mkdirs() }
        val sanitized = fileName.replace(Regex("[^a-zA-Z0-9а-яА-ЯёЁғӣқӯҳҷҒӢҚӮҲҶ._-]"), "_")
        return File(docsDir, sanitized)
    }

    fun getUriForLocalFile(context: Context, file: File): Uri {
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }
}
