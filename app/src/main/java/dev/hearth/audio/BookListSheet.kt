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
import androidx.compose.ui.unit.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
internal fun BookListSheet(title: String, bookTitle: String, scroll: LazyListState, dismiss: () -> Unit,
    snackbar: SnackbarData? = null, snackbarBounds: IntRect = IntRect.Zero,
    content: LazyListScope.(closeAfter: (() -> Unit) -> Unit, keepHeight: () -> Unit) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    var listHeight by remember { mutableStateOf<Dp?>(null) }
    var listBottom by remember { mutableIntStateOf(0) }
    val clearance = if (snackbar == null || snackbarBounds.isEmpty) 0.dp
        else with(density) { (listBottom - snackbarBounds.top).coerceAtLeast(0).toDp() }
    val keepHeight = { listHeight = with(density) { scroll.layoutInfo.viewportSize.height.toDp() } }
    var touchingList by remember { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    val closeAfter: (() -> Unit) -> Unit = { action ->
        if (!closing) {
            closing = true
            action()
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
        if (snackbar != null && !snackbarBounds.isEmpty) SheetSnackbarOverlay(snackbar, snackbarBounds)
        Column(Modifier.fillMaxWidth()) {
            Text(title, Modifier.padding(horizontal = 20.dp).semantics { heading() }, fontFamily = FontFamily.Serif, fontSize = 28.sp)
            Text(bookTitle, Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 12.dp), color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = colors.outlineVariant)
            // Keep Material's sheet drag out of list touches and the flings they start.
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 365.dp)
                .onGloballyPositioned { listBottom = it.positionInWindow().y.roundToInt() + it.size.height }
                .then(listHeight?.let { Modifier.height(it) } ?: Modifier).pointerInput(Unit) {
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
            }, state = scroll, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp + clearance)) { content(closeAfter, keepHeight) }
        }
    }
}

@Composable
private fun SheetSnackbarOverlay(snackbar: SnackbarData, bounds: IntRect) {
    // The modal sheet owns a separate window. The player hosts the timer and action,
    // and the sheet presents that same action at the same screen coordinates.
    val anchor = remember(bounds) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize) = bounds.topLeft
        }
    }
    Popup(popupPositionProvider = anchor, properties = PopupProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Box(Modifier.width(with(LocalDensity.current) { bounds.width.toDp() })) { Snackbar(snackbar) }
    }
}
