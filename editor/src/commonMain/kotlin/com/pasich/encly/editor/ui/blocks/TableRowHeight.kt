package com.pasich.encly.editor.ui.blocks

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints

/**
 * `height(IntrinsicSize.Min)`, held to the tallest size Compose's [Constraints] can carry: a cell with a very long text
 * asks for more, which throws. Its field then scrolls inside the row.
 */
internal fun Modifier.asTallAsTallestCell(): Modifier = layout { measurable, constraints ->
    val height = measurable.minIntrinsicHeight(constraints.maxWidth)
    val row = measurable.measure(
        Constraints.fitPrioritizingWidth(constraints.minWidth, constraints.maxWidth, height, height),
    )
    layout(row.width, row.height) { row.placeRelative(0, 0) }
}
