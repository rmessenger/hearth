package dev.hearth.audio

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class Mp3ChaptersTest {
    private val expected = listOf(Chapter("The Shore", 0), Chapter("Le départ", 500))

    @Test fun readsChapterTitlesAndTimesFromBothId3Versions() {
        for (version in listOf(3, 4)) {
            val tag = InstrumentationRegistry.getInstrumentation().context.assets.open("chapters-v2${version}.id3")
            tag.use { assertEquals(expected, Mp3Chapters.read(it)) }
        }
    }

    @Test fun ignoresAnUntaggedMp3() {
        assertEquals(emptyList<Chapter>(), Mp3Chapters.read(ByteArray(32).inputStream()))
    }

    @Test fun ignoresTruncatedTag() {
        val header = byteArrayOf(0x49, 0x44, 0x33, 4, 0, 0, 0, 0, 1, 0)
        assertEquals(emptyList<Chapter>(), Mp3Chapters.read(header.inputStream()))
    }
}
