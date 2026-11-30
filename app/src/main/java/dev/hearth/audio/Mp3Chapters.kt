@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.hearth.audio

import androidx.media3.extractor.metadata.id3.ChapterFrame
import androidx.media3.extractor.metadata.id3.Id3Decoder
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

internal object Mp3Chapters {
    private const val MAX_TAG_BYTES = 16 * 1024 * 1024

    fun read(input: InputStream): List<Chapter> {
        val stream = DataInputStream(input)
        val header = ByteArray(Id3Decoder.ID3_HEADER_LENGTH)
        val tag = try {
            stream.readFully(header)
            if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte() ||
                header[3].toInt() !in 3..4) return emptyList()
            var size = 0
            for (index in 6..9) {
                val part = header[index].toInt()
                if (part < 0) return emptyList()
                size = (size shl 7) or part
            }
            if (size !in 1..MAX_TAG_BYTES) return emptyList()
            header.copyOf(header.size + size).also { stream.readFully(it, header.size, size) }
        } catch (_: EOFException) {
            return emptyList()
        }

        val metadata = try {
            Id3Decoder(Id3Decoder.NO_ARTWORK_PREDICATE).decode(tag, tag.size)
        } catch (_: IndexOutOfBoundsException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        } ?: return emptyList()
        return (0 until metadata.length()).mapNotNull { metadata[it] as? ChapterFrame }
            .filter { it.startTimeMs >= 0 }.sortedBy { it.startTimeMs }.distinctBy { it.startTimeMs }
            .mapIndexed { index, frame ->
                Chapter(frame.title?.value?.takeIf { it.isNotBlank() } ?: "Chapter ${index + 1}", frame.startTimeMs.toLong())
            }
    }
}
