package com.example.engine.archive

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.domain.model.ArchiveEntryItem
import com.example.domain.model.DocFormat
import com.example.engine.common.SafeFileOps
import com.github.junrar.Archive
import com.github.junrar.exception.RarException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlin.coroutines.coroutineContext

class SecurityBlockedException(message: String) : SecurityException(message)
class PasswordRequiredException(message: String = "Password required") : Exception(message)
class UnsupportedRar5Exception(message: String = "RAR5 format is not supported by embedded offline engine (RAR4 only)") : Exception(message)

object ArchiveEngine {
    const val MAX_UNCOMPRESSED_BYTES = 250L * 1024L * 1024L
    const val MAX_ENTRIES = 10_000
    const val MAX_COMPRESSION_RATIO = 120.0

    /**
     * Validates archive entry paths against Zip Slip (../, leading /, Windows drive letters, NUL bytes).
     */
    fun validateSafeRelativePath(rawEntryName: String): String {
        val normalized = rawEntryName.replace('\\', '/').trim()
        if (normalized.isEmpty() || normalized.contains('\u0000')) {
            throw SecurityBlockedException("Invalid archive entry path")
        }
        if (normalized.startsWith("/") || (normalized.length >= 2 && normalized[1] == ':')) {
            throw SecurityBlockedException("Blocked absolute path in archive: $rawEntryName")
        }
        val segments = normalized.split('/').filter { it.isNotEmpty() }
        for (seg in segments) {
            if (seg == ".." || seg == ".") {
                throw SecurityBlockedException("Blocked Zip Slip traversal path: $rawEntryName")
            }
        }
        return segments.joinToString("/")
    }

    fun checkZipBombLimits(entryCount: Int, totalDeclaredBytes: Long, entryCompressed: Long, entryUncompressed: Long) {
        if (entryCount > MAX_ENTRIES) {
            throw SecurityBlockedException("Archive exceeds maximum entry count ($MAX_ENTRIES)")
        }
        if (totalDeclaredBytes > MAX_UNCOMPRESSED_BYTES || entryUncompressed > MAX_UNCOMPRESSED_BYTES) {
            throw SecurityBlockedException("Archive exceeds safe uncompressed limit (250 MB)")
        }
        if (entryCompressed > 1024L && entryUncompressed > 0L) {
            val ratio = entryUncompressed.toDouble() / entryCompressed.toDouble()
            if (ratio > MAX_COMPRESSION_RATIO) {
                throw SecurityBlockedException("Suspicious compression ratio (${ratio.toInt()}x) — possible zip bomb")
            }
        }
    }

    private fun isRar5(file: File): Boolean {
        if (file.length() < 8) return false
        val sig = ByteArray(8)
        file.inputStream().use { it.read(sig) }
        val rar5Magic = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
        return sig.contentEquals(rar5Magic)
    }

    suspend fun listEntries(
        file: File,
        format: DocFormat,
        password: String? = null
    ): Result<List<ArchiveEntryItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val items = mutableListOf<ArchiveEntryItem>()
            var totalBytes = 0L

            when (format) {
                DocFormat.ZIP -> {
                    val zip = ZipFile(file)
                    zip.charset = StandardCharsets.UTF_8
                    if (!password.isNullOrEmpty()) zip.setPassword(password.toCharArray())
                    val headers = zip.fileHeaders
                    for ((idx, h) in headers.withIndex()) {
                        coroutineContext.ensureActive()
                        val safePath = validateSafeRelativePath(h.fileName)
                        if (safePath.isEmpty()) continue
                        totalBytes += h.uncompressedSize.coerceAtLeast(0L)
                        checkZipBombLimits(idx + 1, totalBytes, h.compressedSize.coerceAtLeast(0L), h.uncompressedSize.coerceAtLeast(0L))
                        items += ArchiveEntryItem(
                            fullPath = safePath,
                            name = safePath.substringAfterLast('/'),
                            isDirectory = h.isDirectory,
                            sizeBytes = h.uncompressedSize.coerceAtLeast(0L),
                            compressedSizeBytes = h.compressedSize.coerceAtLeast(0L),
                            isEncrypted = h.isEncrypted,
                            lastModified = h.lastModifiedTimeEpoch
                        )
                    }
                }

                DocFormat.SEVEN_Z -> {
                    val builder = SevenZFile.builder().setFile(file)
                    if (!password.isNullOrEmpty()) builder.setPassword(password.toCharArray())
                    builder.get().use { sz ->
                        var count = 0
                        while (true) {
                            coroutineContext.ensureActive()
                            val entry = sz.nextEntry ?: break
                            count++
                            val safePath = validateSafeRelativePath(entry.name)
                            if (safePath.isEmpty()) continue
                            val size = entry.size.coerceAtLeast(0L)
                            totalBytes += size
                            checkZipBombLimits(count, totalBytes, size, size)
                            items += ArchiveEntryItem(
                                fullPath = safePath,
                                name = safePath.substringAfterLast('/'),
                                isDirectory = entry.isDirectory,
                                sizeBytes = size,
                                compressedSizeBytes = size,
                                isEncrypted = false,
                                lastModified = runCatching { entry.lastModifiedDate.time }.getOrDefault(0L)
                            )
                        }
                    }
                }

                DocFormat.RAR -> {
                    if (isRar5(file)) throw UnsupportedRar5Exception()
                    try {
                        val archive = if (password.isNullOrEmpty()) Archive(file) else Archive(file, password)
                        archive.use { rar ->
                            var count = 0
                            for (fh in rar.fileHeaders) {
                                coroutineContext.ensureActive()
                                count++
                                val safePath = validateSafeRelativePath(fh.fileName)
                                if (safePath.isEmpty()) continue
                                val uncomp = fh.fullUnpackSize.coerceAtLeast(0L)
                                val comp = fh.fullPackSize.coerceAtLeast(0L)
                                totalBytes += uncomp
                                checkZipBombLimits(count, totalBytes, comp, uncomp)
                                items += ArchiveEntryItem(
                                    fullPath = safePath,
                                    name = safePath.substringAfterLast('/'),
                                    isDirectory = fh.isDirectory,
                                    sizeBytes = uncomp,
                                    compressedSizeBytes = comp,
                                    isEncrypted = fh.isEncrypted,
                                    lastModified = fh.mTime?.time ?: 0L
                                )
                            }
                        }
                    } catch (e: RarException) {
                        throw IllegalStateException("RAR4 error: ${e.message}", e)
                    }
                }

                else -> throw IllegalArgumentException("Unsupported archive format")
            }
            items.sortedWith(compareBy<ArchiveEntryItem> { !it.isDirectory }.thenBy { it.fullPath.lowercase() })
        }
    }

    /**
     * Safely extracts selected (or all) entries into a local staging folder or SAF tree Uri,
     * enforcing Zip Slip and streaming byte-count Zip Bomb guards.
     */
    suspend fun extractToDirectory(
        context: Context,
        archiveFile: File,
        format: DocFormat,
        targetTreeUri: Uri,
        selectedPaths: Set<String>?,
        password: String?,
        onProgress: (done: Int, total: Int, currentName: String) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, targetTreeUri)
                ?: throw IllegalStateException("Cannot access selected output folder")

            val stageDir = File(context.cacheDir, "extract_${System.currentTimeMillis()}").apply { mkdirs() }
            try {
                val extractedFiles = extractToLocalDir(
                    archiveFile = archiveFile,
                    format = format,
                    destDir = stageDir,
                    selectedPaths = selectedPaths,
                    password = password,
                    onProgress = onProgress
                ).getOrThrow()

                // Copy staged safe files into SAF DocumentFile tree
                var copied = 0
                for (localFile in extractedFiles) {
                    coroutineContext.ensureActive()
                    val rel = localFile.relativeTo(stageDir).invariantSeparatorsPath
                    val parts = rel.split('/').filter { it.isNotEmpty() }
                    var curDir = rootDoc
                    for (dirName in parts.dropLast(1)) {
                        curDir = curDir.findFile(dirName)?.takeIf { it.isDirectory }
                            ?: curDir.createDirectory(dirName)
                            ?: throw IllegalStateException("Cannot create folder $dirName")
                    }
                    val fileName = parts.last()
                    curDir.findFile(fileName)?.delete()
                    val outDoc = curDir.createFile("application/octet-stream", fileName)
                        ?: throw IllegalStateException("Cannot create file $fileName")
                    context.contentResolver.openOutputStream(outDoc.uri)?.use { out ->
                        FileInputStream(localFile).use { ins -> ins.copyTo(out, 16 * 1024) }
                    } ?: throw IllegalStateException("Cannot write $fileName")
                    copied++
                }
                copied
            } finally {
                stageDir.deleteRecursively()
            }
        }
    }

    /**
     * Core safe extraction to a local directory (also directly testable in Robolectric/JUnit!).
     */
    suspend fun extractToLocalDir(
        archiveFile: File,
        format: DocFormat,
        destDir: File,
        selectedPaths: Set<String>?,
        password: String?,
        onProgress: (done: Int, total: Int, currentName: String) -> Unit = { _, _, _ -> }
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runCatching {
            val canonicalRoot = destDir.canonicalFile
            val outFiles = mutableListOf<File>()
            var totalActualBytes = 0L

            fun shouldExtract(safePath: String): Boolean {
                if (selectedPaths == null) return true
                return selectedPaths.any { sel -> safePath == sel || safePath.startsWith("$sel/") }
            }

            fun resolveSafeTarget(safePath: String): File {
                val target = File(canonicalRoot, safePath).canonicalFile
                val rootPath = canonicalRoot.path + File.separator
                if (target.path != canonicalRoot.path && !target.path.startsWith(rootPath)) {
                    throw SecurityBlockedException("Zip Slip blocked: $safePath")
                }
                return target
            }

            fun copyBounded(input: InputStream, outFile: File) {
                outFile.parentFile?.mkdirs()
                FileOutputStream(outFile).use { fos ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        totalActualBytes += n
                        if (totalActualBytes > MAX_UNCOMPRESSED_BYTES) {
                            throw SecurityBlockedException("Zip bomb guard: exceeded 250 MB during extraction")
                        }
                        fos.write(buf, 0, n)
                    }
                    fos.flush()
                }
            }

            when (format) {
                DocFormat.ZIP -> {
                    val zip = ZipFile(archiveFile)
                    zip.charset = StandardCharsets.UTF_8
                    if (!password.isNullOrEmpty()) zip.setPassword(password.toCharArray())
                    val headers = zip.fileHeaders.filter { !it.isDirectory }
                    val targets = headers.filter {
                        val safe = validateSafeRelativePath(it.fileName)
                        safe.isNotEmpty() && shouldExtract(safe)
                    }
                    for ((idx, h) in targets.withIndex()) {
                        coroutineContext.ensureActive()
                        val safePath = validateSafeRelativePath(h.fileName)
                        if (h.isEncrypted && password.isNullOrEmpty()) {
                            throw PasswordRequiredException()
                        }
                        checkZipBombLimits(idx + 1, totalActualBytes + h.uncompressedSize.coerceAtLeast(0L), h.compressedSize.coerceAtLeast(0L), h.uncompressedSize.coerceAtLeast(0L))
                        onProgress(idx + 1, targets.size, safePath)
                        val outFile = resolveSafeTarget(safePath)
                        try {
                            zip.getInputStream(h).use { ins -> copyBounded(ins, outFile) }
                        } catch (ze: ZipException) {
                            if (ze.type == ZipException.Type.WRONG_PASSWORD || ze.message?.contains("password", ignoreCase = true) == true) {
                                throw PasswordRequiredException("Wrong or missing password")
                            }
                            throw ze
                        }
                        outFiles += outFile
                    }
                }

                DocFormat.SEVEN_Z -> {
                    val builder = SevenZFile.builder().setFile(archiveFile)
                    if (!password.isNullOrEmpty()) builder.setPassword(password.toCharArray())
                    builder.get().use { sz ->
                        var count = 0
                        while (true) {
                            coroutineContext.ensureActive()
                            val entry = sz.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val safePath = validateSafeRelativePath(entry.name)
                            if (safePath.isEmpty() || !shouldExtract(safePath)) continue
                            count++
                            checkZipBombLimits(count, totalActualBytes + entry.size.coerceAtLeast(0L), entry.size.coerceAtLeast(0L), entry.size.coerceAtLeast(0L))
                            onProgress(count, count, safePath)
                            val outFile = resolveSafeTarget(safePath)
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val n = sz.read(buf)
                                    if (n <= 0) break
                                    totalActualBytes += n
                                    if (totalActualBytes > MAX_UNCOMPRESSED_BYTES) {
                                        throw SecurityBlockedException("Zip bomb guard: exceeded 250 MB")
                                    }
                                    fos.write(buf, 0, n)
                                }
                            }
                            outFiles += outFile
                        }
                    }
                }

                DocFormat.RAR -> {
                    if (isRar5(archiveFile)) throw UnsupportedRar5Exception()
                    val rar = if (password.isNullOrEmpty()) Archive(archiveFile) else Archive(archiveFile, password)
                    rar.use { archive ->
                        val headers = archive.fileHeaders.filter { !it.isDirectory }
                        val targets = headers.filter {
                            val safe = validateSafeRelativePath(it.fileName)
                            safe.isNotEmpty() && shouldExtract(safe)
                        }
                        for ((idx, fh) in targets.withIndex()) {
                            coroutineContext.ensureActive()
                            val safePath = validateSafeRelativePath(fh.fileName)
                            if (fh.isEncrypted && password.isNullOrEmpty()) throw PasswordRequiredException()
                            checkZipBombLimits(idx + 1, totalActualBytes + fh.fullUnpackSize.coerceAtLeast(0L), fh.fullPackSize.coerceAtLeast(0L), fh.fullUnpackSize.coerceAtLeast(0L))
                            onProgress(idx + 1, targets.size, safePath)
                            val outFile = resolveSafeTarget(safePath)
                            archive.getInputStream(fh).use { ins -> copyBounded(ins, outFile) }
                            outFiles += outFile
                        }
                    }
                }

                else -> throw IllegalArgumentException("Unsupported archive format")
            }

            outFiles
        }
    }

    suspend fun createZipFromUris(
        context: Context,
        sourceUris: List<Uri>,
        destinationZipUri: Uri,
        aesPassword: String?,
        onProgress: (done: Int, total: Int, name: String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(sourceUris.isNotEmpty()) { "No files selected" }
            val tempDir = File(context.cacheDir, "zip_create_${System.currentTimeMillis()}").apply { mkdirs() }
            val outZipTemp = File(tempDir, "output.zip")
            try {
                val zipFile = ZipFile(outZipTemp)
                zipFile.charset = StandardCharsets.UTF_8
                if (!aesPassword.isNullOrEmpty()) {
                    zipFile.setPassword(aesPassword.toCharArray())
                }

                val params = ZipParameters().apply {
                    if (!aesPassword.isNullOrEmpty()) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    }
                }

                val usedNames = mutableSetOf<String>()
                for ((idx, uri) in sourceUris.withIndex()) {
                    coroutineContext.ensureActive()
                    val info = SafeFileOps.resolveUriInfo(context, uri)
                    var fileName = info.displayName
                    if (!usedNames.add(fileName)) {
                        fileName = "${idx + 1}_$fileName"
                        usedNames.add(fileName)
                    }
                    onProgress(idx + 1, sourceUris.size, fileName)

                    val localCopy = SafeFileOps.copyUriToWorkingFile(context, uri, prefix = "zipin_", suffix = "_$fileName")
                        .getOrThrow()
                    try {
                        val p = ZipParameters(params).apply { fileNameInZip = fileName }
                        zipFile.addFile(localCopy, p)
                    } finally {
                        localCopy.delete()
                    }
                }

                SafeFileOps.atomicWriteTempToUri(
                    context = context,
                    tempFile = outZipTemp,
                    targetUri = destinationZipUri,
                    validator = { it.exists() && it.length() > 0 && ZipFile(it).isValidZipFile }
                ).getOrThrow()
            } finally {
                tempDir.deleteRecursively()
            }
        }
    }
}
