package com.pasich.encly.presentation.dialogs

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.pasich.encly.core.resources.Res
import com.pasich.encly.core.resources.save
import com.pasich.encly.data.model.Task
import com.pasich.encly.presentation.dialogs.tasks.AddTaskDialog
import com.pasich.encly.presentation.viewmodel.SubtaskDraft
import com.pasich.encly.ui.screens.ComposeScreenTest
import com.pasich.encly.ui.theme.LocalWidthClass
import com.pasich.encly.ui.theme.WidthClass
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

/**
 * The task sheet as a wide window shows it (a tablet): a dialog, which scrolls as a whole. A scroll of the sheet's
 * own inside it is measured with no height limit, and Compose throws.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Config(qualifiers = "w1280dp-h800dp-xhdpi")
class AddTaskDialogWideTest : ComposeScreenTest() {
    private val edited = mutableListOf<String>()

    private fun show(width: WidthClass, subtasks: Int) {
        setScreen {
            CompositionLocalProvider(LocalWidthClass provides width) {
                AddTaskDialog(
                    onDismiss = {},
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                    onAddTask = { _, _, _, _ -> },
                    editTask = Task(id = 1, title = "Pack"),
                    onEditTask = { _, title, _, _, _ -> edited += title },
                    editSubtasks = List(subtasks) { SubtaskDraft(key = it.toLong(), title = "Item $it") },
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun aMediumWindowOpensATask() {
        show(WidthClass.Medium, subtasks = 0)

        rule.onNodeWithTag(SHEET_DIALOG_TAG).assertIsDisplayed()
        rule.onNodeWithText("Pack").assertIsDisplayed()
    }

    @Test
    fun anExpandedWindowScrollsALongTaskToItsButtons() {
        show(WidthClass.Expanded, subtasks = 40)

        rule.onNodeWithText(str(Res.string.save)).performScrollTo().performClick()
        rule.waitForIdle()

        assertEquals(listOf("Pack"), edited)
    }
}
