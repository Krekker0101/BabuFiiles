package com.example.engine.office

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.example.domain.model.DocFormat
import com.example.engine.common.FormatHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

data class TextDocState(
    val format: DocFormat,
    val displayName: String,
    val text: String
)

sealed interface TextEditAction {
    data class ReplaceText(val newText: String) : TextEditAction
}

class TextCodeFormatHandler(private val format: DocFormat) : FormatHandler<TextDocState, TextEditAction> {

    override suspend fun open(sourceFile: File, displayName: String): Result<TextDocState> = withContext(Dispatchers.IO) {
        runCatching {
            require(sourceFile.length() <= 10L * 1024L * 1024L) { "Text file exceeds 10 MB editor limit" }
            val content = sourceFile.readText(StandardCharsets.UTF_8)
            TextDocState(format = format, displayName = displayName, text = content)
        }
    }

    override fun render(state: TextDocState): String = state.text

    override fun edit(state: TextDocState, action: TextEditAction): TextDocState = when (action) {
        is TextEditAction.ReplaceText -> state.copy(text = action.newText)
    }

    override suspend fun save(state: TextDocState, tempOutFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            tempOutFile.writeText(state.text, StandardCharsets.UTF_8)
        }
    }
}

object CodeSyntaxHighlighter {
    private val keyColor = Color(0xFF1E6FB8)
    private val stringColor = Color(0xFF2E7D32)
    private val numberColor = Color(0xFFC25900)
    private val tagColor = Color(0xFF7B1FA2)
    private val headingColor = Color(0xFF1B4965)
    private val errorColor = Color(0xFFD32F2F)
    private val warnColor = Color(0xFFE65100)

    fun highlight(text: String, format: DocFormat, isDark: Boolean): AnnotatedString {
        // Cap highlighting length for ultra-smooth typing on 2GB RAM devices
        if (text.length > 80_000) return AnnotatedString(text)

        val strCol = if (isDark) Color(0xFF81C784) else stringColor
        val keyCol = if (isDark) Color(0xFF64B5F6) else keyColor
        val numCol = if (isDark) Color(0xFFFFB74D) else numberColor
        val tagCol = if (isDark) Color(0xFFCE93D8) else tagColor
        val headCol = if (isDark) Color(0xFF8CC8F0) else headingColor
        val errCol = if (isDark) Color(0xFFEF9A9A) else errorColor
        val wrnCol = if (isDark) Color(0xFFFFCC80) else warnColor

        return buildAnnotatedString {
            append(text)
            when (format) {
                DocFormat.JSON -> {
                    Regex("\"([^\"\\\\]|\\\\.)*\"\\s*:").findAll(text).forEach {
                        addStyle(SpanStyle(color = keyCol, fontWeight = FontWeight.SemiBold), it.range.first, it.range.last + 1)
                    }
                    Regex(":\\s*\"([^\"\\\\]|\\\\.)*\"").findAll(text).forEach {
                        val qIdx = it.value.indexOf('"')
                        if (qIdx >= 0) {
                            addStyle(SpanStyle(color = strCol), it.range.first + qIdx, it.range.last + 1)
                        }
                    }
                    Regex("\\b(-?\\d+(\\.\\d+)?|true|false|null)\\b").findAll(text).forEach {
                        addStyle(SpanStyle(color = numCol), it.range.first, it.range.last + 1)
                    }
                }
                DocFormat.XML, DocFormat.HTML -> {
                    Regex("</?[a-zA-Z0-9:_-]+").findAll(text).forEach {
                        addStyle(SpanStyle(color = tagCol, fontWeight = FontWeight.SemiBold), it.range.first, it.range.last + 1)
                    }
                    Regex("\"[^\"]*\"").findAll(text).forEach {
                        addStyle(SpanStyle(color = strCol), it.range.first, it.range.last + 1)
                    }
                }
                DocFormat.MD -> {
                    Regex("(?m)^#{1,6}\\s.*$").findAll(text).forEach {
                        addStyle(SpanStyle(color = headCol, fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
                    }
                    Regex("\\*\\*[^*]+\\*\\*").findAll(text).forEach {
                        addStyle(SpanStyle(fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
                    }
                    Regex("`[^`]+`").findAll(text).forEach {
                        addStyle(SpanStyle(color = keyCol), it.range.first, it.range.last + 1)
                    }
                }
                DocFormat.CSV -> {
                    Regex("[,;]").findAll(text).forEach {
                        addStyle(SpanStyle(color = tagCol, fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
                    }
                    Regex("\\b\\d+(\\.\\d+)?\\b").findAll(text).forEach {
                        addStyle(SpanStyle(color = numCol), it.range.first, it.range.last + 1)
                    }
                }
                DocFormat.LOG -> {
                    Regex("(?i)\\b(ERROR|FATAL|EXCEPTION|CRASH)\\b").findAll(text).forEach {
                        addStyle(SpanStyle(color = errCol, fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
                    }
                    Regex("(?i)\\b(WARN|WARNING)\\b").findAll(text).forEach {
                        addStyle(SpanStyle(color = wrnCol, fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
                    }
                    Regex("(?i)\\b(INFO|DEBUG)\\b").findAll(text).forEach {
                        addStyle(SpanStyle(color = keyCol), it.range.first, it.range.last + 1)
                    }
                }
                else -> {}
            }
        }
    }
}
