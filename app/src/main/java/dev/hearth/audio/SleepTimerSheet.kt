@file:OptIn(ExperimentalMaterial3Api::class)
package dev.hearth.audio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val durations = listOf(5, 10, 15, 30, 45, 60)

@Composable
internal fun SleepTimerSheet(book: Book, state: PlaybackState, start: (Int) -> Unit, extend: (Int) -> Unit,
    endOfChapter: () -> Unit, turnOff: () -> Unit, dismiss: () -> Unit) {
    val timer = state.sleepTimer
    val active = timer is SleepTimer.Countdown || timer is SleepTimer.Chapter
    var changing by rememberSaveable(active) { mutableStateOf(false) }
    val chapter = (timer as? SleepTimer.Chapter)?.chapter
        ?: book.chapters.getOrNull(BookMath.chapterIndex(book, state.trackIndex, state.positionMs))
    val chapterLeft = chapter?.let { BookMath.chapterRemaining(it, state.positionMs, state.speed) } ?: 0
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        BackHandler(enabled = changing) { changing = false }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (changing) IconButton(onClick = { changing = false }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to timer") }
                else Box(Modifier.size(44.dp).background(colors.surfaceContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Bedtime, null, Modifier.size(22.dp), tint = colors.primary)
                }
                Spacer(Modifier.width(12.dp))
                Text(if (changing) "Change timer" else "Sleep timer", fontFamily = FontFamily.Serif, fontSize = 28.sp)
            }
            Spacer(Modifier.height(18.dp))
            if (active && !changing) {
                ActiveTimer(state, chapterLeft, extend, { changing = true }, turnOff)
            } else {
                if (timer is SleepTimer.Ended) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.PauseCircle, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Timer ended", fontWeight = FontWeight.SemiBold)
                    }
                    val explanation = when {
                        timer.minutes == 0L -> "Playback paused at the end of the chapter."
                        timer.pausedPlayback -> "Playback paused after ${timer.minutes} minutes."
                        else -> "Your ${timer.minutes} min timer finished while playback was paused."
                    }
                    Text(explanation, Modifier.padding(top = 4.dp), color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(16.dp))
                }
                Text(when {
                    changing -> "Set a new timer from now"
                    timer is SleepTimer.Ended -> "Set another timer"
                    else -> "Stop after"
                }, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(8.dp))
                BoxWithConstraints {
                    val columns = if (maxWidth >= 322.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) 6 else 3
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        durations.chunked(columns).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                row.forEach { minutes ->
                                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainer)
                                        .clickable(role = Role.Button) { start(minutes) }.heightIn(min = 48.dp).padding(vertical = 10.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(minutes.toString(), fontSize = 23.sp, fontFamily = FontFamily.Serif)
                                        Text("min", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = colors.outlineVariant)
                if (chapter != null) Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = endOfChapter),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.MenuBook, null)
                    Spacer(Modifier.width(12.dp))
                    Text("End of chapter", Modifier.weight(1f))
                    if (chapter.durationMs > 0) Text("${countdownLabel(chapterLeft)} left", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (timer == SleepTimer.Off) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = dismiss),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.TimerOff, null)
                    Spacer(Modifier.width(12.dp))
                    Text("Off", Modifier.weight(1f))
                    Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = colors.primary)
                }
            }
        }
    }
}

@Composable
private fun ActiveTimer(state: PlaybackState, chapterLeft: Long, extend: (Int) -> Unit, change: () -> Unit, turnOff: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val timed = state.sleepTimer as? SleepTimer.Countdown
    val chapter = (state.sleepTimer as? SleepTimer.Chapter)?.chapter
    val remaining = if (timed == null) chapterLeft else state.sleepRemainingMs
    val elapsed = if (timed != null) timed.totalMinutes * 60_000 - remaining else state.positionMs - (chapter?.startMs ?: 0L)
    val duration = timed?.let { it.totalMinutes * 60_000 } ?: chapter?.durationMs ?: 0L
    Column(Modifier.fillMaxWidth().background(colors.secondaryContainer, RoundedCornerShape(18.dp)).padding(horizontal = 18.dp, vertical = 16.dp)) {
        CompositionLocalProvider(LocalContentColor provides colors.onSecondaryContainer) {
            Text(if (timed != null) "${timed.totalMinutes} min timer" else "End of chapter", fontWeight = FontWeight.SemiBold)
            if (duration > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(countdownLabel(remaining), fontFamily = FontFamily.Serif, fontSize = 45.sp, lineHeight = 54.sp)
                Spacer(Modifier.width(8.dp))
                Text("left", fontSize = 17.sp)
            }
            val detail = when {
                chapter != null -> chapter.title
                timed != null && timed.addedMinutes > 0 -> "${timed.minutes} min + ${timed.addedMinutes} min added · ${BookMath.time(elapsed)} elapsed"
                else -> "${BookMath.time(elapsed)} elapsed"
            }
            Text(detail, style = MaterialTheme.typography.bodyMedium)
            if (duration > 0) {
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().height(4.dp).background(colors.onSecondaryContainer.copy(alpha = 0.16f), CircleShape)) {
                    Spacer(Modifier.fillMaxWidth((elapsed.toFloat() / duration).coerceIn(0f, 1f)).fillMaxHeight().background(colors.onSecondaryContainer, CircleShape))
                }
            }
        }
    }
    if (timed != null) {
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(5, 10).forEach { minutes ->
                FilledTonalButton(onClick = { extend(minutes) }, Modifier.weight(1f).heightIn(min = 48.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.surfaceContainer, contentColor = colors.onSurface)) {
                    Text("+$minutes min", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = change) { Text("Change timer") }
        TextButton(onClick = turnOff) { Text("Turn off", color = colors.onSurfaceVariant) }
    }
}
