package com.pasich.encly.editor.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.pasich.encly.editor.EditorString
import com.pasich.encly.editor.LocalEditorStrings
import com.pasich.encly.editor.model.Block
import com.pasich.encly.editor.model.BlockType
import com.pasich.encly.editor.theme.BlockBleed
import com.pasich.encly.editor.theme.LocalEditorTheme
import com.pasich.encly.editor.ui.blocks.BlockSelectAllIme
import com.pasich.encly.editor.ui.blocks.FirstLineCenter
import com.pasich.encly.editor.ui.blocks.ReorderHandleWidth
import com.pasich.encly.editor.ui.components.EditorTooltip
import com.pasich.encly.editor.ui.components.editorInteractive

/** The test tag of the lock toggle at the end of a checklist. */
internal const val CHECKLIST_LOCK_TAG = "checklist-lock-toggle"

/** The width of the strip at a block's start (the page gutter) that a long press selects the block from. */
private val HandleWidth = 24.dp
private val GripSize = 18.dp

/** Where the grip stands in a block with no text to line it up with. */
private val GripTop = 4.dp
private val LockSize = 28.dp
private val LockMargin = 4.dp
private val HighlightInset = 8.dp
private val HighlightRadius = 8.dp
private const val HIGHLIGHT_ALPHA = 0.16f
private const val GRIP_ALPHA = 0.5f

/**
 * What goes around a block on screen, outside its own content: the highlight of a picked block, a handle in the
 * page gutter at its start (a long press picks the block; a grip marks it on the block the user works on), the
 * lock toggle at the end of a checklist the user works on, and the keyboard's Select all. While blocks are being
 * picked a touch anywhere on a block picks or lets go of it, and its text takes no touch. Nothing here changes the
 * block's layout.
 */
@Composable
internal fun BlockChrome(
    block: Block,
    controller: EditorController,
    highlights: FindHighlights,
    isLocked: Boolean,
    content: @Composable () -> Unit,
) {
    val selection = controller.selectedBlocks
    val ids by selection.ids.collectAsState()
    val picked = block.id in ids
    val picking = ids.isNotEmpty()
    val firstLine = remember { mutableIntStateOf(NO_LINE) }
    val worksOn = controller.interactedBlockId.collectAsState().value == block.id
    // Only the checklist the lock is shown on needs to know which part of it is on screen.
    val visible = remember { VisiblePart() }
    val showsLock = worksOn && !picking && !isLocked && block.isChecklist()
    BlockSelectAllIme(
        onSelectAll = controller::selectAllText,
        onCopy = { controller.copiesAcrossBlocks { copyTextRange(markdown = false) } },
        onCut = { controller.copiesAcrossBlocks { cutTextRange() } },
    ) {
        BlockLayers(
            overlay = {
                if (picking) {
                    PickOverlay(picked) { selection.toggle(block.id) }
                } else {
                    BlockHandle(worksOn, { firstLine.intValue }) { selection.select(block.id) }
                    if (showsLock) ChecklistLockToggle(block, controller, visible, highlights)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .pickedBackground(picked, MaterialTheme.colorScheme.primary.copy(alpha = HIGHLIGHT_ALPHA))
                .semantics { selected = picked }
                .readFirstLine(firstLine)
                .then(if (showsLock) Modifier.onGloballyPositioned { visible.update(it) } else Modifier),
            content = content,
        )
    }
}

/**
 * [content] with [overlay] over it, in a box of the same size: a `Box` with `matchParentSize`, except that the
 * overlay stops at the tallest size Compose's [Constraints] can hold. A block of a few thousand lines is taller, and
 * asking for its exact height throws, so the note could not be opened at all.
 */
@Composable
private fun BlockLayers(
    overlay: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(contents = listOf(content, { Box(content = overlay) }), modifier = modifier) { (body, over), constraints ->
        val placeables = body.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val width = placeables.maxOfOrNull { it.width }.let { maxOf(it ?: 0, constraints.minWidth) }
        val height = placeables.maxOfOrNull { it.height }.let { maxOf(it ?: 0, constraints.minHeight) }
        val bounds = Constraints.fitPrioritizingWidth(width, width, height, height)
        val layers = over.map { it.measure(bounds) }
        layout(width, height) {
            placeables.forEach { it.placeRelative(0, 0) }
            layers.forEach { it.placeRelative(0, 0) }
        }
    }
}

/**
 * Runs [action] on a text selection that runs across blocks, true; false (and nothing run) while there is none, so the
 * field's own copy or cut goes ahead. Taken even when [action] cannot (a locked list is in the selection): the field's
 * own selection is not what the user selected.
 */
internal inline fun EditorController.copiesAcrossBlocks(action: EditorController.() -> Boolean): Boolean =
    textRange.isCrossField.also { if (it) action() }

/**
 * The part of a block that shows in its list: where the block is placed, asked when it is needed (a lock being drawn),
 * since the block's layout does not tell when its list scrolls.
 */
internal class VisiblePart {
    private var coordinates by mutableStateOf<LayoutCoordinates?>(null)

    /** The block's place, from its layout. */
    fun update(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }

    /**
     * Where the top of a [lock] px tall button sits to end [margin] px above the visible part of the block, inside the
     * block: the bounds of the block in the window are clipped by its list, so what has scrolled out is not counted.
     */
    fun lockTop(lock: Float, margin: Float): Float {
        val placed = coordinates?.takeIf { it.isAttached } ?: return 0f
        val bottom = placed.boundsInRoot().bottom - placed.positionInRoot().y
        return lockTop(placed.size.height.toFloat(), bottom, lock, margin)
    }

    companion object {
        /** [lockTop] for a block [height] px tall that shows down to [bottom] px from its top. */
        fun lockTop(height: Float, bottom: Float, lock: Float, margin: Float): Float =
            (bottom - lock - margin).coerceIn(0f, (height - lock).coerceAtLeast(0f))
    }
}

private fun Block.isChecklist() = this is Block.ListBlock && blockType == BlockType.LIST_CHECK

private const val NO_LINE = -1

/** Keeps in [into] where the middle of the block's first line of text is ([NO_LINE] for a block without text). */
private fun Modifier.readFirstLine(into: MutableIntState): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val line = placeable[FirstLineCenter]
    into.intValue = if (line == AlignmentLine.Unspecified) NO_LINE else line
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** Draws [color] behind a picked block, a little inside the page edges. */
private fun Modifier.pickedBackground(picked: Boolean, color: Color): Modifier = if (!picked) {
    this
} else {
    drawBehind {
        val inset = HighlightInset.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, 0f),
            size = Size(size.width - 2 * inset, size.height),
            cornerRadius = CornerRadius(HighlightRadius.toPx()),
        )
    }
}

/** Covers the block while blocks are being picked: a tap picks it or lets it go; TalkBack reads its state. */
@Composable
private fun PickOverlay(picked: Boolean, onToggle: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .toggleable(
                value = picked,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            ),
    )
}

/**
 * The strip at the start of a block that a long press picks the block from; [marked] draws a grip in it, level with
 * the middle of the block's first line of text ([firstLine]), or near the top of a block without text.
 */
@Composable
private fun BlockHandle(marked: Boolean, firstLine: () -> Int, onSelect: () -> Unit) {
    Box(
        Modifier
            .width(HandleWidth)
            .fillMaxHeight()
            .pointerInput(onSelect) { detectTapGestures(onLongPress = { onSelect() }) },
    ) {
        if (marked) {
            Icon(
                LocalEditorTheme.current.icons.grip,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = GRIP_ALPHA),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset {
                        val line = firstLine()
                        val top = if (line == NO_LINE) GripTop.roundToPx() else line - GripSize.roundToPx() / 2
                        IntOffset(0, top.coerceAtLeast(0))
                    }
                    .size(GripSize),
            )
        }
    }
}

/**
 * The lock of a checklist, at the end of the visible part of its list while the user works in it, so it stays in
 * reach on a long list however it is scrolled: the same lock as the block's menu entry. It shows the state the
 * checklist is in, and a press changes it. Nothing for any other block.
 */
@Composable
private fun BoxScope.ChecklistLockToggle(
    block: Block,
    controller: EditorController,
    visible: VisiblePart,
    highlights: FindHighlights,
) {
    val checklist = (block as? Block.ListBlock)?.takeIf { it.blockType == BlockType.LIST_CHECK } ?: return
    val locked by checklist.locked.collectAsState()
    val items by checklist.items.collectAsState()
    val strings = LocalEditorStrings.current
    val icons = LocalEditorTheme.current.icons
    val colors = MaterialTheme.colorScheme
    // The list sits inside the block's page padding and bleed; the lock is measured from the chrome edge.
    val contentEndInset = LocalEditorTheme.current.spacing.m + BlockBleed
    EditorTooltip(
        label = strings.text(if (locked) EditorString.CHECKLIST_UNLOCK else EditorString.CHECKLIST_LOCK),
        // Beside the drag handle of the first item, not over it.
        modifier = Modifier
            .align(Alignment.TopEnd)
            .graphicsLayer {
                // Where the list is scrolled to is what moves the lock: it is read to be drawn again with the list.
                highlights.listScroll()
                translationY = visible.lockTop(LockSize.toPx(), LockMargin.toPx())
            }
            .padding(end = contentEndInset + if (items.size > 1 && !locked) ReorderHandleWidth else 0.dp),
    ) {
        Surface(
            onClick = { controller.toggleChecklistLock(checklist) },
            shape = CircleShape,
            color = if (locked) colors.primaryContainer else colors.surfaceContainerHigh,
            contentColor = if (locked) colors.onPrimaryContainer else colors.onSurfaceVariant,
            modifier = Modifier.editorInteractive(CircleShape).size(LockSize).testTag(CHECKLIST_LOCK_TAG),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    if (locked) icons.lock else icons.lockOpen,
                    contentDescription = strings.text(
                        if (locked) EditorString.CHECKLIST_UNLOCK else EditorString.CHECKLIST_LOCK,
                    ),
                    modifier = Modifier.size(LocalEditorTheme.current.spacing.iconSmall - 4.dp),
                )
            }
        }
    }
}
