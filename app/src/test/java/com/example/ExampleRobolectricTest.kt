package com.example

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.DocFormat
import com.example.engine.common.BatchRenameCandidate
import com.example.engine.common.BatchRenameEngine
import com.example.engine.common.BatchRenameRule
import com.example.engine.pdf.PdfEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class ExampleRobolectricTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `home screen displays all four DocBox action buttons and search bar`() {
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("btn_open_file").assertIsDisplayed()
        composeTestRule.onNodeWithTag("btn_scan_doc").assertIsDisplayed()
        composeTestRule.onNodeWithTag("btn_new_pdf").assertIsDisplayed()
        composeTestRule.onNodeWithTag("btn_archive").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_lazy_column")
            .performScrollToNode(hasTestTag("btn_batch_rename"))
        composeTestRule.onNodeWithTag("btn_batch_rename").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_lazy_column")
            .performScrollToNode(hasTestTag("search_recents_input"))
        composeTestRule.onNodeWithTag("search_recents_input").assertIsDisplayed()
    }

    @Test
    fun `clicking batch rename opens batch rename screen with prefix and suffix inputs`() {
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("btn_batch_rename").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("rename_prefix_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("rename_suffix_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("rename_prefix_input").performTextInput("2025_")
        composeTestRule.onNodeWithTag("rename_suffix_input").performTextInput("_final")
        composeTestRule.onNodeWithTag("rename_back_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("btn_open_file").assertIsDisplayed()
    }

    @Test
    fun `batch rename engine applies prefix suffix numbering and avoids collisions`() {
        val candidates = listOf(
            BatchRenameCandidate(
                id = "1",
                uri = Uri.parse("content://mock/report.pdf"),
                originalName = "report.pdf",
                sizeBytes = 100L,
                format = DocFormat.PDF,
                isSelected = true
            ),
            BatchRenameCandidate(
                id = "2",
                uri = Uri.parse("content://mock/backup.zip"),
                originalName = "backup.zip",
                sizeBytes = 200L,
                format = DocFormat.ZIP,
                isSelected = true
            ),
            BatchRenameCandidate(
                id = "3",
                uri = Uri.parse("content://mock/archive.7z"),
                originalName = "archive.7z",
                sizeBytes = 300L,
                format = DocFormat.SEVEN_Z,
                isSelected = false
            )
        )
        val rule = BatchRenameRule(
            prefix = "2025_",
            suffix = "_signed",
            addNumbering = true,
            startNumber = 1,
            padDigits = 2,
            preserveExtension = true
        )
        val previews = BatchRenameEngine.buildPreviews(
            candidates = candidates,
            rule = rule,
            existingSiblingNames = setOf("2025_report_signed_01.pdf")
        )

        assertEquals(3, previews.size)
        // Collides with existing sibling -> deduplicated with _1
        assertEquals("2025_report_signed_01_1.pdf", previews[0].targetName)
        assertTrue(previews[0].hasCollisionAdjusted)
        assertTrue(previews[0].hasChanged)

        // Archive keeps .zip extension after suffix & numbering
        assertEquals("2025_backup_signed_02.zip", previews[1].targetName)
        assertFalse(previews[1].hasCollisionAdjusted)
        assertTrue(previews[1].hasChanged)

        // Unselected item remains untouched
        assertEquals("archive.7z", previews[2].targetName)
        assertFalse(previews[2].hasChanged)
    }

    @Test
    fun `blank pdf creation produces valid pdf header`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val out = File(context.cacheDir, "test_blank.pdf")
        val res = PdfEngine.createBlankPdf(out)
        assertTrue(res.isSuccess)
        assertTrue(PdfEngine.validatePdf(out))
        assertEquals("DocBox", context.getString(R.string.app_name))
        out.delete()
    }
}
