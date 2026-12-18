package com.example.domain.model

import androidx.compose.ui.graphics.Color
import com.example.ui.theme.*
import kotlinx.serialization.Serializable

enum class DocFormat(
    val shortLabel: String,
    val badgeColor: Color,
    val isEditable: Boolean,
    val isArchive: Boolean = false
) {
    PDF("PDF", BadgePdf, isEditable = true),
    DOCX("DOCX", BadgeDocx, isEditable = true),
    XLSX("XLSX", BadgeXlsx, isEditable = true),
    PPTX("PPTX", BadgePptx, isEditable = true),
    TXT("TXT", BadgeText, isEditable = true),
    MD("MD", BadgeText, isEditable = true),
    CSV("CSV", BadgeXlsx, isEditable = true),
    JSON("JSON", BadgeText, isEditable = true),
    XML("XML", BadgeText, isEditable = true),
    HTML("HTML", BadgeText, isEditable = true),
    LOG("LOG", BadgeText, isEditable = true),
    ZIP("ZIP", BadgeArchive, isEditable = true, isArchive = true),
    SEVEN_Z("7Z", BadgeArchive, isEditable = false, isArchive = true),
    RAR("RAR", BadgeArchive, isEditable = false, isArchive = true),
    IMAGE("IMG", BadgeImage, isEditable = true),
    LEGACY_DOC("DOC", BadgeLegacy, isEditable = false),
    LEGACY_XLS("XLS", BadgeLegacy, isEditable = false),
    LEGACY_PPT("PPT", BadgeLegacy, isEditable = false),
    UNKNOWN("FILE", BadgeText, isEditable = false);

    val isTextCode: Boolean
        get() = this in setOf(TXT, MD, CSV, JSON, XML, HTML, LOG)

    val isLegacyOffice: Boolean
        get() = this in setOf(LEGACY_DOC, LEGACY_XLS, LEGACY_PPT)

    companion object {
        fun fromFileNameAndMime(fileName: String?, mimeType: String?): DocFormat {
            val ext = fileName?.substringAfterLast('.', "")?.lowercase()?.trim().orEmpty()
            when (ext) {
                "pdf" -> return PDF
                "docx" -> return DOCX
                "xlsx" -> return XLSX
                "pptx" -> return PPTX
                "txt" -> return TXT
                "md", "markdown" -> return MD
                "csv" -> return CSV
                "json" -> return JSON
                "xml" -> return XML
                "html", "htm" -> return HTML
                "log" -> return LOG
                "zip" -> return ZIP
                "7z" -> return SEVEN_Z
                "rar" -> return RAR
                "jpg", "jpeg", "png", "webp" -> return IMAGE
                "doc" -> return LEGACY_DOC
                "xls" -> return LEGACY_XLS
                "ppt" -> return LEGACY_PPT
            }
            val mime = mimeType?.lowercase().orEmpty()
            return when {
                mime == "application/pdf" -> PDF
                mime.contains("wordprocessingml") -> DOCX
                mime.contains("spreadsheetml") -> XLSX
                mime.contains("presentationml") -> PPTX
                mime == "application/msword" -> LEGACY_DOC
                mime == "application/vnd.ms-excel" -> LEGACY_XLS
                mime == "application/vnd.ms-powerpoint" -> LEGACY_PPT
                mime.contains("zip") -> ZIP
                mime.contains("7z") -> SEVEN_Z
                mime.contains("rar") -> RAR
                mime == "application/json" -> JSON
                mime == "application/xml" || mime == "text/xml" -> XML
                mime == "text/html" -> HTML
                mime == "text/csv" -> CSV
                mime == "text/markdown" -> MD
                mime.startsWith("text/") -> TXT
                mime.startsWith("image/") -> IMAGE
                else -> UNKNOWN
            }
        }
    }
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class AppLanguage(val code: String, val nativeLabel: String) {
    RU("ru", "Русский"),
    TG("tg", "Тоҷикӣ"),
    EN("en", "English")
}

enum class ScannerPageSize(val label: String, val widthPt: Float, val heightPt: Float, val aspectRatio: Float) {
    A4("A4", 595.28f, 841.89f, 595.28f / 841.89f),
    A5("A5", 419.53f, 595.28f, 419.53f / 595.28f),
    LETTER("Letter", 612f, 792f, 612f / 792f),
    RECEIPT("Чек / Receipt", 226.77f, 680f, 226.77f / 680f),
    ID_CARD("ID / Паспорт", 242.65f, 153f, 242.65f / 153f),
    AUTO("Auto Frame", 595.28f, 841.89f, 0.707f)
}

enum class ScanFilter {
    COLOR,
    GRAYSCALE,
    BW_COPY,
    ENHANCE_TEXT
}

data class NormPoint(val x: Float, val y: Float)

data class NormalizedQuad(
    val topLeft: NormPoint,
    val topRight: NormPoint,
    val bottomRight: NormPoint,
    val bottomLeft: NormPoint
) {
    fun asList(): List<NormPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    companion object {
        fun defaultInset(inset: Float = 0.1f): NormalizedQuad = NormalizedQuad(
            topLeft = NormPoint(inset, inset),
            topRight = NormPoint(1f - inset, inset),
            bottomRight = NormPoint(1f - inset, 1f - inset),
            bottomLeft = NormPoint(inset, 1f - inset)
        )
    }
}

data class ScannedPage(
    val id: String,
    val rawImagePath: String,
    val processedImagePath: String,
    val quad: NormalizedQuad,
    val rotationDegrees: Int = 0,
    val filter: ScanFilter = ScanFilter.ENHANCE_TEXT,
    val detectedSize: ScannerPageSize = ScannerPageSize.A4
)

data class ArchiveEntryItem(
    val fullPath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val compressedSizeBytes: Long,
    val isEncrypted: Boolean,
    val lastModified: Long
)

@Serializable
sealed interface AppRoute {
    @Serializable
    data object Home : AppRoute

    @Serializable
    data class PdfViewer(val uriString: String, val displayName: String) : AppRoute

    @Serializable
    data object Scanner : AppRoute

    @Serializable
    data class ArchiveBrowser(val uriString: String = "", val displayName: String = "") : AppRoute

    @Serializable
    data class OfficeEditor(val uriString: String, val displayName: String, val formatName: String) : AppRoute

    @Serializable
    data object Licenses : AppRoute

    @Serializable
    data object BatchRename : AppRoute
}
