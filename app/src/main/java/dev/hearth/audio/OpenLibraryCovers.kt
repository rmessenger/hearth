package dev.hearth.audio

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer

internal class OpenLibraryCovers {
    data class Artwork(val bytes: ByteArray, val ratio: Float)

    private var nextRequestAt = 0L

    suspend fun find(title: String, author: String): Artwork? {
        val fullTitle = title.replace('_', ' ').trim()
        val shortTitle = title.substringBefore('_').trim()
        val titles = listOf(fullTitle, shortTitle).filter { it.length >= 3 }.distinct()
        val knownAuthors = author.split(" - ", " / ", ";", " & ").map(::normalized).toSet()
        val matches = titles.firstNotNullOfOrNull { candidate ->
            val url = Uri.parse("https://openlibrary.org/search.json").buildUpon()
                .appendQueryParameter("title", candidate)
                .appendQueryParameter("fields", "key,title,author_name,cover_i")
                .appendQueryParameter("limit", "10")
                .build()
            val books = objects(json(url.toString()).optJSONArray("docs"))
                .filter { normalized(it.optString("title")) == normalized(candidate) }
            val authorMatches = books.filter { book ->
                authors(book).any { it in knownAuthors }
            }
            val selected = when {
                authorMatches.isNotEmpty() -> authorMatches
                author.isBlank() && sameAuthor(books) -> books
                else -> emptyList()
            }
            selected.takeIf { it.isNotEmpty() }
        } ?: return null

        val editions = matches.take(2).flatMap { work ->
            val key = work.optString("key")
            if (key.matches(Regex("/works/OL[0-9]+W"))) {
                objects(json("https://openlibrary.org$key/editions.json?limit=100").optJSONArray("entries"))
            } else emptyList()
        }
        val editionCovers = editions.mapNotNull { edition ->
            val format = edition.optString("physical_format")
            val rank = when {
                format.contains("audiobook", ignoreCase = true) -> 0
                audioFormat.containsMatchIn(format) -> 1
                else -> 3
            }
            val cover = edition.optJSONArray("covers")?.optInt(0) ?: 0
            if (cover > 0) cover to rank else null
        }
        val defaults = matches.map { it.optInt("cover_i") to 2 }
        val covers = (editionCovers + defaults).sortedBy { it.second }
            .map { it.first }.filter { it > 0 }.distinct().take(6)
        for (id in covers) {
            val bytes = request("https://covers.openlibrary.org/b/id/$id-L.jpg?default=false", 3 * 1024 * 1024) ?: continue
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth in 20..4096 && bounds.outHeight in 20..4096) {
                return Artwork(bytes, bounds.outWidth.toFloat() / bounds.outHeight)
            }
        }
        return null
    }

    private suspend fun json(url: String): JSONObject =
        JSONObject(request(url, 4 * 1024 * 1024)?.decodeToString() ?: throw IOException("Missing catalog response"))

    private suspend fun request(url: String, limit: Int): ByteArray? {
        delay((nextRequestAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        nextRequestAt = SystemClock.elapsedRealtime() + 1100
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 6_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("User-Agent", "Hearth (https://github.com/rmessenger/hearth)")
            when (val status = connection.responseCode) {
                HttpURLConnection.HTTP_NOT_FOUND -> return null
                HttpURLConnection.HTTP_OK -> Unit
                else -> throw IOException("Open Library returned HTTP $status")
            }
            if (connection.contentLengthLong > limit) return null
            return connection.inputStream.use { it.readNBytes(limit + 1) }.takeIf { it.size <= limit }
        } catch (error: IOException) {
            throw IOException("Could not read Open Library endpoint: ${connection.url.host}", error)
        } finally {
            connection.disconnect()
        }
    }

    private fun objects(array: JSONArray?): List<JSONObject> =
        List(array?.length() ?: 0) { array?.optJSONObject(it) }.filterNotNull()

    private fun sameAuthor(books: List<JSONObject>): Boolean {
        if (books.size <= 1) return true
        val primaryAuthors = books.map { normalized(it.optJSONArray("author_name")?.optString(0).orEmpty()) }
        return primaryAuthors.first().isNotBlank() && primaryAuthors.distinct().size == 1
    }

    private fun authors(book: JSONObject): Set<String> {
        val names = book.optJSONArray("author_name") ?: return emptySet()
        return (0 until names.length()).map { normalized(names.optString(it)) }.filter { it.isNotBlank() }.toSet()
    }

    private fun normalized(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD).replace(marks, "")
            .lowercase().replace(nonWord, " ").trim()

    private val marks = Regex("\\p{M}+")
    private val nonWord = Regex("[^\\p{L}\\p{N}]+")
    private val audioFormat = Regex("audio|mp3|cassette|sound recording|spoken word", RegexOption.IGNORE_CASE)
}
