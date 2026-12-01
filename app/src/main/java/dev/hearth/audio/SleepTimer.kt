package dev.hearth.audio

sealed interface SleepTimer {
    data object Off : SleepTimer

    data class Countdown(val minutes: Long, val deadlineMs: Long, val addedMinutes: Long = 0) : SleepTimer {
        val totalMinutes get() = minutes + addedMinutes
        fun remainingMs(now: Long) = (deadlineMs - now).coerceAtLeast(0)
        fun extend(extra: Long) = copy(deadlineMs = deadlineMs + extra * 60_000, addedMinutes = addedMinutes + extra)
        companion object {
            fun start(minutes: Long, now: Long) = Countdown(minutes, now + minutes * 60_000)
        }
    }

    data class Chapter(val bookId: String, val chapter: BookChapter, val endsWithinFile: Boolean) : SleepTimer
    data class Ended(val minutes: Long, val endedAtMs: Long, val pausedPlayback: Boolean) : SleepTimer
}

internal fun countdownLabel(remainingMs: Long) = BookMath.time((remainingMs + 999) / 1000 * 1000)
