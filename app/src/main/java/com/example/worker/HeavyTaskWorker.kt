package com.example.worker

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.domain.model.DocFormat
import com.example.engine.archive.ArchiveEngine
import com.example.engine.common.SafeFileOps
import java.util.UUID

/**
 * WorkManager worker for heavy background archive extraction with progress & cancellation support.
 */
class HeavyArchiveExtractWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val archiveUriStr = inputData.getString(KEY_ARCHIVE_URI) ?: return Result.failure()
        val targetTreeStr = inputData.getString(KEY_TARGET_TREE_URI) ?: return Result.failure()
        val formatName = inputData.getString(KEY_FORMAT) ?: DocFormat.ZIP.name
        val password = inputData.getString(KEY_PASSWORD)
        val selectedArray = inputData.getStringArray(KEY_SELECTED_PATHS)
        val selectedSet = selectedArray?.toSet()

        val archiveUri = Uri.parse(archiveUriStr)
        val targetTree = Uri.parse(targetTreeStr)
        val format = runCatching { DocFormat.valueOf(formatName) }.getOrDefault(DocFormat.ZIP)

        val workFile = SafeFileOps.copyUriToWorkingFile(applicationContext, archiveUri, prefix = "wk_arch_")
            .getOrElse { err ->
                return Result.failure(workDataOf(KEY_ERROR to (err.message ?: "Failed to read archive")))
            }

        return try {
            val res = ArchiveEngine.extractToDirectory(
                context = applicationContext,
                archiveFile = workFile,
                format = format,
                targetTreeUri = targetTree,
                selectedPaths = selectedSet,
                password = password
            ) { done, total, currentName ->
                setProgressAsync(
                    workDataOf(
                        KEY_PROGRESS_DONE to done,
                        KEY_PROGRESS_TOTAL to total,
                        KEY_PROGRESS_NAME to currentName
                    )
                )
            }
            res.fold(
                onSuccess = { count -> Result.success(workDataOf(KEY_EXTRACTED_COUNT to count)) },
                onFailure = { err -> Result.failure(workDataOf(KEY_ERROR to (err.message ?: "Extraction failed"))) }
            )
        } finally {
            workFile.delete()
        }
    }

    companion object {
        const val KEY_ARCHIVE_URI = "archive_uri"
        const val KEY_TARGET_TREE_URI = "target_tree_uri"
        const val KEY_FORMAT = "format"
        const val KEY_PASSWORD = "password"
        const val KEY_SELECTED_PATHS = "selected_paths"
        const val KEY_PROGRESS_DONE = "progress_done"
        const val KEY_PROGRESS_TOTAL = "progress_total"
        const val KEY_PROGRESS_NAME = "progress_name"
        const val KEY_EXTRACTED_COUNT = "extracted_count"
        const val KEY_ERROR = "error"

        fun enqueue(
            context: Context,
            archiveUri: Uri,
            targetTreeUri: Uri,
            format: DocFormat,
            password: String?,
            selectedPaths: Set<String>?
        ): UUID {
            val data: Data = workDataOf(
                KEY_ARCHIVE_URI to archiveUri.toString(),
                KEY_TARGET_TREE_URI to targetTreeUri.toString(),
                KEY_FORMAT to format.name,
                KEY_PASSWORD to password,
                KEY_SELECTED_PATHS to selectedPaths?.toTypedArray()
            )
            val req = OneTimeWorkRequestBuilder<HeavyArchiveExtractWorker>()
                .setInputData(data)
                .build()
            WorkManager.getInstance(context).enqueue(req)
            return req.id
        }
    }
}
