package dev.hearth.audio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

@Composable
internal fun BookmarksSheet(book: Book, playback: PlaybackState, bookmarks: List<Mark>, repo: LibraryRepository,
    snackbar: SnackbarData?, snackbarBounds: IntRect, remove: (Mark) -> Unit, seek: (Int, Long) -> Unit, dismiss: () -> Unit) {
    // Pin the moment when the drawer opens, even while the book keeps playing.
    val trackUri = rememberSaveable { book.tracks.getOrNull(playback.trackIndex)?.uri.orEmpty() }
    val position = rememberSaveable { playback.positionMs }
    val saved = bookmarks.lastOrNull { it.trackUri == trackUri && it.positionMs == position }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    val tracks = remember(book.tracks) { book.tracks.mapIndexed { index, track -> track.uri to index }.toMap() }
    val currentTrack = tracks[trackUri]
    val scroll = rememberLazyListState()
    val density = LocalDensity.current
    var listHeight by remember { mutableStateOf<Dp?>(null) }
    var listBottom by remember { mutableIntStateOf(0) }
    val clearance = if (snackbar == null || snackbarBounds.isEmpty) 0.dp
        else with(density) { (listBottom - snackbarBounds.top).coerceAtLeast(0).toDp() }
    val viewport = Modifier.onGloballyPositioned { listBottom = it.positionInWindow().y.roundToInt() + it.size.height }
        .then(listHeight?.let { Modifier.height(it) } ?: Modifier)
    BookListSheet("Bookmarks", book.title, scroll, dismiss, seek, listModifier = viewport, bottomClearance = clearance,
        overlay = { if (snackbar != null && !snackbarBounds.isEmpty) BookmarkUndoOverlay(snackbar, snackbarBounds) }) { select ->
        if (currentTrack != null) item {
            val chapter = BookMath.chapterIndex(book, currentTrack, position)
            val time = BookMath.time(position - book.chapters[chapter].startMs)
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                val save = if (saved == null) Modifier.clickable(role = Role.Button) {
                    repo.bookmark(book.id, trackUri, position, "")
                } else Modifier
                Row(Modifier.fillMaxWidth().then(save).heightIn(min = 56.dp).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(if (saved == null) Icons.Rounded.BookmarkAdd else Icons.Rounded.BookmarkAdded, null)
                    Column {
                        Text(if (saved == null) "Save this moment" else "Saved here", style = MaterialTheme.typography.titleSmall)
                        Text("Chapter ${chapter + 1} · $time", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item {
            Text("Saved bookmarks", Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (bookmarks.isEmpty()) item {
            Text("No saved bookmarks yet.", Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(bookmarks.asReversed(), key = { it.id }) { mark ->
            val index = tracks[mark.trackUri]
            val chapter = index?.let { BookMath.chapterIndex(book, it, mark.positionMs) }
            val place = chapter?.let { "Chapter ${it + 1}" } ?: "File unavailable"
            val time = BookMath.time(mark.positionMs - (chapter?.let { book.chapters[it].startMs } ?: 0L))
            val location = "$place · $time"
            val title = mark.note.ifBlank { place }
            if (editingId == mark.id) {
                BookmarkNameEditor(location, draft, { draft = it }, cancel = { editingId = null }, save = {
                    repo.updateProgress(book.id) { progress ->
                        progress.copy(bookmarks = progress.bookmarks.map {
                            if (it.id == mark.id) it.copy(note = draft.trim()) else it
                        })
                    }
                    editingId = null
                })
            } else Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(enabled = index != null, role = Role.Button, onClickLabel = "Go to bookmark") {
                    if (index != null) select(index, mark.positionMs)
                }.heightIn(min = 56.dp).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.BookmarkBorder, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        Text(if (mark.note.isBlank()) time else location, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = { draft = mark.note; editingId = mark.id }) {
                    val label = if (mark.note.isBlank()) "Name bookmark at $location" else "Rename ${mark.note}"
                    Icon(Icons.Rounded.Edit, label, Modifier.size(20.dp))
                }
                IconButton(onClick = {
                    listHeight = with(density) { scroll.layoutInfo.viewportSize.height.toDp() }
                    remove(mark)
                }) {
                    Icon(Icons.Rounded.DeleteOutline, "Remove ${mark.note.ifBlank { location }}", Modifier.size(20.dp))
                }
            }
            if (mark.id != bookmarks.first().id) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun BookmarkNameEditor(location: String, name: String, change: (String) -> Unit, cancel: () -> Unit, save: () -> Unit) {
    val focus = remember { FocusRequester() }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(location, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(value = name, onValueChange = change, label = { Text("Bookmark name") },
            modifier = Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save() }))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = cancel) { Text("Cancel") }
            TextButton(onClick = save) { Text("Save name") }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun BookmarkUndoOverlay(snackbar: SnackbarData, bounds: IntRect) {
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
