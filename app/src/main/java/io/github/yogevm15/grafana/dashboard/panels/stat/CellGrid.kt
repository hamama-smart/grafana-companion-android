package io.github.yogevm15.grafana.dashboard.panels.stat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.max

/** How many values stand next to each other, and how big each cell is. */
internal class GridShape(val columns: Int, val rows: Int, val width: Dp, val height: Dp, /** Some rows are out of sight. */ val scrolls: Boolean)

internal fun gridShape(count: Int, columns: Int, width: Dp, height: Dp, gap: Dp, minHeight: Dp): GridShape {
    val rows = (count + columns - 1) / columns
    val whole = (height - gap * (rows - 1)) / rows
    val scrolls = whole < minHeight && rows > 1
    val each = (width - gap * (columns - 1)) / columns
    val rowHeight = (if (scrolls) peekingHeight(height, minHeight, gap) else whole).coerceAtLeast(0.dp)
    return GridShape(columns, rows, each.coerceAtLeast(0.dp), rowHeight, scrolls)
}

/** At least [least] for each row, and as much more as lets half a row show at the bottom, as a sign that there is more. */
private fun peekingHeight(height: Dp, least: Dp, gap: Dp): Dp {
    val whole = floor((height - least * PEEK) / (least + gap)).coerceAtLeast(1f)
    return ((height - gap * whole) / (whole + PEEK)).coerceIn(least, least * 1.6f)
}

private const val PEEK = 0.55f

/** The shape for which [score] is highest. Only looks at as many columns as can make sense. */
internal inline fun bestGrid(
    count: Int, width: Dp, height: Dp, gap: Dp, minWidth: Dp, minHeight: (columns: Int) -> Dp, score: (GridShape) -> Float,
): GridShape {
    val most = max(1, ((width + gap) / (minWidth + gap)).toInt()).coerceAtMost(count)
    return (1..most).map { gridShape(count, it, width, height, gap, minHeight(it)) }.maxBy { shape ->
        val holes = shape.columns * shape.rows - count
        score(shape) * (1f - 0.25f * holes / shape.columns) *
            // Better a little smaller than out of sight.
            if (shape.scrolls) 0.7f * (height / ((shape.height + gap) * shape.rows)).coerceAtMost(1f) else 1f
    }
}

/** Cells in rows. When there are more rows than fit they scroll, and the page goes on scrolling at the end. */
@Composable
internal fun CellGrid(
    count: Int, shape: GridShape, gap: Dp, modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(),
    /** Makes the cells of a last row with fewer of them wider, instead of centering them. */
    stretchLast: Boolean = false,
    cell: @Composable (index: Int, modifier: Modifier) -> Unit,
) {
    val row = @Composable { r: Int ->
        val cells = r * shape.columns until minOf(count, (r + 1) * shape.columns)
        Row(Modifier.fillMaxWidth().height(shape.height), Arrangement.spacedBy(gap, Alignment.CenterHorizontally)) {
            cells.forEach { cell(it, (if (stretchLast) Modifier.weight(1f) else Modifier.width(shape.width)).height(shape.height)) }
        }
    }
    if (shape.scrolls) {
        LazyColumn(modifier.fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(gap)) {
            items(shape.rows) { row(it) }
        }
    } else {
        Column(modifier.fillMaxSize().padding(padding), Arrangement.spacedBy(gap, Alignment.CenterVertically)) { repeat(shape.rows) { row(it) } }
    }
}
