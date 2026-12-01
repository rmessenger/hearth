@file:OptIn(ExperimentalMaterial3Api::class)
package dev.hearth.audio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private const val ticksPerUnit = 20
private const val minimumTick = 10
private val presetTicks = listOf(20, 25, 30, 40)
private fun rateLabel(tick: Int) = (tick.toFloat() / ticksPerUnit).toString().removeSuffix(".0") + "×"

@Composable
internal fun PlaybackSpeedSheet(speed: Float, change: (Float) -> Unit, dismiss: () -> Unit, maximum: Float) {
    val maximumTick = (maximum * ticksPerUnit).roundToInt()
    var tick by remember(speed, maximum) {
        mutableIntStateOf((speed * ticksPerUnit).roundToInt().coerceIn(minimumTick, maximumTick))
    }
    fun applyTick(value: Int) {
        tick = value.coerceIn(minimumTick, maximumTick)
        change(tick.toFloat() / ticksPerUnit)
    }
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).background(colors.surfaceContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Speed, null, Modifier.size(22.dp), tint = colors.primary)
                }
                Spacer(Modifier.width(12.dp))
                Text("Playback speed", fontFamily = FontFamily.Serif, fontSize = 28.sp)
            }
            Spacer(Modifier.height(18.dp))
            Surface(shape = RoundedCornerShape(18.dp), color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        IconButton(onClick = { applyTick(tick - 1) }, enabled = tick > minimumTick) {
                            Icon(Icons.Rounded.Remove, "Decrease speed by 0.05×")
                        }
                        Text("%.2f×".format(tick.toFloat() / ticksPerUnit), modifier = Modifier.weight(1f),
                            style = LocalTextStyle.current.copy(fontFeatureSettings = "lnum, tnum"),
                            fontFamily = FontFamily.Serif, fontSize = 44.sp, lineHeight = 50.sp, textAlign = TextAlign.Center)
                        IconButton(onClick = { applyTick(tick + 1) }, enabled = tick < maximumTick) {
                            Icon(Icons.Rounded.Add, "Increase speed by 0.05×")
                        }
                    }
                    Slider(value = tick.toFloat() / ticksPerUnit, onValueChange = { tick = (it * ticksPerUnit).roundToInt() },
                        valueRange = 0.5f..maximum, steps = maximumTick - minimumTick - 1,
                        onValueChangeFinished = { applyTick(tick) }, modifier = Modifier.semantics {
                            contentDescription = "Adjust playback speed"
                            stateDescription = rateLabel(tick)
                        },
                        colors = SliderDefaults.colors(inactiveTrackColor = colors.onSecondaryContainer.copy(alpha = 0.25f),
                            activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(rateLabel(minimumTick), style = MaterialTheme.typography.labelMedium)
                        Text(rateLabel(maximumTick), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Presets", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            BoxWithConstraints {
                val columns = if (maxWidth >= 260.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) 4 else 2
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    presetTicks.chunked(columns).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { preset ->
                                val selected = tick == preset
                                Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                                    .background(if (selected) colors.primary else colors.surfaceContainer)
                                    .selectable(selected, role = Role.RadioButton) { applyTick(preset) }
                                    .heightIn(min = 48.dp).padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                    Text(rateLabel(preset), fontWeight = FontWeight.SemiBold, color = if (selected) colors.onPrimary else colors.onSurface)
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (maximum == 2f) "Saved for this book. Cast supports up to 2×." else "Saved for this book. Pitch stays natural.",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                TextButton(onClick = dismiss) { Text("Done") }
            }
        }
    }
}
