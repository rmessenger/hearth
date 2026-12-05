@file:OptIn(ExperimentalMaterial3Api::class)
package dev.hearth.audio

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
internal fun BookListSheet(title: String, bookTitle: String, scroll: LazyListState, dismiss: () -> Unit,
    seek: (Int, Long) -> Unit, bottomClearance: Dp = 0.dp,
    listModifier: Modifier = Modifier, overlay: @Composable () -> Unit = {}, content: LazyListScope.(select: (Int, Long) -> Unit) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var touchingList by remember { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    val select: (Int, Long) -> Unit = { track, position ->
        if (!closing) {
            closing = true
            seek(track, position)
            scope.launch {
                try {
                    sheet.hide()
                    if (!sheet.isVisible) dismiss()
                } finally {
                    closing = false
                }
            }
        }
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet,
        sheetGesturesEnabled = !closing && !touchingList && !scroll.isScrollInProgress, containerColor = colors.surface) {
        overlay()
        Column(Modifier.fillMaxWidth()) {
            Text(title, Modifier.padding(horizontal = 20.dp).semantics { heading() }, fontFamily = FontFamily.Serif, fontSize = 28.sp)
            Text(bookTitle, Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 12.dp), color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = colors.outlineVariant)
            // Keep Material's sheet drag out of list touches and the flings they start.
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 365.dp).then(listModifier).pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touchingList = true
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Final)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        touchingList = false
                    }
                }
            }, state = scroll, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp + bottomClearance)) { content(select) }
        }
    }
}
