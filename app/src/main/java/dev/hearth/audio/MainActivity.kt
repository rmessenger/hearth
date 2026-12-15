@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.hearth.audio

import android.content.ComponentName
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.luminance
import androidx.appcompat.view.ContextThemeWrapper
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.round
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import coil.memory.MemoryCache
import coil.request.ImageRequest
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class MainActivity : AppCompatActivity() {
    private val repo get() = (application as HearthApp).library
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repo.coverFailures.collect {
                    Toast.makeText(this@MainActivity, "Couldn't fetch cover art", Toast.LENGTH_SHORT).show()
                }
            }
        }
        setContent { Hearth(repo) }
    }
    override fun onStart() { super.onStart(); repo.startWatching() }
    override fun onStop() { repo.stopWatching(); super.onStop() }
}

private val Pine = Color(0xFF23372F)
private val Cream = Color(0xFFFBF5ED)
private val Ember = Color(0xFF98452D)
private val Gold = Color(0xFFE5AF74)

@Composable
fun Hearth(repo: LibraryRepository) {
    var theme by remember { mutableStateOf(repo.preferences.getString("theme", "System")!!) }
    var libraryGrid by remember { mutableStateOf(repo.preferences.getBoolean("libraryGrid", false)) }
    val dark = theme == "Dark" || (theme == "System" && isSystemInDarkTheme())
    MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Gold, background = Color(0xFF17251F), surface = Color(0xFF17251F), surfaceContainer = Pine, secondary = Color(0xFFC2CDB9), secondaryContainer = Color(0xFF354C40), onSecondaryContainer = Cream, primaryContainer = Color(0xFF57351F), onPrimaryContainer = Cream)
        else lightColorScheme(primary = Ember, background = Cream, surface = Cream, surfaceContainer = Color(0xFFF0E7DA), secondary = Pine, secondaryContainer = Color(0xFFDCE6D9), onSecondaryContainer = Pine, primaryContainer = Color(0xFFF6DDCA), onPrimaryContainer = Ember),
        typography = Typography(headlineLarge = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif), headlineMedium = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Serif))) {
        val library by repo.state.collectAsStateWithLifecycle()
        val progress by repo.progress.collectAsStateWithLifecycle()
        val livePlayback by PlaybackService.state.collectAsStateWithLifecycle()
        var deletingPlayback by remember { mutableStateOf<PlaybackState?>(null) }
        val playback = deletingPlayback ?: livePlayback
        val context = LocalContext.current
        var controller by remember { mutableStateOf<MediaController?>(null) }
        var screen by rememberSaveable { mutableStateOf("Library") }
        val libraryViewState = rememberSaveableStateHolder()
        val librarySearch = rememberTextFieldState()
        var libraryFilter by rememberSaveable { mutableStateOf("All") }
        var librarySort by rememberSaveable { mutableStateOf("Recent") }
        var searching by rememberSaveable { mutableStateOf(false) }
        val browseList = rememberLazyListState()
        val browseGrid = rememberLazyGridState()
        val listState = if (searching) rememberLazyListState(browseList.firstVisibleItemIndex, browseList.firstVisibleItemScrollOffset) else browseList
        val gridState = if (searching) rememberLazyGridState(browseGrid.firstVisibleItemIndex, browseGrid.firstVisibleItemScrollOffset) else browseGrid
        val query = librarySearch.text.toString()
        val filteredBooks = remember(library.books, progress, query, libraryFilter) {
            library.books.filter { book ->
                (libraryFilter == "All" || (progress[book.id]?.status ?: "New") == libraryFilter) &&
                    (book.title.contains(query, true) || book.author.contains(query, true))
            }
        }
        var dialog by rememberSaveable { mutableStateOf<String?>(null) }
        var deleteTarget by remember { mutableStateOf<Book?>(null) }
        val deletion by repo.deletion.collectAsStateWithLifecycle()
        var selectedId by rememberSaveable { mutableStateOf("") }
        val snackbar = remember { SnackbarHostState() }
        var snackbarBounds by remember { mutableStateOf(IntRect.Zero) }
        var deletedBookmarks by rememberSaveable { mutableStateOf(arrayListOf<DeletedBookmark>()) }
        LaunchedEffect(deletedBookmarks) {
            val batch = deletedBookmarks
            if (batch.isNotEmpty()) {
                val message = if (batch.size == 1) "Bookmark deleted" else "${batch.size} bookmarks deleted"
                val result = snackbar.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) repo.restoreBookmarks(batch)
                if (deletedBookmarks === batch) deletedBookmarks = arrayListOf()
            }
        }
        var deletedCharacters by rememberSaveable { mutableStateOf(arrayListOf<DeletedCharacter>()) }
        LaunchedEffect(deletedCharacters) {
            val batch = deletedCharacters
            if (batch.isNotEmpty()) {
                val message = if (batch.size == 1) "Character deleted" else "${batch.size} characters deleted"
                if (snackbar.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                    repo.restoreCharacters(batch)
                }
                if (deletedCharacters === batch) deletedCharacters = arrayListOf()
            }
        }
        val scope = rememberCoroutineScope()
        DisposableEffect(context) {
            val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
            future.addListener({
                try { controller = future.get() }
                catch (error: java.util.concurrent.ExecutionException) { scope.launch { snackbar.showSnackbar("Could not connect to the player. Reopen Hearth to retry.") } }
                catch (_: java.util.concurrent.CancellationException) { }
            }, ContextCompat.getMainExecutor(context))
            onDispose { MediaController.releaseFuture(future) }
        }
        val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                try {
                    context.contentResolver.persistLibraryAccess(uri)
                    repo.setRoot(uri)
                } catch (_: SecurityException) { scope.launch { snackbar.showSnackbar("Folder permission was not granted. Please choose it again.") } }
            }
        }
        fun command(action: String, args: Bundle = Bundle.EMPTY) { controller?.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args) }
        val currentBook = library.books.firstOrNull { it.id == playback.bookId }
        val selectedBook = library.books.firstOrNull { it.id == selectedId } ?: currentBook
        val viewingActiveBook = selectedBook != null && selectedBook.id == currentBook?.id
        fun playbackFor(book: Book?, saved: BookProgress) =
            if (book != null && book.id == currentBook?.id) playback else PlaybackState(
                bookId = book?.id.orEmpty(), trackIndex = book?.tracks?.indexOfFirst { it.uri == saved.trackUri }?.coerceAtLeast(0) ?: 0,
                positionMs = saved.positionMs, speed = saved.speed)
        val viewedProgress = progress[selectedBook?.id] ?: BookProgress()
        val viewedPlayback = playbackFor(selectedBook, viewedProgress)
        var flight by remember { mutableStateOf<CoverFlight?>(null) }
        var returnScreen by rememberSaveable { mutableStateOf("Library") }
        var returnBookId by rememberSaveable { mutableStateOf("") }
        fun navigate(destination: String) {
            flight = null
            screen = destination
        }
        fun openPlayer(book: Book) {
            returnScreen = screen
            returnBookId = if (screen == "Library") "" else selectedId
            flight = CoverFlight(book.id, if (book.id == currentBook?.id) CoverSource.MiniPlayer else CoverSource.Library)
            selectedId = book.id
            screen = "Player"
        }
        fun back() {
            if (screen == "Player") {
                flight = selectedBook?.let { CoverFlight(it.id, if (viewingActiveBook) CoverSource.MiniPlayer else CoverSource.Library) }
                screen = returnScreen
                if (returnBookId.isNotEmpty()) selectedId = returnBookId
                returnScreen = "Library"
                returnBookId = ""
            } else navigate(if (screen in listOf("Bookmarks", "Characters", "Chapters")) "Player" else "Library")
        }
        (deletion?.book ?: deleteTarget)?.let { target ->
            DeleteBookDialog(target, repo.root, deleting = deletion != null, dismiss = { deleteTarget = null }, confirm = {
                if (target.id == playback.bookId) deletingPlayback = playback
                repo.deleteBook(target)
            })
        }
        LaunchedEffect(deletion) {
            val result = deletion ?: return@LaunchedEffect
            if (result.running) return@LaunchedEffect
            if (result.error == null) {
                deletedBookmarks = ArrayList(deletedBookmarks.filterNot { it.bookId == result.book.id })
                deletedCharacters = ArrayList(deletedCharacters.filterNot { it.bookId == result.book.id })
                if (screen == "Player" && selectedId == result.book.id) {
                    selectedId = ""
                    returnBookId = ""
                    returnScreen = "Library"
                    navigate("Library")
                }
            }
            deleteTarget = null
            deletingPlayback = null
            repo.dismissDeletion()
            scope.launch { snackbar.showSnackbar(result.error ?: "Book deleted") }
        }
        LaunchedEffect(screen) {
            // Restore former full-screen lists as sheets after an app update.
            if (screen in listOf("Chapters", "Bookmarks", "Characters")) {
                if (dialog != "Add character") dialog = screen
                navigate("Player")
            }
        }
        fun seekViewedBook(index: Int, position: Long) {
            val book = selectedBook ?: return
            val track = book.tracks.getOrNull(index) ?: return
            if (viewingActiveBook) controller?.seekTo(index, position)
            else {
                repo.history(book.id, book.tracks[viewedPlayback.trackIndex].uri, viewedPlayback.positionMs, "Before seeking")
                repo.updateProgress(book.id) { it.copy(trackUri = track.uri, positionMs = position.coerceIn(0, track.durationMs)) }
            }
        }
        fun seekViewedBook(absolute: Long) {
            selectedBook?.let { book ->
                val (index, position) = BookMath.locate(book, absolute)
                seekViewedBook(index, position)
            }
        }
        fun setBookStatus(book: Book, status: String) {
            repo.updateProgress(book.id) { it.copy(status = status) }
        }
        val focusManager = LocalFocusManager.current
        fun changeLibrarySort(sort: String) {
            if (sort == librarySort) return
            librarySort = sort
            browseList.requestScrollToItem(0)
            browseGrid.requestScrollToItem(0)
            if (searching) {
                listState.requestScrollToItem(0)
                gridState.requestScrollToItem(0)
            }
        }
        fun closeSearch() {
            focusManager.clearFocus()
            searching = false
            librarySearch.edit { replace(0, length, "") }
        }
        BackHandler(screen == "Library" && searching) { closeSearch() }
        BackHandler(screen != "Library") { back() }
        val page = BookPage(screen, if (screen in listOf("Player", "Bookmarks", "Characters", "Chapters")) selectedId else null)
        var miniPlayerHeight by remember { mutableIntStateOf(0) }
        BookNavigation(page, flight, miniPlayerHeight) { visiblePage, headerOverlay, barOverlay ->
            val libraryHeader = if (visiblePage.screen == "Library") {
                val restingColor = MaterialTheme.colorScheme.background
                val scrolledColor = if (dark) Color(0xFF1F312A) else MaterialTheme.colorScheme.surfaceContainer
                headerOverlay.drawBehind {
                    val fadeDistance = 64.dp.toPx()
                    val fraction = when {
                        filteredBooks.isEmpty() -> 0f
                        libraryGrid && gridState.firstVisibleItemIndex == 0 -> gridState.firstVisibleItemScrollOffset / fadeDistance
                        !libraryGrid && listState.firstVisibleItemIndex == 0 -> listState.firstVisibleItemScrollOffset / fadeDistance
                        else -> 1f
                    }
                    drawRect(lerp(restingColor, scrolledColor, fraction.coerceIn(0f, 1f)))
                }
            } else headerOverlay
            val pageScreen = visiblePage.screen
            // AnimatedContent can draw the outgoing page after the deletion result has been consumed.
            val indexedBook = library.books.firstOrNull { it.id == visiblePage.bookId }
            val originalBook = remember(visiblePage.bookId) { indexedBook ?: deletion?.book?.takeIf { it.id == visiblePage.bookId } }
            val pageBook = indexedBook ?: originalBook?.takeIf { visiblePage != page || deletion?.book?.id == it.id } ?: currentBook
            val pageActive = pageBook != null && pageBook.id == currentBook?.id
            val pageProgress = progress[pageBook?.id] ?: BookProgress()
            val pagePlayback = playbackFor(pageBook, pageProgress)
            Scaffold(
                snackbarHost = {
                    SnackbarHost(snackbar, Modifier.onGloballyPositioned {
                        if (it.size.height > 0 && visiblePage == page) snackbarBounds = IntRect(it.positionInWindow().round(), it.size)
                    })
                },
                topBar = {
                    if (pageScreen == "Library") {
                        LibraryHeader(libraryHeader, dark, library.books.isNotEmpty(), librarySearch, searching,
                            onSearch = { searching = true }, closeSearch = ::closeSearch,
                            filter = libraryFilter, setFilter = { libraryFilter = it },
                            sort = librarySort, setSort = ::changeLibrarySort, grid = libraryGrid,
                            switchLayout = {
                                libraryGrid = !libraryGrid
                                repo.preferences.edit().putBoolean("libraryGrid", libraryGrid).apply()
                            }, settings = { navigate("Settings") })
                    } else TopAppBar(title = {
                        Column {
                            Text(if (pageScreen == "Player") { if (pageActive) "Now listening" else "Book details" } else pageScreen, fontFamily = FontFamily.Serif, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (pageScreen == "Player" && pageActive && playback.castDevice != null) Text("Casting to ${playback.castDevice}",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }, navigationIcon = {
                        IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    }, actions = {
                        if (pageScreen == "Player" && pageActive) CastButton()
                        if (pageScreen == "Player" && pageBook != null) BookOptionsMenu(
                            pageBook, pageProgress.status, ::setBookStatus, repo::retryCover, { deleteTarget = it },
                            fetchingCover = pageBook.id in library.fetchingCovers
                        )
                    })
                },
                bottomBar = {
                    if ((pageScreen != "Player" || !pageActive) && currentBook != null) Surface(modifier = barOverlay.onSizeChanged { miniPlayerHeight = it.height }, color = Pine, contentColor = Cream, tonalElevation = 6.dp) {
                        Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).navigationBarsPadding().clickable { openPlayer(currentBook) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Cover(currentBook, Modifier.size(48.dp), source = CoverSource.MiniPlayer, fetching = currentBook.id in library.fetchingCovers)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(currentBook.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                Text("${BookMath.time(playback.positionMs)} · ${playback.speed}×", fontSize = 12.sp, color = Gold)
                            }
                            IconButton(onClick = { if (playback.showPause) controller?.pause() else controller?.play() }) { Icon(if (playback.showPause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playback.showPause) "Pause current book" else "Play current book") }
                        }
                    }
                }
            ) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) {
                    when (pageScreen) {
                        "Library" -> libraryViewState.SaveableStateProvider("Library") {
                            LibraryScreen(library, filteredBooks, progress, repo.root != null, { pickFolder.launch(repo.root) }, ::openPlayer, ::setBookStatus, repo::retryCover, { deleteTarget = it },
                                libraryGrid, librarySort, listState, gridState, headerModifier = libraryHeader)
                        }
                        "Player" -> if (pageBook != null) PlayerScreen(pageBook, pagePlayback,
                            toggle = {
                                if (pageActive) { if (playback.showPause) controller?.pause() else controller?.play() }
                                else command(PlaybackService.OPEN, Bundle().apply { putString("book", pageBook.id); putBoolean("play", true) })
                            },
                            skip = { delta ->
                                if (pageActive) command(PlaybackService.SKIP, Bundle().apply { putLong("delta", delta) })
                                else seekViewedBook(BookMath.absolute(pageBook, pageProgress.trackUri, pagePlayback.positionMs) + delta)
                            },
                            seek = { seekViewedBook(it) },
                            action = { dialog = it },
                            browsing = !pageActive, fetchingCover = pageBook.id in library.fetchingCovers)
                            else EmptyState("Choose your next story", "Open an audiobook from your library to start listening.", "Open library", { navigate("Library") })
                        "Settings" -> SettingsScreen(repo, theme, { value -> theme = value; repo.preferences.edit().putString("theme", value).apply() }, { pickFolder.launch(repo.root) }, { command(PlaybackService.EFFECTS) }, { navigate("Listening statistics") })
                        "Listening statistics" -> StatisticsScreen(library.books, progress)
                    }
                }
            }
        }
        if (dialog != null) {
            val book = selectedBook
            when (dialog) {
                "Chapters" -> if (book != null) ChapterPickerSheet(book, viewedPlayback,
                    seek = ::seekViewedBook,
                    dismiss = { dialog = null })
                "Speed" -> PlaybackSpeedSheet(viewedPlayback.speed, { speed ->
                    if (viewingActiveBook) controller?.setPlaybackSpeed(speed)
                    else book?.let { repo.updateProgress(it.id) { value -> value.copy(speed = speed) } }
                }, { dialog = null }, if (viewingActiveBook && playback.castDevice != null) 2f else 3f)
                "Sleep timer" -> if (currentBook != null) SleepTimerSheet(currentBook, playback,
                    start = { minutes ->
                        command(PlaybackService.SLEEP, Bundle().apply { putLong("minutes", minutes.toLong()) })
                        dialog = null
                    },
                    extend = { minutes -> command(PlaybackService.SLEEP, Bundle().apply { putLong("extendMinutes", minutes.toLong()) }) },
                    endOfChapter = {
                        command(PlaybackService.SLEEP, Bundle().apply { putBoolean("endOfChapter", true) })
                        dialog = null
                    },
                    turnOff = { command(PlaybackService.SLEEP); dialog = null },
                    dismiss = { dialog = null })
                "Sound" -> SoundSheet(repo, casting = playback.castDevice != null,
                    change = { command(PlaybackService.EFFECTS) }, dismiss = { dialog = null })
                "Bookmarks", "Add bookmark" -> if (book != null) key(book.id) {
                    BookmarksSheet(book, viewedPlayback, viewedProgress.bookmarks, repo,
                        snackbar = snackbar.currentSnackbarData, snackbarBounds = snackbarBounds, remove = { mark ->
                            repo.deleteBookmark(book.id, mark)?.let { deletedBookmarks = ArrayList(deletedBookmarks + it) }
                        }, seek = ::seekViewedBook, dismiss = { dialog = null })
                }
                "Characters", "Add character" -> if (book != null) key(book.id) {
                    CharactersSheet(book, viewedProgress.characters, startAdding = dialog == "Add character",
                        save = { id, name, note -> repo.saveCharacter(book.id, id, name, note) },
                        remove = { id -> repo.deleteCharacter(book.id, id)?.let { deletedCharacters = ArrayList(deletedCharacters + it) } },
                        snackbar = snackbar.currentSnackbarData, snackbarBounds = snackbarBounds, dismiss = { dialog = null })
                }
            }
        }
    }
}

@Composable
private fun LibraryScreen(library: LibraryState, filteredBooks: List<Book>, progress: Map<String, BookProgress>, hasFolder: Boolean, chooseFolder: () -> Unit, open: (Book) -> Unit, setBookStatus: (Book, String) -> Unit, retryCover: (Book) -> Unit, deleteBook: (Book) -> Unit, grid: Boolean, sort: String,
    listState: LazyListState, gridState: LazyGridState, headerModifier: Modifier) {
    Column(Modifier.fillMaxSize()) {
        Column(headerModifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            if (library.error != null) Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp)) {
                Text(library.error, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        if (hasFolder && library.scanning && library.books.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(32.dp).semantics { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                CircularProgressIndicator(Modifier.size(48.dp), strokeWidth = 3.dp)
                Text("Preparing your library", Modifier.padding(top = 24.dp),
                    style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Serif, textAlign = TextAlign.Center)
                Text("Finding audiobooks and reading their details. This may take a little while.",
                    Modifier.padding(top = 12.dp).widthIn(max = 320.dp), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (!hasFolder || library.books.isEmpty()) {
            EmptyState(if (hasFolder) "Your next chapter awaits" else "Make yourself at home", if (hasFolder) "Add audiobook folders here and they’ll appear automatically. MP3, M4B, FLAC, and more." else "Choose the folder where your audiobooks live. Your stories and listening progress stay on this device.", if (hasFolder) "Change folder" else "Choose audiobook folder", chooseFolder)
        } else {
            val books = remember(filteredBooks, progress, sort) {
                when (sort) { "Recent" -> BookMath.byRecency(filteredBooks, progress); else -> filteredBooks.sortedWith { a, b -> BookMath.naturalOrder.compare(a.title, b.title) } }
            }
            if (books.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("No books match this view.") }
            else if (grid) LazyVerticalGrid(LibraryGridCells, state = gridState, contentPadding = PaddingValues(24.dp, 8.dp, 24.dp, 24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                items(books, key = { it.id }) { book ->
                    val state = progress[book.id] ?: BookProgress()
                    Column(Modifier.clickable { open(book) }) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            Cover(book, Modifier.fillMaxWidth().aspectRatio(book.coverRatio),
                                progress = if (state.status == "Started") bookProgressFraction(book, state) else null,
                                fetching = book.id in library.fetchingCovers)
                            BookOptionsMenu(book, state.status, setBookStatus, retryCover, deleteBook, book.id in library.fetchingCovers, onCover = true)
                        }
                        Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                        Text(state.status, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else LazyColumn(state = listState, contentPadding = PaddingValues(24.dp, 8.dp, 24.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                items(books, key = { it.id }) { book ->
                    val state = progress[book.id] ?: BookProgress()
                    Row(Modifier.fillMaxWidth().clickable { open(book) }, verticalAlignment = Alignment.CenterVertically) {
                        Cover(book, Modifier.width(100.dp).aspectRatio(book.coverRatio), fetching = book.id in library.fetchingCovers)
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(state.status.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, letterSpacing = 1.sp)
                            Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 4.dp))
                            if (book.author.isNotBlank()) Text(book.author, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            Text("${BookMath.remaining(book.durationMs - BookMath.absolute(book, state.trackUri, state.positionMs), state.speed)} left", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            BookProgressBar(book, state, Modifier.padding(top = 8.dp))
                        }
                        BookOptionsMenu(book, state.status, setBookStatus, retryCover, deleteBook, book.id in library.fetchingCovers)
                    }
                }
            }
        }
    }
}

private object LibraryGridCells : GridCells {
    private val adaptive = GridCells.Adaptive(150.dp)
    private val twoColumns = GridCells.Fixed(2)

    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val columns = with(adaptive) { calculateCrossAxisCellSizes(availableSize, spacing) }
        return if (columns.size >= 2) columns else with(twoColumns) { calculateCrossAxisCellSizes(availableSize, spacing) }
    }
}

private val BookStatuses = listOf("New", "Started", "Finished")
private val LibraryStatuses = listOf("All") + BookStatuses

@Composable
private fun BookOptionsMenu(book: Book, status: String, setStatus: (Book, String) -> Unit, retryCover: (Book) -> Unit, deleteBook: (Book) -> Unit, fetchingCover: Boolean, onCover: Boolean = false) {
    var expanded by remember(book.id) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.MoreVert, "Options for ${book.title}",
                modifier = if (onCover) Modifier.size(30.dp).background(Color.Black.copy(alpha = 0.60f), CircleShape).padding(5.dp) else Modifier,
                tint = if (onCover) Color.White else LocalContentColor.current)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 168.dp).selectableGroup(),
            shape = MaterialTheme.shapes.medium, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            Text("Book status", Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (option in BookStatuses) {
                val isCurrent = option == status
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        expanded = false
                        if (!isCurrent) setStatus(book, option)
                    },
                    modifier = Modifier.semantics { role = Role.RadioButton; selected = isCurrent },
                    trailingIcon = if (isCurrent) { {
                        Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                    } } else null)
            }
            HorizontalDivider()
            if (book.cover == null && !fetchingCover) {
                DropdownMenuItem(text = { Text("Retry cover art") }, onClick = {
                    expanded = false
                    retryCover(book)
                }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) })
            }
            DropdownMenuItem(
                text = { Text("Delete book") },
                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) },
                colors = MenuDefaults.itemColors(
                    textColor = MaterialTheme.colorScheme.error,
                    leadingIconColor = MaterialTheme.colorScheme.error
                ),
                onClick = {
                    expanded = false
                    deleteBook(book)
                }
            )
        }
    }
}

@Composable
private fun LibraryHeader(modifier: Modifier, dark: Boolean, hasBooks: Boolean, search: TextFieldState, searching: Boolean,
    onSearch: () -> Unit, closeSearch: () -> Unit, filter: String, setFilter: (String) -> Unit, sort: String,
    setSort: (String) -> Unit, grid: Boolean, switchLayout: () -> Unit, settings: () -> Unit) {
    var focusOnOpen by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .heightIn(min = 60.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (searching) {
            IconButton(onClick = closeSearch) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close search") }
            LibrarySearchField(search, filter, focusOnOpen, { focusOnOpen = false }, closeSearch, Modifier.weight(1f))
        } else {
            Image(painterResource(R.drawable.ic_hearth), null, Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                .background(if (dark) Color(0xFF2D4137) else Pine))
            Box(Modifier.weight(1f).padding(start = 8.dp)) {
                LibraryFilterMenu(filter, setFilter, hasBooks)
            }
            if (hasBooks) IconButton(onClick = { focusOnOpen = true; onSearch() }) {
                Icon(Icons.Rounded.Search, "Search library")
            }
        }
        CastButton()
        LibraryOptionsMenu(hasBooks, sort, setSort, grid, switchLayout, settings)
    }
}

@Composable
private fun LibraryFilterMenu(filter: String, setFilter: (String) -> Unit, enabled: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val title = if (filter == "All") "All books" else filter
    Box {
        Row(Modifier.clip(MaterialTheme.shapes.small).clickable(enabled = enabled, role = Role.Button,
            onClickLabel = "Filter library") { expanded = true }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Serif, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (enabled) Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(22.dp))
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.widthIn(min = 168.dp).selectableGroup(),
            shape = MaterialTheme.shapes.medium, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            LibraryStatuses.forEach { option ->
                LibraryMenuChoice(if (option == "All") "All books" else option, filter == option) {
                    expanded = false
                    setFilter(option)
                }
            }
        }
    }
}

@Composable
private fun LibraryMenuChoice(label: String, checked: Boolean, choose: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = choose,
        modifier = Modifier.semantics { role = Role.RadioButton; selected = checked },
        trailingIcon = { if (checked) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) })
}

@Composable
private fun LibraryOptionsMenu(hasBooks: Boolean, sort: String, setSort: (String) -> Unit, grid: Boolean,
    switchLayout: () -> Unit, settings: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Rounded.MoreVert, "Library options") }
        DropdownMenu(expanded, { expanded = false }, shape = MaterialTheme.shapes.medium,
            containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            if (hasBooks) {
                Text("Sort by", Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.selectableGroup()) {
                    listOf("Recent", "Title").forEach { option ->
                        LibraryMenuChoice(option, option == sort) { expanded = false; setSort(option) }
                    }
                }
                HorizontalDivider()
                DropdownMenuItem(text = { Text(if (grid) "Switch to list view" else "Switch to card view") },
                    onClick = { expanded = false; switchLayout() },
                    leadingIcon = { Icon(if (grid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView, null) })
            }
            DropdownMenuItem(text = { Text("Settings") }, onClick = { expanded = false; settings() },
                leadingIcon = { Icon(Icons.Rounded.Settings, null) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibrarySearchField(search: TextFieldState, filter: String, focusOnOpen: Boolean, focused: () -> Unit, closeSearch: () -> Unit, modifier: Modifier) {
    val requester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var fieldFocused by remember { mutableStateOf(false) }
    val keyboardVisible = WindowInsets.isImeVisible
    var keyboardWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(focusOnOpen) {
        if (focusOnOpen) {
            requester.requestFocus()
            focused()
        }
    }
    LaunchedEffect(keyboardVisible) {
        if (keyboardWasVisible && !keyboardVisible && fieldFocused) {
            if (search.text.isEmpty()) closeSearch() else focusManager.clearFocus()
        }
        keyboardWasVisible = keyboardVisible
    }
    val hint = if (filter == "All") "Search books" else "Search ${filter.lowercase()} books"
    OutlinedTextField(state = search, modifier = modifier.focusRequester(requester).onFocusChanged { fieldFocused = it.isFocused }.semantics { contentDescription = hint },
        textStyle = MaterialTheme.typography.bodyMedium, lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), onKeyboardAction = { focusManager.clearFocus() },
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium) },
        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant),
        trailingIcon = if (search.text.isNotEmpty()) { {
            IconButton(onClick = { search.edit { replace(0, length, "") } }) { Icon(Icons.Rounded.Close, "Clear search") }
        } } else null, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), shape = MaterialTheme.shapes.medium)
}

private fun bookProgressFraction(book: Book, state: BookProgress): Float =
    (BookMath.absolute(book, state.trackUri, state.positionMs).toFloat() / book.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)

@Composable
private fun BookProgressBar(book: Book, state: BookProgress, modifier: Modifier = Modifier) {
    if (state.status == "Started") LinearProgressIndicator(
        progress = { bookProgressFraction(book, state) },
        modifier = modifier.fillMaxWidth().height(3.dp), drawStopIndicator = {})
}

// Keep Coil’s result keys so another cover size can display the same bitmap during loading.
private val coverPlaceholderKeys = android.util.LruCache<String, MemoryCache.Key>(128)

@Composable
private fun Cover(book: Book, modifier: Modifier, showTitle: Boolean = true, source: CoverSource = CoverSource.Library, progress: Float? = null, fetching: Boolean = false) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, maxHeight * book.coverRatio)
        Box(coverTransition(book.id, source).size(width, width / book.coverRatio).clip(RoundedCornerShape(16.dp))
            .background(Brush.linearGradient(listOf(Pine, Color(0xFF496557)))), contentAlignment = Alignment.Center) {
            if (book.cover != null) {
                val context = LocalContext.current
                val request = remember(context, book.cover) {
                    ImageRequest.Builder(context).data(book.cover)
                        .placeholderMemoryCacheKey(coverPlaceholderKeys.get(book.cover))
                        .build()
                }
                AsyncImage(request, "Cover of ${book.title}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                    onSuccess = { loaded -> loaded.result.memoryCacheKey?.let { coverPlaceholderKeys.put(book.cover, it) } })
            } else if (fetching) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp).semantics { contentDescription = "Finding cover art" },
                    color = Gold, strokeWidth = 2.dp
                )
            } else Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.AutoMirrored.Rounded.MenuBook, null, tint = Gold, modifier = Modifier.size(32.dp))
                if (showTitle) Text(book.title.take(50), Modifier.padding(top = 8.dp), color = Cream, fontFamily = FontFamily.Serif, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (progress != null) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(5.dp)
                    .progressSemantics(progress).background(Color.Black.copy(alpha = 0.55f))) {
                    Spacer(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Gold))
                }
            }
        }
    }
}

@Composable
private fun EmptyState(title: String, description: String, button: String, action: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Image(painterResource(R.drawable.ic_hearth), null, Modifier.size(132.dp).clip(RoundedCornerShape(36.dp)).background(Pine))
        Text(title, Modifier.padding(top = 28.dp), style = MaterialTheme.typography.headlineMedium)
        Text(description, Modifier.padding(top = 12.dp, bottom = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = action, contentPadding = PaddingValues(24.dp, 16.dp)) { Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text(button) }
    }
}

@Composable
internal fun PlayerScreen(book: Book, state: PlaybackState, toggle: () -> Unit, skip: (Long) -> Unit, seek: (Long) -> Unit, action: (String) -> Unit, browsing: Boolean = false, fetchingCover: Boolean = false) {
    val track = book.tracks.getOrNull(state.trackIndex) ?: return
    val absolute = BookMath.absolute(book, track.uri, state.positionMs)
    val chapterIndex = BookMath.chapterIndex(book, state.trackIndex, state.positionMs)
    val chapter = book.chapters.getOrNull(chapterIndex) ?: return
    val elapsed = (state.positionMs - chapter.startMs).coerceIn(0, chapter.durationMs)
    val restartChapter = elapsed >= 3_000
    val previousChapter = if (restartChapter) chapter else book.chapters.getOrNull(chapterIndex - 1)
    var dragPosition by remember(book.id, chapterIndex) { mutableStateOf<Float?>(null) }
    val shownElapsed = (dragPosition?.toLong() ?: elapsed).coerceIn(0, chapter.durationMs)
    fun seekChapter(target: BookChapter, elapsedMs: Long = 0) {
        seek(BookMath.absolute(book, book.tracks[target.trackIndex].uri, target.startMs + elapsedMs))
    }
    var showError by remember(state.error) { mutableStateOf(state.error != null) }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 4.dp)) {
        val compact = maxHeight < 520.dp * LocalDensity.current.fontScale || maxWidth < 340.dp
        val landscape = maxWidth >= 600.dp && maxWidth > maxHeight
        val tight = maxHeight < 300.dp * LocalDensity.current.fontScale
        val singleToolRow = maxHeight < 280.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.25f)
        val controls: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!compact) Text("CHAPTER ${chapterIndex + 1} OF ${book.chapters.size}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, letterSpacing = 1.sp)
                Text(if (compact) "${chapterIndex + 1}/${book.chapters.size} · ${chapter.title}" else chapter.title,
                    Modifier.padding(top = if (tight) 0.dp else 4.dp), style = if (tight) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleMedium,
                    maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                Slider(value = dragPosition ?: elapsed.toFloat(), onValueChange = { dragPosition = it },
                    valueRange = 0f..chapter.durationMs.coerceAtLeast(1).toFloat(),
                    onValueChangeFinished = { dragPosition?.let { seekChapter(chapter, it.toLong()) }; dragPosition = null },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Chapter progress" })
                val remaining = BookMath.time(BookMath.chapterRemaining(chapter, chapter.startMs + shownElapsed, state.speed))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(BookMath.time(shownElapsed), style = MaterialTheme.typography.labelMedium)
                    Text(if (compact) "−$remaining" else "$remaining left in chapter",
                        Modifier.semantics { contentDescription = "$remaining left in chapter" },
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!compact) Text("${BookMath.remaining(book.durationMs - absolute, state.speed)} left in book · ${state.speed}×",
                    Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().padding(vertical = if (tight) 2.dp else if (compact) 4.dp else 12.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { previousChapter?.let { seekChapter(it) } }, enabled = previousChapter != null) {
                        Icon(Icons.Rounded.SkipPrevious, if (restartChapter) "Restart chapter" else "Previous chapter")
                    }
                    IconButton(onClick = { skip(-10_000) }) { Icon(Icons.Rounded.Replay10, "Back 10 seconds", Modifier.size(32.dp)) }
                    FilledIconButton(onClick = toggle, modifier = Modifier.size(if (tight) 48.dp else if (compact) 56.dp else 72.dp), shape = CircleShape) {
                        Icon(if (state.showPause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (state.showPause) "Pause" else "Play", Modifier.size(36.dp))
                    }
                    IconButton(onClick = { skip(30_000) }) { Icon(Icons.Rounded.Forward30, "Forward 30 seconds", Modifier.size(32.dp)) }
                    IconButton(onClick = { seekChapter(book.chapters[chapterIndex + 1]) }, enabled = chapterIndex < book.chapters.lastIndex) { Icon(Icons.Rounded.SkipNext, "Next chapter") }
                }
                PlayerTools(state, compact, singleToolRow, browsing, action)
            }
        }
        if (landscape) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            PlayerBookHeader(book, if (browsing) CoverSource.Library else CoverSource.MiniPlayer, Modifier.weight(0.36f).fillMaxHeight(), fetchingCover)
            Spacer(Modifier.width(24.dp))
            Column(Modifier.weight(0.64f).fillMaxHeight(), verticalArrangement = Arrangement.Center) { controls() }
        } else Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            PlayerBookHeader(book, if (browsing) CoverSource.Library else CoverSource.MiniPlayer, Modifier.weight(1f).fillMaxWidth(), fetchingCover)
            controls()
        }
    }
    if (showError && state.error != null) AlertDialog(onDismissRequest = { showError = false },
        title = { Text("Playback issue") }, text = { Text(state.error) },
        confirmButton = { TextButton(onClick = { showError = false }) { Text("Close") } })
}

@Composable
private fun PlayerBookHeader(book: Book, source: CoverSource, modifier: Modifier, fetchingCover: Boolean) {
    BoxWithConstraints(modifier) {
        val short = maxHeight < 120.dp * LocalDensity.current.fontScale
        val singleLine = maxHeight < 80.dp * LocalDensity.current.fontScale
        Column(Modifier.fillMaxSize().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
                val size = minOf(maxHeight, maxWidth, 280.dp)
                if (size >= 64.dp) Cover(book, Modifier.width(minOf(maxWidth, 280.dp)).height(maxHeight), showTitle = size >= 160.dp, source = source, fetching = fetchingCover)
            }
            Text(book.title, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif,
                maxLines = if (singleLine) 1 else 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            if (!short && book.author.isNotBlank()) Text(book.author, Modifier.padding(top = 4.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlayerTools(state: PlaybackState, compact: Boolean, singleRow: Boolean, browsing: Boolean, action: (String) -> Unit) {
    val speed = state.speed.toString().removeSuffix(".0") + "×"
    val timerRunning = state.sleepTimer is SleepTimer.Chapter || state.sleepTimer is SleepTimer.Countdown
    val timer = when {
        state.sleepTimer is SleepTimer.Chapter -> "End of chapter"
        state.sleepTimer is SleepTimer.Countdown -> countdownLabel(state.sleepRemainingMs)
        else -> "Sleep timer"
    }
    val timerDescription = if (timerRunning) "Sleep timer, $timer" else timer
    val timerColor = if (timerRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant

    Column(Modifier.fillMaxWidth().padding(bottom = if (compact) 4.dp else 12.dp)) {
        if (!singleRow) {
            Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 2.dp else 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly) {
                PlayerSetting("$speed speed", "Playback speed, $speed", Icons.Rounded.Speed,
                    { action("Speed") }, Modifier.weight(1f, fill = false))
                if (!browsing) {
                    PlayerSetting(timer, timerDescription, Icons.Rounded.Bedtime,
                        { action("Sleep timer") }, Modifier.weight(1.2f, fill = false), timerColor)
                    PlayerSetting("Sound", "Sound", Icons.Rounded.Tune, { action("Sound") }, Modifier.weight(1f, fill = false))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = if (singleRow) 0.dp else 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (singleRow) {
                PlayerTool(speed, "Playback speed, $speed", Icons.Rounded.Speed, { action("Speed") }, Modifier.weight(1f))
                if (!browsing) {
                    PlayerTool(timer, timerDescription, Icons.Rounded.Bedtime, { action("Sleep timer") }, Modifier.weight(1f), timerColor)
                    PlayerTool("Sound", "Sound", Icons.Rounded.Tune, { action("Sound") }, Modifier.weight(1f))
                }
            }
            PlayerTool("Bookmarks", "Bookmarks", Icons.Rounded.Bookmarks, { action("Bookmarks") }, Modifier.weight(1f))
            PlayerTool("Chapters", "Chapters", Icons.AutoMirrored.Rounded.QueueMusic, { action("Chapters") }, Modifier.weight(1f))
            PlayerTool("Characters", "Characters", Icons.Rounded.People, { action("Characters") }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun PlayerSetting(label: String, description: String, icon: ImageVector, action: () -> Unit, modifier: Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    TextButton(onClick = action, modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
        colors = ButtonDefaults.textButtonColors(contentColor = color), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)) {
        Icon(icon, null, Modifier.size(22.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleSmall.copy(fontSize = 16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlayerTool(label: String, description: String, icon: ImageVector, action: () -> Unit, modifier: Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface) {
    Column(modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = action)
        .semantics { contentDescription = description }
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        Icon(icon, null, Modifier.size(24.dp), tint = color)
        Text(label, Modifier.clearAndSetSemantics {}, color = color, style = MaterialTheme.typography.labelSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CastButton() {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    key(dark) {
        AndroidView(modifier = Modifier.size(48.dp), factory = { context ->
            val theme = if (dark) R.style.ThemeOverlay_Hearth_Cast_Dark else R.style.ThemeOverlay_Hearth_Cast_Light
            MediaRouteButton(ContextThemeWrapper(context, theme)).apply {
                contentDescription = "Cast to a device"
                setAlwaysVisible(true)
                CastButtonFactory.setUpMediaRouteButton(context, this)
            }
        })
    }
}
