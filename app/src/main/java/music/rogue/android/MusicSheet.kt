package music.rogue.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicSheet(
    title: String,
    close: () -> Unit,
    subtitle: String? = null,
    busy: Boolean = false,
    action: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val saving = androidx.compose.runtime.rememberUpdatedState(busy)
    val sheetTop = LocalSheetTop.current
    DisposableEffect(sheetTop) {
        onDispose { sheetTop?.floatValue = Float.POSITIVE_INFINITY }
    }
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || !saving.value }),
        shape = RoundedCornerShape(topStart = sheetRadius, topEnd = sheetRadius),
        containerColor = Color.White.copy(alpha = .075f),
        contentColor = colors.onSurface,
        scrimColor = Color.Black.copy(alpha = .28f),
        dragHandle = {
            Box(Modifier.onGloballyPositioned { sheetTop?.floatValue = it.positionInWindow().y }) {
                BottomSheetDefaults.DragHandle(Modifier.heightIn(max = 30.dp))
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                action()
                IconButton(onClick = close, enabled = !busy) { Icon(Icons.Outlined.Close, "Close") }
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
internal fun SheetOption(
    label: String,
    enabled: Boolean = true,
    detail: String? = null,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else .6f).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { icon() }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
