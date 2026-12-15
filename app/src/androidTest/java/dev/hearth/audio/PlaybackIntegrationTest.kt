@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.hearth.audio

import android.content.ComponentName
import android.os.Bundle
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import androidx.media3.session.MediaController
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class PlaybackIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val repo get() = (context.applicationContext as HearthApp).library
    private var scenario: ActivityScenario<MainActivity>? = null
    private var connectedController: MediaController? = null
    private val controller: MediaController get() = checkNotNull(connectedController)
    private lateinit var book: Book
    private val name = "HearthIntegration-${UUID.randomUUID()}"
    private val directory = "/sdcard/Audiobooks/$name"

    @Before fun prepareRealLibraryAndPlayer() = runBlocking {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        device.wait(Until.findObject(By.desc("Library options")), 10_000).click()
        device.wait(Until.findObject(By.text("Settings")), 5000).click()
        device.wait(Until.findObject(By.text("Choose folder")), 5000).click()
        device.wait(Until.findObject(By.text("Audiobooks")), 5000).click()
        device.wait(Until.findObject(By.text("USE THIS FOLDER")), 5000).click()
        device.wait(Until.findObject(By.text("ALLOW")), 5000).click()
        device.wait(Until.findObject(By.desc("Back")), 5000).click()
        device.executeShellCommand("mkdir -p $directory")
        assertEquals("", device.executeShellCommand("cp /sdcard/hearth-test.mp3 $directory/chapter10.mp3"))
        assertEquals("", device.executeShellCommand("cp /sdcard/hearth-test.mp3 $directory/chapter2.mp3"))
        assertEquals("", device.executeShellCommand("cp /sdcard/hearth-test-cover.jpg $directory/cover.jpg"))
        val library = withTimeout(25_000) { repo.state.first { state -> state.books.any { it.title == name } } }
        book = library.books.first { it.title == name }
        val future = onMain { MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
        connectedController = future.get(10, TimeUnit.SECONDS)
        onMain { repo.preferences.edit().putInt("rewind", 0).apply() }
    }
    @After fun cleanUpTestBook() {
        onMain { connectedController?.let { it.pause(); it.stop(); it.release() }; repo.preferences.edit().putInt("rewind", 5).apply() }
        device.executeShellCommand("rm -rf $directory")
        device.executeShellCommand("rm -rf /sdcard/$name-imported")
        scenario?.close()
    }
    @Test fun autoRefreshDiscoversTracksAndCoverAndRemovesDeletedBook() = runBlocking {
        assertEquals(listOf("chapter2.mp3", "chapter10.mp3"), book.tracks.map { it.name })
        assertTrue(book.tracks.all { it.durationMs > 120_000 })
        assertTrue(book.cover!!.endsWith("cover.jpg"))
        assertTrue(book.addedAt > 0)
        val persisted = LibraryRepository.decodeBooks(repo.preferences.getString("catalog", "[]")!!).first { it.id == book.id }
        assertEquals(book.addedAt, persisted.addedAt)
        val legacyCatalog = LibraryRepository.encodeBooks(listOf(book))
        legacyCatalog.getJSONObject(0).remove("addedAt")
        assertEquals(book.tracks.maxOf { it.modified }, LibraryRepository.decodeBooks(legacyCatalog.toString()).single().addedAt)
        onMain { repo.preferences.edit().putInt("metadataVersion", 0).apply() }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { repo.scan() }
        assertEquals(book.addedAt, repo.state.value.books.first { it.id == book.id }.addedAt)
        device.executeShellCommand("rm -rf $directory")
        val refreshed = withTimeout(25_000) { repo.state.first { state -> state.books.none { it.id == book.id } } }
        assertFalse(refreshed.books.any { it.title == name })
    }
    @Test fun deletingPlayingBookClearsPlayerAndPreservesOtherFilesAndNestedBooks() = runBlocking {
        val nested = "$directory/Nested"
        device.executeShellCommand("mkdir -p $nested")
        device.executeShellCommand("touch $directory/notes.txt")
        assertEquals("", device.executeShellCommand("cp /sdcard/hearth-test.mp3 $nested/story.mp3"))
        assertEquals("", device.executeShellCommand("cp /sdcard/hearth-test-cover.jpg $nested/cover.jpg"))
        openBook()
        onMain {
            repo.bookmark(book.id, book.tracks.first().uri, 0, "Start")
            controller.play()
        }
        withTimeout(5000) { PlaybackService.state.first { it.playing } }
        command(PlaybackService.SLEEP, Bundle().apply { putLong("minutes", 5) })
        device.wait(Until.findObject(By.desc("Options for $name")), 5000).click()
        device.wait(Until.findObject(By.text("Delete book")), 5000).click()
        device.wait(Until.findObject(By.text("Cancel")), 5000).click()
        assertTrue(PlaybackService.state.value.playing)
        assertEquals("", device.executeShellCommand("test -f $directory/chapter2.mp3 || echo missing"))

        device.wait(Until.findObject(By.textContains("1.0×")), 5000).click()
        assertTrue(device.wait(Until.hasObject(By.text("Now listening")), 5000))
        device.wait(Until.findObject(By.desc("Options for $name")), 5000).click()
        device.wait(Until.findObject(By.text("Delete book")), 5000).click()
        device.wait(Until.findObject(By.text("Delete")), 5000).click()
        assertTrue(device.wait(Until.hasObject(By.desc("Library options")), 5000))
        assertEquals(setOf("Nested", "notes.txt"), device.executeShellCommand("ls $directory").trim().lines().toSet())
        assertEquals(setOf("cover.jpg", "story.mp3"), device.executeShellCommand("ls $nested").trim().lines().toSet())
        assertFalse(PlaybackService.state.value.playing)
        assertTrue(PlaybackService.state.value.bookId.isEmpty())
        assertEquals(SleepTimer.Off, PlaybackService.state.value.sleepTimer)
        assertEquals(0, onMain { controller.mediaItemCount })
        assertFalse(repo.preferences.contains("currentBook"))
        assertFalse(repo.preferences.contains("progress:${book.id}"))
        assertFalse(repo.progress.value.containsKey(book.id))
        val refreshed = withTimeout(20_000) { repo.state.first { state -> state.books.any { it.title == "Nested" } } }
        assertFalse(refreshed.books.any { it.id == book.id })
        assertFalse(LibraryRepository(context).state.value.books.any { it.id == book.id })
    }

    @Test fun deletionRefusesToEraseChangedTracks() = runBlocking {
        device.wait(Until.findObject(By.desc("Options for $name")), 5000).click()
        device.wait(Until.findObject(By.text("Delete book")), 5000).click()
        assertTrue(device.wait(Until.hasObject(By.text("Delete book?")), 5000))
        assertEquals("", device.executeShellCommand("cp /sdcard/hearth-test-chapters.m4b $directory/chapter2.mp3"))
        device.findObject(By.text("Delete")).click()
        assertTrue(device.wait(Until.hasObject(By.textContains("files changed")), 10_000))
        assertEquals(setOf("chapter10.mp3", "chapter2.mp3", "cover.jpg"), device.executeShellCommand("ls $directory").trim().lines().toSet())
        assertTrue(repo.state.value.books.any { it.id == book.id })
    }

    @Test fun realPlaybackSurvivesHomeAndMediaButtonsAndRemembersSpeedAndPosition() = runBlocking {
        openBook()
        onMain { controller.setPlaybackSpeed(1.5f); controller.seekTo(0, 10_000); controller.play() }
        withTimeout(10_000) { PlaybackService.state.first { it.playing && it.bookId == book.id } }
        device.pressHome()
        withTimeout(15_000) { PlaybackService.state.first { it.playing && it.positionMs > 11_000 } }
        assertTrue(PlaybackService.state.value.playing)
        device.executeShellCommand("input keyevent 127")
        withTimeout(5000) { PlaybackService.state.first { !it.playing } }
        assertTrue(repo.getProgress(book.id).positionMs > 11_000)
        assertEquals(1.5f, repo.getProgress(book.id).speed, 0.01f)
        val stored = LibraryRepository.decodeProgress(org.json.JSONObject(repo.preferences.getString("progress:${book.id}", "{}")!!))
        assertEquals(repo.getProgress(book.id).positionMs, stored.positionMs)
        assertEquals(1.5f, stored.speed, 0.01f)
    }
    @Test fun seekCrossesRealFilesAndCreatesRestorableHistory() = runBlocking {
        openBook()
        onMain { controller.seekTo(0, book.tracks[0].durationMs - 5000) }
        command(PlaybackService.SKIP, Bundle().apply { putLong("delta", 30_000) })
        withTimeout(5000) { PlaybackService.state.first { it.trackIndex == 1 } }
        assertEquals(25_000L, PlaybackService.state.value.positionMs)
        assertTrue(repo.getProgress(book.id).history.any { it.note == "Before seeking" && it.trackUri == book.tracks[0].uri })
        onMain { repo.bookmark(book.id, book.tracks[1].uri, 25_000, "Test moment") }
        assertEquals("Test moment", repo.getProgress(book.id).bookmarks.single().note)
    }
    @Test fun sleepAtEndOfFilePausesBeforeTheNextFilePlays() = runBlocking {
        openBook()
        command(PlaybackService.SLEEP, Bundle().apply { putBoolean("endOfTrack", true) })
        onMain { controller.seekTo(0, book.tracks[0].durationMs - 1000); controller.play() }
        val state = withTimeout(10_000) { PlaybackService.state.first { it.trackIndex == 1 && !it.playing } }
        assertTrue(state.positionMs < 1000)
        assertTrue(state.sleepTimer is SleepTimer.Ended)
    }
    @Test fun chapterTimerStopsInsideAFileAndClearsWhenPlaybackResumes() = runBlocking {
        val chapterName = "$name-Chapters"
        val chapterDir = "$directory/$chapterName"
        device.executeShellCommand("mkdir -p $chapterDir")
        assertEquals("", device.executeShellCommand("cp /sdcard/hearth-test-chapters.m4b $chapterDir/story.m4b"))
        val library = withTimeout(25_000) { repo.state.first { state -> state.books.any { it.title == chapterName } } }
        val chapterBook = library.books.first { it.title == chapterName }
        command(PlaybackService.OPEN, Bundle().apply { putString("book", chapterBook.id) })
        command(PlaybackService.SLEEP, Bundle().apply { putBoolean("endOfChapter", true) })
        onMain { controller.seekTo(0, 78_000); controller.setPlaybackSpeed(2f); controller.play() }
        val ended = withTimeout(8000) { PlaybackService.state.first { it.sleepTimer is SleepTimer.Ended && !it.playing } }
        assertEquals(0, ended.trackIndex)
        assertTrue("Expected the second embedded chapter boundary: ${ended.positionMs}", ended.positionMs in 80_000L..80_500L)
        onMain { controller.play() }
        withTimeout(5000) { PlaybackService.state.first { it.playing && it.sleepTimer == SleepTimer.Off } }
        Unit
    }
    @Test fun timedSleepPausesPlaybackAndClearsItsEndedStateOnResume() = runBlocking {
        openBook()
        onMain { controller.play() }
        withTimeout(5000) { PlaybackService.state.first { it.playing } }
        command(PlaybackService.SLEEP, Bundle().apply { putLong("minutes", 1) })
        val ended = withTimeout(65_000) { PlaybackService.state.first { it.sleepTimer is SleepTimer.Ended && !it.playing } }
        val timer = ended.sleepTimer as SleepTimer.Ended
        assertEquals(1L, timer.minutes)
        assertTrue(timer.pausedPlayback)
        onMain { controller.play() }
        withTimeout(5000) { PlaybackService.state.first { it.playing && it.sleepTimer == SleepTimer.Off } }
        Unit
    }
    @Test fun mediaBrowsersCanDiscoverAndSelectAnAudiobook() {
        val future = onMain { MediaBrowser.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
        val browser = future.get(10, TimeUnit.SECONDS)
        try {
            val rootFuture = onMain { browser.getLibraryRoot(null) }
            val root = rootFuture.get(5, TimeUnit.SECONDS)
            assertEquals(0, root.resultCode)
            val childrenFuture = onMain { browser.getChildren(root.value!!.mediaId, 0, 100, null) }
            val children = childrenFuture.get(5, TimeUnit.SECONDS)
            assertTrue(children.value!!.any { it.mediaId == book.id })
        } finally { onMain { browser.release() } }
    }
    @Test fun openingABookFromTheLibraryWaitsForAnExplicitPlay() = runBlocking {
        onMain { controller.clearMediaItems(); repo.preferences.edit().remove("currentBook").apply() }
        withTimeout(5000) { PlaybackService.state.first { it.bookId.isEmpty() } }
        val previousBook = PlaybackService.state.value.bookId
        device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000).text = name
        device.wait(Until.findObject(By.text(name).clazz("android.widget.TextView")), 5000).click()
        assertTrue(device.wait(Until.hasObject(By.text("Book details")), 5000))
        assertTrue(device.hasObject(By.desc("Play")))
        assertEquals(previousBook, PlaybackService.state.value.bookId)
        assertFalse(device.hasObject(By.desc("Play current book")))
        assertFalse(device.hasObject(By.desc("Pause current book")))
        assertEquals("New", repo.getProgress(book.id).status)
        clickPlayerControl("Next chapter")
        assertTrue(device.wait(Until.hasObject(By.text("CHAPTER 2 OF 2")), 5000))
        assertEquals(book.tracks[1].uri, repo.getProgress(book.id).trackUri)
        assertEquals(previousBook, PlaybackService.state.value.bookId)
        clickPlayerControl("Previous chapter")
        assertTrue(device.wait(Until.hasObject(By.text("CHAPTER 1 OF 2")), 5000))
        clickPlayerControl("Play")
        withTimeout(5000) { PlaybackService.state.first { it.bookId == book.id && it.playing } }
        assertTrue(device.wait(Until.hasObject(By.text("Now listening")), 5000))
    }
    @Test fun browsingAnotherBookKeepsAudioPlayingUntilPlayIsPressed() = runBlocking {
        val otherName = "$name-Browse"
        val otherDirectory = "$directory/$otherName"
        device.executeShellCommand("mkdir -p $otherDirectory")
        assertEquals("", device.executeShellCommand("cp /sdcard/hearth-test-chapters.m4b $otherDirectory/story.m4b"))
        val library = withTimeout(25_000) { repo.state.first { state -> state.books.any { it.title == otherName } } }
        val other = library.books.first { it.title == otherName }
        openBook()
        onMain { controller.seekTo(0, 20_000); controller.play() }
        withTimeout(5000) { PlaybackService.state.first { it.bookId == book.id && it.playing } }
        device.wait(Until.findObject(By.text(otherName).clazz("android.widget.TextView")), 5000).click()
        assertTrue(device.wait(Until.hasObject(By.text("Book details")), 5000))
        assertTrue(device.hasObject(By.desc("Pause current book")))
        assertFalse(device.hasObject(By.desc("Sleep timer")))
        device.findObject(By.text(name).clazz("android.widget.TextView")).click()
        assertTrue(device.wait(Until.hasObject(By.text("Now listening")), 5000))
        device.pressBack()
        assertTrue(device.wait(Until.hasObject(By.text("Book details")), 5000))
        clickPlayerControl("Playback speed, 1×")
        device.wait(Until.findObject(By.text("1.5×")), 5000).click()
        device.findObject(By.text("Done")).click()
        assertEquals(1.5f, repo.getProgress(other.id).speed, 0.01f)
        assertEquals(1f, onMain { controller.playbackParameters.speed }, 0.01f)
        clickPlayerControl("Chapters")
        device.wait(Until.findObject(By.desc("Go to The Journey")), 5000).click()
        assertTrue(device.wait(Until.hasObject(By.text("The Journey")), 5000))
        assertEquals(40_000L, repo.getProgress(other.id).positionMs)
        assertEquals("New", repo.getProgress(other.id).status)
        assertEquals(book.id, PlaybackService.state.value.bookId)
        assertTrue(PlaybackService.state.value.playing)
        assertEquals(0, PlaybackService.state.value.trackIndex)
        assertTrue(PlaybackService.state.value.positionMs > 20_000)
        clickPlayerControl("Bookmarks")
        assertTrue(device.wait(Until.hasObject(By.text("No saved bookmarks yet.")), 5000))
        device.findObject(By.text("Save this moment")).click()
        device.wait(Until.findObject(By.desc("Name bookmark at Chapter 2 · 0:00")), 5000).click()
        device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000).text = "Browse bookmark"
        device.findObject(By.text("Save name")).click()
        withTimeout(5000) { repo.progress.first { it[other.id]?.bookmarks?.singleOrNull()?.note == "Browse bookmark" } }
        assertEquals(40_000L, repo.getProgress(other.id).bookmarks.single().positionMs)
        assertTrue(repo.getProgress(book.id).bookmarks.isEmpty())
        device.pressBack()
        assertTrue(device.wait(Until.hasObject(By.text("Book details")), 5000))
        clickPlayerControl("Chapters")
        device.wait(Until.findObject(By.desc("Go to The Beginning")), 5000).click()
        clickPlayerControl("Bookmarks")
        device.wait(Until.findObject(By.text("Browse bookmark")), 5000).click()
        assertTrue(device.wait(Until.hasObject(By.text("Book details")), 5000))
        assertEquals(40_000L, repo.getProgress(other.id).positionMs)
        assertEquals(book.id, PlaybackService.state.value.bookId)
        assertTrue(PlaybackService.state.value.playing)
        clickPlayerControl("Play")
        val switched = withTimeout(5000) { PlaybackService.state.first { it.bookId == other.id && it.playing } }
        assertTrue(switched.positionMs in 40_000L..45_000L)
        assertEquals(1.5f, switched.speed, 0.01f)
        assertTrue(repo.getProgress(book.id).positionMs > 20_000)
        assertEquals(other.tracks.single().uri, onMain { controller.currentMediaItem?.mediaId })
        assertTrue(device.wait(Until.hasObject(By.text("Now listening")), 5000))
        assertFalse(device.hasObject(By.desc("Pause current book")))
    }
    @Test fun bookmarksCaptureTheMomentWhenOpenedAndSeekWithoutStartingPlayback() = runBlocking {
        openBook()
        onMain { controller.seekTo(0, 20_000) }
        withTimeout(5000) { PlaybackService.state.first { it.positionMs == 20_000L } }
        device.wait(Until.findObject(By.text(name)), 5000).click()
        clickPlayerControl("Bookmarks")
        assertTrue(device.wait(Until.hasObject(By.text("Chapter 1 · 0:20")), 5000))
        assertTrue(repo.getProgress(book.id).bookmarks.isEmpty())
        onMain { controller.seekTo(1, 45_000) }
        withTimeout(5000) { PlaybackService.state.first { it.trackIndex == 1 && it.positionMs == 45_000L } }
        device.findObject(By.text("Save this moment")).click()
        assertTrue(device.wait(Until.hasObject(By.text("Saved here")), 5000))
        val mark = repo.getProgress(book.id).bookmarks.single()
        assertEquals(book.tracks.first().uri, mark.trackUri)
        assertEquals(20_000L, mark.positionMs)
        device.findObject(By.text("Chapter 1")).click()
        withTimeout(5000) { PlaybackService.state.first { it.trackIndex == 0 && it.positionMs == 20_000L } }
        assertFalse(onMain { controller.playWhenReady })
        clickPlayerControl("Bookmarks")
        assertTrue(device.wait(Until.hasObject(By.text("Saved here")), 5000))
        device.findObject(By.desc("Remove Chapter 1 · 0:20")).click()
        assertTrue(device.wait(Until.hasObject(By.text("Undo")), 5000))
        assertTrue(repo.getProgress(book.id).bookmarks.isEmpty())
        assertTrue(device.wait(Until.hasObject(By.text("No saved bookmarks yet.")), 15_000))
    }
    @Test fun soundDrawerKeepsPresetAndBoostWhenReopened() = runBlocking {
        val preferences = repo.preferences
        val previousPreset = preferences.getInt("equalizer", 0)
        val previousBoost = preferences.getInt("boost", 0)
        try {
            onMain { preferences.edit().putInt("equalizer", 1).putInt("boost", 3).apply() }
            openBook()
            device.wait(Until.findObject(By.text(name)), 5000).click()
            clickPlayerControl("Sound")
            assertTrue(device.wait(Until.hasObject(By.text("+3 dB")), 5000))
            device.findObject(By.text("Warm bass")).click()
            val slider = device.findObject(By.desc("Adjust volume boost")).visibleBounds
            device.swipe(slider.left + slider.width() / 3, slider.centerY(),
                slider.left + slider.width() * 2 / 3, slider.centerY(), 12)
            device.waitForIdle()
            assertEquals(2, preferences.getInt("equalizer", -1))
            val adjusted = preferences.getInt("boost", -1)
            assertTrue(adjusted in 5..7)
            device.pressBack()
            clickPlayerControl("Sound")
            assertTrue(device.wait(Until.hasObject(By.text("Applies to all books on this phone")), 5000))
            assertTrue(device.hasObject(By.text("+$adjusted dB")))
        } finally {
            onMain { preferences.edit().putInt("equalizer", previousPreset).putInt("boost", previousBoost).apply() }
            command(PlaybackService.EFFECTS, Bundle.EMPTY)
        }
    }
    @Test fun castListEditsExistingNotesAndUndoesDeletionAfterDismiss() = runBlocking {
        val original = CharacterNote("existing-id", "Mara", "Keeper")
        onMain { repo.updateProgress(book.id) { it.copy(characters = listOf(original)) } }
        device.wait(Until.findObject(By.text(name)), 5000).click()
        clickPlayerControl("Characters")
        assertTrue(device.wait(Until.hasObject(By.text("Keeper")), 5000))
        device.findObject(By.text("Add character")).click()
        val fields = By.clazz("android.widget.EditText")
        device.wait(Until.findObject(fields), 5000).text = "Ivo"
        device.wait(Until.findObject(By.text("Save")), 5000).click()
        device.wait(Until.findObject(By.desc("Edit Mara")), 5000).click()
        val editor = device.wait(Until.findObjects(fields), 5000)
        editor.first().text = "Mara Venn"
        editor.last().text = "North light keeper"
        device.findObject(By.text("Save")).click()
        val edited = original.copy(name = "Mara Venn", note = "North light keeper")
        assertTrue(device.wait(Until.hasObject(By.text(edited.note)), 5000))
        val saved = repo.getProgress(book.id).characters
        assertEquals(edited, saved.first())
        assertEquals("Ivo", saved.last().name)
        assertEquals("", saved.last().note)
        device.findObject(By.desc("Edit Mara Venn")).click()
        device.wait(Until.findObject(By.desc("Delete character")), 5000).click()
        assertTrue(device.wait(Until.hasObject(By.text("Character deleted")), 5000))
        device.pressBack()
        device.wait(Until.findObject(By.text("Undo")), 5000).click()
        withTimeout(5000) { repo.progress.first { it[book.id]?.characters == saved } }
        clickPlayerControl("Characters")
        assertTrue(device.wait(Until.hasObject(By.text(edited.note)), 5000))
        val persisted = repo.preferences.getString("progress:${book.id}", null)!!
        assertEquals(saved, LibraryRepository.decodeProgress(org.json.JSONObject(persisted)).characters)
    }
    @Test fun renameAnOlderBookmarkOrClearItsNameWithoutSeeking() = runBlocking {
        openBook()
        val original = onMain {
            repo.bookmark(book.id, book.tracks[1].uri, 45_000L, "An earlier name")
            repo.getProgress(book.id).bookmarks.single()
        }
        device.wait(Until.findObject(By.text(name)), 5000).click()
        clickPlayerControl("Bookmarks")
        device.wait(Until.findObject(By.desc("Rename An earlier name")), 5000).click()
        val field = By.clazz("android.widget.EditText")
        device.wait(Until.findObject(field), 5000).text = "Discard this"
        device.findObject(By.text("Cancel")).click()
        device.wait(Until.findObject(By.desc("Rename An earlier name")), 5000).click()
        device.wait(Until.findObject(field), 5000).text = "Bookmark"
        device.findObject(By.text("Save name")).click()
        device.wait(Until.findObject(By.desc("Rename Bookmark")), 5000).click()
        val persisted = repo.preferences.getString("progress:${book.id}", null)!!
        assertEquals(original.copy(note = "Bookmark"), LibraryRepository.decodeProgress(org.json.JSONObject(persisted)).bookmarks.single())
        val legacy = org.json.JSONObject(persisted).apply { remove("bookmarkNamesVersion") }
        assertEquals(original.copy(note = ""), LibraryRepository.decodeProgress(legacy).bookmarks.single())
        device.wait(Until.findObject(field), 5000).text = ""
        device.findObject(By.text("Save name")).click()
        assertTrue(device.wait(Until.hasObject(By.desc("Name bookmark at Chapter 2 · 0:45")), 5000))
        assertEquals(original.copy(note = ""), repo.getProgress(book.id).bookmarks.single())
        assertEquals(0, PlaybackService.state.value.trackIndex)
        assertFalse(onMain { controller.playWhenReady })
    }
    @Test fun bookmarkUndoOverlaysTheListAndStaysInPlaceOnDismiss() = runBlocking {
        openBook()
        onMain {
            (1..12).forEach { repo.bookmark(book.id, book.tracks[0].uri, it * 1000L, "Moment $it") }
        }
        device.wait(Until.findObject(By.text(name)), 5000).click()
        clickPlayerControl("Bookmarks")
        val title = By.text("Bookmarks").clazz("android.widget.TextView")
        val header = device.wait(Until.findObject(title), 5000).visibleBounds
        val first = device.findObject(By.text("Moment 12")).visibleBounds
        device.findObject(By.desc("Remove Moment 11")).click()
        val undo = device.wait(Until.findObject(By.text("Undo")), 5000).visibleBounds
        assertEquals(header, device.findObject(title).visibleBounds)
        assertEquals(first, device.findObject(By.text("Moment 12")).visibleBounds)
        val list = device.findObject(By.scrollable(true)).visibleBounds
        repeat(3) { device.swipe(list.centerX(), list.centerY(), list.centerX(), list.top + 12, 12) }
        val last = device.wait(Until.findObject(By.desc("Remove Moment 1")), 3000).visibleBounds
        assertTrue("Last bookmark $last should clear Undo $undo", last.bottom <= undo.top)
        device.pressBack()
        val playerUndo = device.wait(Until.findObject(By.text("Undo")), 3000)
        assertEquals("Undo should stay at the same place on screen", undo, playerUndo.visibleBounds)
        playerUndo.click()
        withTimeout(3000) { repo.progress.first { it[book.id]?.bookmarks?.size == 12 } }
        Unit
    }
    @Test fun undoRestoresDeletedBookmarksInOrderAndPlayingSelectionsKeepPauseVisible() = runBlocking {
        openBook()
        val marks = onMain {
            repo.bookmark(book.id, book.tracks[0].uri, 20_000, "First moment")
            repo.bookmark(book.id, book.tracks[1].uri, 40_000, "Second moment")
            controller.play()
            repo.getProgress(book.id).bookmarks
        }
        withTimeout(5000) { PlaybackService.state.first { it.playing } }
        device.wait(Until.findObject(By.text(name)), 5000).click()
        clickPlayerControl("Bookmarks")
        val title = By.text("Bookmarks").clazz("android.widget.TextView")
        val shortListHeader = device.wait(Until.findObject(title), 5000).visibleBounds
        device.wait(Until.findObject(By.desc("Remove First moment")), 5000).click()
        val undo = device.wait(Until.findObject(By.text("Undo")), 5000)
        assertEquals(shortListHeader, device.findObject(title).visibleBounds)
        undo.click()
        assertEquals(marks, repo.getProgress(book.id).bookmarks)
        device.wait(Until.findObject(By.desc("Remove First moment")), 5000).click()
        device.wait(Until.findObject(By.desc("Remove Second moment")), 5000).click()
        assertTrue(device.wait(Until.hasObject(By.text("2 bookmarks deleted")), 5000))
        device.pressBack()
        device.wait(Until.findObject(By.text("Undo")), 5000).click()
        assertEquals(marks, repo.getProgress(book.id).bookmarks)

        val wrongButton = java.util.concurrent.atomic.AtomicBoolean(false)
        val observer = launch(Dispatchers.Main.immediate) {
            PlaybackService.state.collect { state ->
                wrongButton.compareAndSet(false, !state.showPause)
            }
        }
        try {
            clickPlayerControl("Bookmarks")
            device.wait(Until.findObject(By.text("Second moment")), 5000).click()
            withTimeout(5000) { PlaybackService.state.first { it.trackIndex == 1 && it.positionMs >= 40_000 && it.playing } }
            clickPlayerControl("Chapters")
            device.wait(Until.findObject(By.desc("Go to chapter2")), 5000).click()
            withTimeout(5000) { PlaybackService.state.first { it.trackIndex == 0 && it.playing } }
            assertTrue(device.wait(Until.hasObject(By.desc("Pause")), 5000))
            assertFalse("The transport showed Play during a playing seek", wrongButton.get())
        } finally {
            observer.cancelAndJoin()
        }
    }
    @Test fun embeddedChaptersNavigateWhilePausedAndShowCurrentProgress() = runBlocking {
        val chapterName = "$name-Chapters"
        val chapterDirectory = "$directory/$chapterName"
        device.executeShellCommand("mkdir -p $chapterDirectory")
        assertEquals("", device.executeShellCommand("cp /sdcard/hearth-test-chapters.m4b $chapterDirectory/story.m4b"))
        val library = withTimeout(25_000) { repo.state.first { state -> state.books.any { it.title == chapterName } } }
        val chapterBook = library.books.first { it.title == chapterName }
        assertEquals(listOf("The Beginning", "The Journey", "The Homecoming"), chapterBook.chapters.map { it.title })
        device.wait(Until.findObject(By.text(chapterName)), 5000).click()
        clickPlayerControl("Play")
        withTimeout(5000) { PlaybackService.state.first { it.bookId == chapterBook.id } }
        assertTrue(device.wait(Until.hasObject(By.text("CHAPTER 1 OF 3")), 5000))
        onMain { repo.preferences.edit().putInt("rewind", 5).apply(); controller.play() }
        withTimeout(5000) { PlaybackService.state.first { it.playing } }
        onMain { controller.pause() }
        withTimeout(5000) { PlaybackService.state.first { !it.playing } }
        onMain { controller.seekTo(0, 20_000) }
        withTimeout(5000) { PlaybackService.state.first { it.positionMs == 20_000L } }
        clickPlayerControl("Restart chapter")
        withTimeout(5000) { PlaybackService.state.first { it.trackIndex == 0 && it.positionMs == 0L } }
        clickPlayerControl("Next chapter")
        withTimeout(5000) { PlaybackService.state.first { it.positionMs == 40_000L } }
        assertTrue(device.wait(Until.hasObject(By.text("CHAPTER 2 OF 3")), 5000))
        assertTrue(device.hasObject(By.text("The Journey")))
        assertTrue(device.hasObject(By.text("0:40 left in chapter")))
        assertFalse(onMain { controller.playWhenReady })
        delay(3200)
        clickPlayerControl("Play")
        val resumed = withTimeout(5000) { PlaybackService.state.first { it.playing } }
        assertTrue("Resume must stay in the selected chapter: $resumed", resumed.positionMs in 40_000L..42_000L)
        onMain { controller.pause(); repo.preferences.edit().putInt("rewind", 0).apply() }
        onMain { controller.setPlaybackSpeed(2f); controller.seekTo(0, 50_000) }
        assertTrue(device.wait(Until.hasObject(By.text("0:15 left in chapter")), 5000))
        clickPlayerControl("Chapters")
        assertTrue(device.wait(Until.hasObject(By.text("Current chapter · 0:15 left")), 5000))
        val chapterRow = device.findObject(By.desc("Go to The Homecoming"))
        assertTrue(chapterRow.visibleBounds.width() > 200)
        device.click(chapterRow.visibleBounds.left + 20, chapterRow.visibleBounds.centerY())
        assertTrue(device.wait(Until.hasObject(By.text("CHAPTER 3 OF 3")), 5000))
        assertEquals(80_000L, PlaybackService.state.value.positionMs)
        clickPlayerControl("Next chapter")
        assertEquals(80_000L, PlaybackService.state.value.positionMs)
        clickPlayerControl("Previous chapter")
        assertTrue(device.wait(Until.hasObject(By.text("CHAPTER 2 OF 3")), 5000))
        assertEquals(40_000L, PlaybackService.state.value.positionMs)
        onMain { controller.seekTo(0, 60_000) }
        withTimeout(5000) { PlaybackService.state.first { it.positionMs == 60_000L } }
        clickPlayerControl("Restart chapter")
        withTimeout(5000) { PlaybackService.state.first { it.positionMs == 40_000L } }
        clickPlayerControl("Previous chapter")
        withTimeout(5000) { PlaybackService.state.first { it.positionMs == 0L } }
        assertFalse(onMain { controller.playWhenReady })
        clickPlayerControl("Next chapter")
        withTimeout(5000) { PlaybackService.state.first { it.positionMs == 40_000L } }
        onMain { controller.play() }
        withTimeout(5000) { PlaybackService.state.first { it.playing } }
        clickPlayerControl("Next chapter")
        withTimeout(5000) { PlaybackService.state.first { it.playing && it.positionMs >= 80_000 } }
        assertTrue(onMain { controller.playWhenReady })
    }
    @Test fun ordinaryResumeStillRewindsButPausedSeeksKeepTheirPosition() = runBlocking {
        openBook()
        onMain { repo.preferences.edit().putInt("rewind", 5).apply(); controller.seekTo(0, 60_000); controller.play() }
        withTimeout(5000) { PlaybackService.state.first { it.playing } }
        onMain { controller.pause() }
        val paused = withTimeout(5000) { PlaybackService.state.first { !it.playing } }
        delay(3200)
        onMain { controller.play() }
        val resumed = withTimeout(5000) { PlaybackService.state.first { it.playing } }
        assertTrue("Ordinary resume should rewind five seconds", paused.positionMs - resumed.positionMs in 4000L..5500L)
        onMain { controller.pause() }
        withTimeout(5000) { PlaybackService.state.first { !it.playing } }
        onMain { controller.seekTo(0, 80_000) }
        withTimeout(5000) { PlaybackService.state.first { it.positionMs == 80_000L } }
        delay(3200)
        onMain { controller.play() }
        val sought = withTimeout(5000) { PlaybackService.state.first { it.playing } }
        assertTrue("Resume should preserve a scrubbed position", sought.positionMs in 80_000L..82_000L)
        onMain { controller.pause() }
        withTimeout(5000) { PlaybackService.state.first { !it.playing } }
        onMain { controller.seekTo(1, 0) }
        withTimeout(5000) { PlaybackService.state.first { it.trackIndex == 1 && it.positionMs == 0L } }
        delay(3200)
        onMain { controller.play() }
        val nextFile = withTimeout(5000) { PlaybackService.state.first { it.playing } }
        assertEquals("Resume should preserve the selected file", 1, nextFile.trackIndex)
        assertTrue(nextFile.positionMs < 2000)
    }
    @Test fun discoversSavedPositionOnceAndKeepsHearthProgressOnLaterScans() = runBlocking {
        val importedName = "$name-imported"
        val staging = "/sdcard/$importedName"
        val importedDirectory = "$directory/$importedName"
        val backup = positionBackupFixture()
        device.executeShellCommand("mkdir -p $staging")
        device.executeShellCommand("cp /sdcard/hearth-test.mp3 $staging/chapter2.mp3")
        device.executeShellCommand("cp /sdcard/hearth-test.mp3 $staging/chapter10.mp3")
        writeBackup("$staging/position.sabp.dat", backup)
        device.executeShellCommand("mv $staging $importedDirectory")
        val library = withTimeout(25_000) { repo.state.first { state -> state.books.any { it.title == importedName } } }
        val imported = library.books.first { it.title == importedName }
        val progress = repo.getProgress(imported.id)
        assertEquals(imported.tracks[1].uri, progress.trackUri)
        assertEquals(65_000L, progress.positionMs)
        assertEquals("Started", progress.status)
        val backupUri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(imported.id), DocumentsContract.getDocumentId(Uri.parse(imported.id)) + "/position.sabp.dat")
        assertArrayEquals(backup, context.contentResolver.openInputStream(backupUri)!!.use { it.readBytes() })
        command(PlaybackService.OPEN, Bundle().apply { putString("book", imported.id) })
        val opened = withTimeout(5000) { PlaybackService.state.first { it.bookId == imported.id } }
        assertEquals(1, opened.trackIndex)
        assertEquals(65_000L, opened.positionMs)
        assertFalse(opened.playing)
        onMain { controller.seekTo(1, 85_000) }
        withTimeout(5000) { PlaybackService.state.first { it.positionMs == 85_000L } }
        writeBackup("$importedDirectory/position.sabp.dat", positionBackupFixture(seconds = 95))
        repo.scan()
        assertEquals(85_000L, repo.getProgress(imported.id).positionMs)
        assertEquals(85_000L, LibraryRepository(context).getProgress(imported.id).positionMs)
    }
    @Test fun ignoresPositionFilesAddedAfterFirstDiscovery() = runBlocking {
        val backup = positionBackupFixture()
        writeBackup("$directory/position.sabp.dat", backup)
        repo.scan()
        assertEquals(BookProgress(), repo.getProgress(book.id))
    }
    private fun writeBackup(destination: String, bytes: ByteArray) {
        val temporary = File(context.getExternalFilesDir(null), "$name.dat")
        try {
            temporary.writeBytes(bytes)
            assertEquals("", device.executeShellCommand("cp ${temporary.absolutePath} $destination"))
            assertEquals(bytes.size.toString(), device.executeShellCommand("stat -c %s $destination").trim())
        } finally { temporary.delete() }
    }
    private fun clickPlayerControl(description: String) {
        device.wait(Until.findObject(By.desc(description)), 5000).click()
    }
    private suspend fun openBook() {
        command(PlaybackService.OPEN, Bundle().apply { putString("book", book.id); putBoolean("play", false) })
        withTimeout(5000) { PlaybackService.state.first { it.bookId == book.id } }
    }
    private fun command(action: String, args: Bundle) {
        val future = onMain { controller.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args) }
        assertEquals(0, future.get(5, TimeUnit.SECONDS).resultCode)
    }
    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(block()) }
        return result.get()
    }
}
