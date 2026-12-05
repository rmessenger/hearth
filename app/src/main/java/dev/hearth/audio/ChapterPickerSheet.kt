@file:OptIn(ExperimentalMaterial3Api::class)
package dev.hearth.audio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ChapterPickerSheet(book: Book, playback: PlaybackState, choose: (BookChapter) -> Unit, dismiss: () -> Unit) {
    val currentIndex = BookMath.chapterIndex(book, playback.trackIndex, playback.positionMs)
    val colors = MaterialTheme.colorScheme
    val scroll = key(book.id) { rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 1).coerceAtLeast(0)) }
    var touchingList by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = !touchingList && !scroll.isScrollInProgress, containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth()) {
            Text("Chapters", Modifier.padding(horizontal = 20.dp).semantics { heading() }, fontFamily = FontFamily.Serif, fontSize = 28.sp)
            Text(book.title, Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 12.dp), color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = colors.outlineVariant)
            // Keep Material's sheet drag out of list touches and the flings they start.
            LazyColumn(Modifier.heightIn(max = 365.dp).pointerInput(Unit) {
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
            }, state = scroll, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                items(book.chapters.size) { index ->
                    val chapter = book.chapters[index]
                    val current = index == currentIndex
                    val foreground = if (current) colors.onSecondaryContainer else colors.onSurface
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(if (current) colors.secondaryContainer else colors.surface)
                        .clickable(role = Role.Button) { choose(chapter) }
                        .semantics { selected = current; contentDescription = "Go to ${chapter.title}" }
                        .heightIn(min = 60.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.widthIn(min = 34.dp), contentAlignment = Alignment.Center) {
                            if (current) Icon(Icons.Rounded.GraphicEq, null, Modifier.size(22.dp), tint = foreground)
                            else Text((index + 1).toString(), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Text(chapter.title, color = foreground, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal)
                            if (current) {
                                val remaining = BookMath.chapterRemaining(chapter, playback.positionMs, playback.speed)
                                Text(if (chapter.durationMs > 0) "Current chapter · ${BookMath.time(remaining)} left" else "Current chapter",
                                    color = foreground, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (chapter.durationMs > 0) Text(BookMath.time(chapter.durationMs), style = MaterialTheme.typography.bodySmall,
                            color = if (current) foreground else colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
