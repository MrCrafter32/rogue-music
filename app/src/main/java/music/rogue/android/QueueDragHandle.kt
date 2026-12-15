package music.rogue.android

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun QueueDragHandle(
    index: Int,
    size: Int,
    title: String,
    list: LazyListState,
    move: (Int, Int) -> Unit,
    onTarget: (Int?) -> Unit,
) {
    val moveItem by rememberUpdatedState(move)
    val showTarget by rememberUpdatedState(onTarget)
    Box(
        Modifier.size(42.dp).semantics {
            customActions = buildList {
                if (index > 0) add(CustomAccessibilityAction("Move up") { moveItem(index, index - 1); true })
                if (index + 1 < size) add(CustomAccessibilityAction("Move down") { moveItem(index, index + 1); true })
            }
        }.pointerInput(list, index, size) {
            var position = 0f
            var target = index
            var active = false
            detectDragGesturesAfterLongPress(
                onDragStart = {
                    val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index + 1 }
                    active = row != null
                    if (row != null) position = row.offset + row.size / 2f
                    target = index
                    if (active) showTarget(target)
                },
                onDragEnd = {
                    showTarget(null)
                    if (active && target != index) moveItem(index, target)
                },
                onDragCancel = { showTarget(null) },
                onDrag = { change, drag ->
                    if (active) {
                        change.consume()
                        val layout = list.layoutInfo
                        position = (position + drag.y).coerceIn(
                            layout.viewportStartOffset.toFloat(), layout.viewportEndOffset.toFloat(),
                        )
                        val edge = 48.dp.toPx()
                        if (position < layout.viewportStartOffset + edge && drag.y < 0) {
                            list.dispatchRawDelta(drag.y)
                        } else if (position > layout.viewportEndOffset - edge && drag.y > 0) {
                            list.dispatchRawDelta(drag.y)
                        }
                        val row = list.layoutInfo.visibleItemsInfo.filter { it.index > 0 }
                            .minByOrNull { kotlin.math.abs(it.offset + it.size / 2f - position) }
                        if (row != null) {
                            target = row.index - 1
                            showTarget(target)
                        }
                    }
                },
            )
        },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Outlined.Menu, "Reorder $title", Modifier.size(20.dp)) }
}
