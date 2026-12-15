package dev.hearth.audio

import android.graphics.BitmapFactory
import android.content.Context
import android.database.ContentObserver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.AtomicFile
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.FileInputStream
import java.util.UUID

class LibraryRepository(private val context: Context) {
    val preferences = context.getSharedPreferences("hearth", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val scanLock = Mutex()
    private val mutableDeletion = MutableStateFlow<BookDeletion?>(null)
    internal val deletion = mutableDeletion.asStateFlow()
    internal var beforeBookDeletion: ((String) -> Unit)? = null
    internal val playableBooks: List<Book>
        get() {
            val pending = deletion.value?.takeIf { it.running } ?: return state.value.books
            return state.value.books.filterNot { it.id == pending.book.id }
        }

    private val mutableLibrary = MutableStateFlow(LibraryState(books = decodeBooks(preferences.getString("catalog", "[]")!!)))
    val state = mutableLibrary.asStateFlow()
    private val mutableProgress = MutableStateFlow(readProgress())
    val progress = mutableProgress.asStateFlow()
    private val openLibrary = OpenLibraryCovers()
    private val downloadedCovers = File(context.filesDir, "downloaded-covers")
    private data class CoverRequest(val root: Uri, val bookId: String, val retry: Boolean)
    private val coverQueue = LinkedHashMap<String, CoverRequest>()
    private var coverJob: Job? = null
    private val mutableCoverFailures = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val coverFailures = mutableCoverFailures.asSharedFlow()
    private var refreshJob: Job? = null
    private var debounceJob: Job? = null
    private var observing = false
    val root: Uri? get() = preferences.getString("root", null)?.let(Uri::parse)
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            debounceJob?.cancel()
            debounceJob = scope.launch { delay(600); scan() }
        }
    }
    fun setRoot(uri: Uri) {
        stopWatching()
        if (root != uri) {
            coverQueue.clear()
            mutableLibrary.value = mutableLibrary.value.copy(fetchingCovers = emptySet(), hasScanned = false)
        }
        preferences.edit().putString("root", uri.toString()).apply()
        startWatching()
    }
    fun startWatching() {
        if (refreshJob != null) return
        root?.let { uri ->
            context.contentResolver.registerContentObserver(uri, true, observer)
            context.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
            observing = true
        }
        refreshJob = scope.launch { while (isActive) { scan(); delay(10_000) } }
    }
    fun stopWatching() {
        refreshJob?.cancel(); refreshJob = null
        debounceJob?.cancel()
        if (observing) context.contentResolver.unregisterContentObserver(observer)
        observing = false
    }
    fun getProgress(id: String): BookProgress = mutableProgress.value[id] ?: BookProgress()
    fun updateProgress(id: String, transform: (BookProgress) -> BookProgress) {
        val updated = transform(getProgress(id))
        mutableProgress.value = mutableProgress.value + (id to updated)
        preferences.edit().putString("progress:$id", encodeProgress(updated).toString()).apply()
    }
    fun bookmark(bookId: String, trackUri: String, position: Long, note: String) {
        if (getProgress(bookId).bookmarks.any { it.trackUri == trackUri && it.positionMs == position }) return
        updateProgress(bookId) { it.copy(bookmarks = it.bookmarks + Mark(UUID.randomUUID().toString(), trackUri, position, note, System.currentTimeMillis())) }
    }
    internal fun deleteBookmark(bookId: String, mark: Mark): DeletedBookmark? {
        val index = getProgress(bookId).bookmarks.indexOfFirst { it.id == mark.id }
        if (index < 0) return null
        updateProgress(bookId) { p -> p.copy(bookmarks = p.bookmarks.filterNot { it.id == mark.id }) }
        return DeletedBookmark(bookId, index, mark)
    }
    internal fun restoreBookmarks(deletions: List<DeletedBookmark>) {
        deletions.groupBy { it.bookId }.forEach { (bookId, removed) ->
            updateProgress(bookId) { progress ->
                val marks = progress.bookmarks.toMutableList()
                // Undo in reverse so each index refers to the list it was removed from.
                for (entry in removed.asReversed()) {
                    if (marks.none { it.id == entry.mark.id }) marks.add(entry.index.coerceAtMost(marks.size), entry.mark)
                }
                progress.copy(bookmarks = marks)
            }
        }
    }
    internal fun saveCharacter(bookId: String, id: String?, name: String, note: String) {
        if (name.isBlank()) return
        val character = CharacterNote(id ?: UUID.randomUUID().toString(), name.trim(), note.trim())
        updateProgress(bookId) { progress ->
            progress.copy(characters = if (id == null) progress.characters + character else
                progress.characters.map { if (it.id == id) character else it })
        }
    }
    internal fun deleteCharacter(bookId: String, id: String): DeletedCharacter? {
        val characters = getProgress(bookId).characters
        val index = characters.indexOfFirst { it.id == id }
        if (index < 0) return null
        updateProgress(bookId) { it.copy(characters = it.characters.filterNot { character -> character.id == id }) }
        return DeletedCharacter(bookId, index, characters[index])
    }
    internal fun restoreCharacters(deletions: List<DeletedCharacter>) {
        deletions.groupBy { it.bookId }.forEach { (bookId, removed) ->
            updateProgress(bookId) { progress ->
                val characters = progress.characters.toMutableList()
                for (entry in removed.asReversed()) {
                    if (characters.none { it.id == entry.character.id }) characters.add(entry.index.coerceAtMost(characters.size), entry.character)
                }
                progress.copy(characters = characters)
            }
        }
    }
    fun history(bookId: String, trackUri: String, position: Long, reason: String) {
        if (bookId.isEmpty() || trackUri.isEmpty()) return
        updateProgress(bookId) { it.copy(history = (listOf(Mark(UUID.randomUUID().toString(), trackUri, position, reason, System.currentTimeMillis())) + it.history).take(100)) }
    }
    suspend fun scan() {
        val rootUri = root ?: return
        if (!scanLock.tryLock()) return
        try {
            if (!state.value.hasScanned) mutableLibrary.value = state.value.copy(scanning = true)
            val previous = mutableLibrary.value.books
            val checked = preferences.all.keys.mapNotNull { key ->
                when {
                    key.startsWith("progress:") -> key.removePrefix("progress:")
                    key.startsWith("positionChecked:") -> key.removePrefix("positionChecked:")
                    else -> null
                }
            }.toSet()
            val cachedVersion = preferences.getInt("metadataVersion", 0)
            val cachedBooks = if (cachedVersion in 1..METADATA_VERSION) previous else emptyList()
            val result = withContext(Dispatchers.IO) {
                scanTree(rootUri, cachedBooks, checked, refreshMp3 = cachedVersion == 1)
            }
            if (root != rootUri) return
            result.positions.forEach { (id, imported) ->
                if (!preferences.contains("progress:$id") && !preferences.contains("positionChecked:$id")) {
                    if (imported != null) updateProgress(id) { imported }
                    preferences.edit().putBoolean("positionChecked:$id", true).apply()
                }
            }
            val latest = mutableLibrary.value
            val previousById = previous.associateBy { it.id }
            val latestById = latest.books.associateBy { it.id }
            val discoveredAt = System.currentTimeMillis()
            val books = result.books.map { book ->
                val old = latestById[book.id]
                val discovered = book.copy(addedAt = old?.addedAt ?: discoveredAt)
                if (discovered.cover == null && old?.cover != previousById[book.id]?.cover &&
                    old?.cover == downloadedCoverFile(book.id).toURI().toString()) {
                    discovered.copy(cover = old.cover, coverAspectRatio = old.coverAspectRatio)
                } else discovered
            }
            if (books != latest.books || cachedVersion != METADATA_VERSION) {
                preferences.edit().putString("catalog", encodeBooks(books).toString())
                    .putInt("metadataVersion", METADATA_VERSION).apply()
            }
            mutableLibrary.value = latest.copy(books = books, scanning = false, error = null, hasScanned = true)
            queueCovers(rootUri, books.filter { !preferences.getBoolean("coverAttempted:${it.id}", false) })
        } catch (error: SecurityException) {
            mutableLibrary.value = mutableLibrary.value.copy(scanning = false, error = "Folder access expired. Choose your audiobook folder again in Settings.")
        } catch (error: IOException) {
            mutableLibrary.value = mutableLibrary.value.copy(scanning = false, error = "Could not read the folder. Your saved progress is safe. ${error.message.orEmpty()}")
        } finally {
            mutableLibrary.value = mutableLibrary.value.copy(scanning = false)
            scanLock.unlock()
        }
    }

    internal fun deleteBook(book: Book) {
        if (deletion.value != null) return
        mutableDeletion.value = BookDeletion(book)
        scope.launch {
            val message = scanLock.withLock {
                try {
                    val files = withContext(Dispatchers.IO) { filesToDelete(book) }
                    beforeBookDeletion?.invoke(book.id)
                    withContext(Dispatchers.IO) {
                        for (file in files) {
                            if (!DocumentsContract.deleteDocument(context.contentResolver, file.uri)) {
                                throw IOException("Storage provider refused deletion")
                            }
                        }
                    }
                    forgetBook(book.id)
                    null
                } catch (_: SecurityException) {
                    "Couldn’t delete all files. Check folder access in Settings."
                } catch (_: IOException) {
                    "Couldn’t delete all files. Check the book’s folder and try again."
                } catch (_: UnsupportedOperationException) {
                    "This storage provider doesn’t support deleting files."
                } catch (_: IllegalArgumentException) {
                    "The book’s files changed. Check the library and try again."
                }
            }
            if (message != null) scan()
            mutableDeletion.value = BookDeletion(book, running = false, error = message)
        }
    }

    internal fun dismissDeletion() {
        if (deletion.value?.running == false) mutableDeletion.value = null
    }

    private fun filesToDelete(book: Book): List<Entry> {
        val folder = Uri.parse(book.id)
        val tree = root ?: throw IOException("Folder unavailable")
        require(folder.authority == tree.authority && DocumentsContract.getTreeDocumentId(folder) == DocumentsContract.getTreeDocumentId(tree))
        val files = children(folder)
        val tracks = files.filter { it.isAudio }.associateBy { it.uri.toString() }
        // A scan or a file replacement can happen while the confirmation is open.
        require(book.tracks.isNotEmpty() && tracks.size == book.tracks.size)
        for (track in book.tracks) {
            val file = requireNotNull(tracks[track.uri])
            require(file.name == track.name && file.size == track.size && file.modified == track.modified)
        }
        val cover = files.firstOrNull { it.uri.toString() == book.cover && it.isNamedCover }
        // Leave the directory itself intact. Providers can recursively delete hidden or nested files.
        val targets = listOfNotNull(cover) + tracks.values
        if (targets.any { !it.canDelete }) throw UnsupportedOperationException()
        return targets
    }

    private suspend fun forgetBook(id: String) {
        coverQueue.remove(id)
        val books = state.value.books.filterNot { it.id == id }
        mutableLibrary.value = state.value.copy(books = books, fetchingCovers = coverQueue.keys.toSet())
        mutableProgress.value = progress.value - id
        val edit = preferences.edit().putString("catalog", encodeBooks(books).toString())
            .remove("progress:$id").remove("coverAttempted:$id").remove("positionChecked:$id")
        if (preferences.getString("currentBook", null) == id) edit.remove("currentBook")
        edit.apply()
        HearthWidget.updateAll(context)
        withContext(Dispatchers.IO) {
            AtomicFile(downloadedCoverFile(id)).delete()
            embeddedCoverFile(id).delete()
        }
    }

    fun retryCover(book: Book) {
        val rootUri = root ?: return
        val current = state.value.books.firstOrNull { it.id == book.id } ?: return
        if (current.id !in state.value.fetchingCovers) queueCovers(rootUri, listOf(current), retry = true)
    }

    private fun queueCovers(rootUri: Uri, books: List<Book>, retry: Boolean = false) {
        for (book in books) {
            if (book.cover == null) coverQueue.putIfAbsent(book.id, CoverRequest(rootUri, book.id, retry))
        }
        if (coverQueue.isEmpty()) return
        mutableLibrary.value = state.value.copy(fetchingCovers = coverQueue.keys.toSet())
        if (coverJob?.isActive == true) return
        coverJob = scope.launch {
            var reportedAutomaticFailure = false
            while (true) {
                val request = coverQueue.values.firstOrNull() ?: break
                val book = bookFor(request)
                if (book != null) {
                    val artwork = downloadCover(book, request)
                    if (bookFor(request) != null) {
                        val edit = preferences.edit().putBoolean("coverAttempted:${book.id}", true)
                        if (artwork != null) {
                            val booksWithCover = state.value.books.map {
                                if (it.id == book.id) it.copy(
                                    cover = downloadedCoverFile(book.id).toURI().toString(),
                                    coverAspectRatio = artwork
                                ) else it
                            }
                            edit.putString("catalog", encodeBooks(booksWithCover).toString())
                            mutableLibrary.value = state.value.copy(books = booksWithCover)
                        } else if (request.retry || !reportedAutomaticFailure) {
                            mutableCoverFailures.tryEmit(Unit)
                            if (!request.retry) reportedAutomaticFailure = true
                        }
                        edit.apply()
                    }
                }
                if (coverQueue[request.bookId] === request) coverQueue.remove(request.bookId)
                mutableLibrary.value = state.value.copy(fetchingCovers = coverQueue.keys.toSet())
            }
        }
    }

    private fun bookFor(request: CoverRequest): Book? {
        if (request.root != root || coverQueue[request.bookId] !== request) return null
        return state.value.books.firstOrNull { it.id == request.bookId && it.cover == null }
    }

    private fun embeddedCoverFile(id: String): File =
        File(context.filesDir, "covers/${UUID.nameUUIDFromBytes(id.toByteArray())}.jpg")

    private fun downloadedCoverFile(id: String): File =
        File(downloadedCovers, "${UUID.nameUUIDFromBytes(id.toByteArray())}.jpg")

    private suspend fun downloadCover(book: Book, request: CoverRequest): Float? {
        return try {
            val art = withContext(Dispatchers.IO) { openLibrary.find(book.title, book.author) } ?: return null
            // A deletion may have completed while the network request was in flight.
            scanLock.withLock {
                if (bookFor(request) == null) return null
                withContext(Dispatchers.IO) {
                    val target = AtomicFile(downloadedCoverFile(book.id))
                    val stream = target.startWrite()
                    try {
                        stream.write(art.bytes)
                        target.finishWrite(stream)
                    } catch (error: IOException) {
                        target.failWrite(stream)
                        throw error
                    }
                }
            }
            art.ratio
        } catch (error: IOException) {
            Log.w("Hearth", "Could not download an Open Library cover", error)
            null
        } catch (error: JSONException) {
            Log.w("Hearth", "Invalid Open Library response", error)
            null
        }
    }

    private data class Entry(val uri: Uri, val name: String?, val type: String?, val size: Long, val modified: Long, val flags: Int = 0) {
        val isDirectory: Boolean get() = type == DocumentsContract.Document.MIME_TYPE_DIR
        val isAudio get() = !isDirectory && name.orEmpty().substringAfterLast('.').lowercase() in AUDIO_EXTENSIONS
        val isNamedCover get() = !isDirectory && name.orEmpty().lowercase() in COVER_NAMES
        val canDelete get() = flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0
        fun length(): Long = size
        fun lastModified(): Long = modified
    }
    private data class ScanResult(val books: List<Book>, val positions: Map<String, BookProgress?>)
    private suspend fun scanTree(uri: Uri, previous: List<Book>, checked: Set<String>, refreshMp3: Boolean): ScanResult {
        val tree = DocumentFile.fromTreeUri(context, uri) ?: throw IOException("Folder unavailable")
        if (!tree.exists()) throw IOException("Folder unavailable")
        val oldTracks = previous.flatMap { it.tracks }
            .filterNot { refreshMp3 && it.name.endsWith(".mp3", ignoreCase = true) }.associateBy { it.uri }
        val books = mutableListOf<Book>()
        val positions = mutableMapOf<String, BookProgress?>()
        suspend fun walk(folder: Entry, depth: Int) {
            currentCoroutineContext().ensureActive()
            if (depth > 32) throw IOException("Folders are nested too deeply")
            val files = children(folder.uri)
            val audio = files.filter { it.isAudio }
            if (audio.isNotEmpty()) {
                val tracks = audio.sortedWith { a, b -> BookMath.naturalOrder.compare(a.name.orEmpty(), b.name.orEmpty()) }.map { file ->
                    currentCoroutineContext().ensureActive()
                    val old = oldTracks[file.uri.toString()]
                    if (old != null && old.size == file.length() && old.modified == file.lastModified()) old
                    else readTrack(file)
                }
                val id = folder.uri.toString()
                val oldBook = previous.firstOrNull { it.id == id }
                val coverFile = files.firstOrNull { it.isNamedCover }
                    ?: files.firstOrNull { it.type?.startsWith("image/") == true }
                var author = oldBook?.author.orEmpty()
                val coverFileUri = coverFile?.uri?.toString()
                val oldCover = oldBook?.cover
                val embedded = oldCover?.takeIf {
                    it.startsWith(File(context.filesDir, "covers").toURI().toString())
                }
                var cover = coverFileUri ?: embedded.takeIf { tracks == oldBook?.tracks }
                if (oldBook == null || tracks != oldBook.tracks || (coverFile == null && oldCover?.startsWith("content:") == true)) {
                    try {
                        MediaMetadataRetriever().use { reader ->
                            reader.setDataSource(context, Uri.parse(tracks.first().uri))
                            author = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_AUTHOR)
                                ?: reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
                            if (coverFile == null) reader.embeddedPicture?.let { bytes ->
                                val target = embeddedCoverFile(id)
                                target.parentFile?.mkdirs()
                                target.writeBytes(bytes); cover = target.toURI().toString()
                            }
                        }
                    } catch (_: IllegalArgumentException) { /* Unsupported metadata; the audio can still be playable. */ }
                }
                if (cover == null) {
                    val cached = downloadedCoverFile(id)
                    if (cached.isFile) cover = cached.toURI().toString()
                }
                val coverRatio = if (oldBook != null && tracks == oldBook.tracks && cover == oldBook.cover && oldBook.coverAspectRatio > 0) oldBook.coverAspectRatio
                    else readCoverRatio(cover)
                books += Book(id, folder.name ?: "Untitled audiobook", author, tracks, cover, coverAspectRatio = coverRatio)
                if (id !in checked) {
                    positions[id] = files.firstOrNull { it.name == LegacyPositionReader.FILE_NAME }?.let { backup ->
                        try {
                            context.contentResolver.openInputStream(backup.uri)?.use { LegacyPositionReader.read(it, tracks) }
                        } catch (_: IOException) { null }
                        catch (_: SecurityException) { null }
                    }
                }
            }
            files.filter { it.isDirectory }.forEach { walk(it, depth + 1) }
        }
        walk(Entry(tree.uri, tree.name, DocumentsContract.Document.MIME_TYPE_DIR, 0, 0), 0)
        return ScanResult(books.sortedWith { a, b -> BookMath.naturalOrder.compare(a.title, b.title) }, positions)
    }
    private fun children(parent: Uri): List<Entry> {
        val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS)
        val cursor = context.contentResolver.query(childUri, columns, null, null, null)
            ?: throw IOException("The storage provider did not return the folder contents")
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    add(Entry(DocumentsContract.buildDocumentUriUsingTree(parent, it.getString(0)), it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), it.getInt(5)))
                }
            }
        }
    }
    private fun readCoverRatio(cover: String?): Float {
        if (cover == null) return 1f
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            context.contentResolver.openInputStream(Uri.parse(cover))?.use { BitmapFactory.decodeStream(it, null, bounds) }
        } catch (_: IOException) { return 1f }
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth.toFloat() / bounds.outHeight else 1f
    }
    private fun readTrack(file: Entry): Track {
        var duration = 0L
        try {
            MediaMetadataRetriever().use { reader ->
                reader.setDataSource(context, file.uri)
                duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }
        } catch (_: IllegalArgumentException) { /* Keep unreadable tracks visible so playback can report the problem. */ }
        var chapters = emptyList<Chapter>()
        val extension = file.name.orEmpty().substringAfterLast('.').lowercase()
        if (extension == "mp3") {
            chapters = try {
                context.contentResolver.openInputStream(file.uri)?.use(Mp3Chapters::read).orEmpty()
            } catch (_: IOException) {
                emptyList()
            }
        } else if (extension in setOf("m4b", "m4a", "mp4")) {
            try {
                context.contentResolver.openFileDescriptor(file.uri, "r")?.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).channel.use { channel ->
                        if (duration <= 0) duration = Mp4Chapters.readDuration(channel)
                        chapters = Mp4Chapters.read(channel)
                    }
                }
            } catch (_: IOException) { /* Non-seekable providers still play as one file. */ }
            catch (_: java.nio.BufferUnderflowException) { chapters = emptyList() }
            catch (_: IllegalArgumentException) { chapters = emptyList() }
        }
        return Track(file.uri.toString(), file.name ?: "Audio", duration, file.length(), file.lastModified(), chapters)
    }
    private fun readProgress(): Map<String, BookProgress> = preferences.all.keys.filter { it.startsWith("progress:") }.associate { key ->
        key.removePrefix("progress:") to decodeProgress(JSONObject(preferences.getString(key, "{}")!!))
    }
    companion object {
        private val COVER_NAMES = setOf("cover.jpg", "cover.jpeg", "cover.png", "cover.webp", "folder.jpg", "folder.jpeg", "folder.png", "folder.webp")
        private const val METADATA_VERSION = 2
        val AUDIO_EXTENSIONS = setOf("mp3", "m4b", "m4a", "aac", "ogg", "opus", "flac", "wav", "mp4")
        fun encodeBooks(books: List<Book>): JSONArray = JSONArray().apply {
            books.forEach { book -> put(JSONObject().put("id", book.id).put("title", book.title).put("author", book.author).put("cover", book.cover).put("addedAt", book.addedAt).put("coverAspectRatio", book.coverAspectRatio)
                .put("tracks", JSONArray().apply { book.tracks.forEach { track -> put(JSONObject().put("uri", track.uri).put("name", track.name).put("duration", track.durationMs).put("size", track.size).put("modified", track.modified).put("chapters", JSONArray().apply { track.chapters.forEach { put(JSONObject().put("title", it.title).put("start", it.startMs)) } })) } })) }
        }
        fun decodeBooks(json: String): List<Book> {
            val array = JSONArray(json)
            return (0 until array.length()).map { index ->
                val book = array.getJSONObject(index); val tracks = book.getJSONArray("tracks")
                Book(book.getString("id"), book.getString("title"), book.optString("author"), (0 until tracks.length()).map { i ->
                    val track = tracks.getJSONObject(i)
                    val chapters = track.optJSONArray("chapters") ?: JSONArray()
                    Track(track.getString("uri"), track.getString("name"), track.getLong("duration"), track.optLong("size"), track.optLong("modified"),
                        (0 until chapters.length()).map { j ->
                            val chapter = chapters.getJSONObject(j)
                            Chapter(chapter.getString("title"), chapter.getLong("start"))
                        })
                }, book.optString("cover").takeIf { it.isNotEmpty() && it != "null" }, book.optLong("addedAt"), book.optDouble("coverAspectRatio", 0.0).toFloat()).let { decoded ->
                    // Older catalogs have no discovery date; retain the best available file date.
                    if (book.has("addedAt")) decoded else decoded.copy(addedAt = decoded.tracks.maxOfOrNull { it.modified } ?: 0)
                }
            }
        }
        fun encodeProgress(value: BookProgress): JSONObject = JSONObject().put("track", value.trackUri).put("position", value.positionMs)
            .put("status", value.status).put("speed", value.speed).put("lastPlayed", value.lastPlayed).put("listened", value.listenedMs)
            .put("bookmarkNamesVersion", 1).put("bookmarks", marksJson(value.bookmarks)).put("history", marksJson(value.history))
            .put("characters", JSONArray().apply { value.characters.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("note", it.note)) } })
        fun decodeProgress(value: JSONObject): BookProgress {
            val characters = value.optJSONArray("characters") ?: JSONArray()
            val stored = readMarks(value.optJSONArray("bookmarks"))
            // Earlier versions used the literal "Bookmark" as the unnamed placeholder.
            val bookmarks = if (value.has("bookmarkNamesVersion")) stored else stored.map {
                if (it.note == "Bookmark") it.copy(note = "") else it
            }
            return BookProgress(value.optString("track"), value.optLong("position"), value.optString("status", "New"), value.optDouble("speed", 1.0).toFloat(),
                bookmarks, readMarks(value.optJSONArray("history")),
                (0 until characters.length()).map { i -> characters.getJSONObject(i).let { CharacterNote(it.getString("id"), it.getString("name"), it.getString("note")) } },
                value.optLong("lastPlayed"), value.optLong("listened"))
        }
        private fun marksJson(marks: List<Mark>): JSONArray = JSONArray().apply { marks.forEach { put(JSONObject().put("id", it.id).put("track", it.trackUri).put("position", it.positionMs).put("note", it.note).put("created", it.created)) } }
        private fun readMarks(array: JSONArray?): List<Mark> = if (array == null) emptyList() else (0 until array.length()).map { i ->
            array.getJSONObject(i).let { Mark(it.getString("id"), it.getString("track"), it.getLong("position"), it.getString("note"), it.getLong("created")) }
        }
    }
}
