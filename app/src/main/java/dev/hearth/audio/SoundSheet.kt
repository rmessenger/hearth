@file:OptIn(ExperimentalMaterial3Api::class)
package dev.hearth.audio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private enum class SoundPreset(val setting: Int, val label: String, val description: String, val icon: ImageVector) {
    Flat(0, "Flat", "Original tonal balance", Icons.Rounded.Remove),
    ClearVoice(1, "Clear voice", "Emphasize speech frequencies", Icons.Rounded.RecordVoiceOver),
    WarmBass(2, "Warm bass", "Emphasize lower tones", Icons.Rounded.GraphicEq)
}

@Composable
internal fun SoundSheet(repo: LibraryRepository, casting: Boolean, change: () -> Unit, dismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Text("Sound", Modifier.semantics { heading() }, fontFamily = FontFamily.Serif, fontSize = 28.sp)
            Text(if (casting) "Casting" else "Applies to all books on this phone", Modifier.padding(top = 2.dp, bottom = 12.dp),
                color = colors.onSurfaceVariant)
            HorizontalDivider(color = colors.outlineVariant)
            Spacer(Modifier.height(14.dp))
            if (casting) {
                Text("Sound controls are on your Cast device", style = MaterialTheme.typography.titleSmall)
                Text("Use its volume controls while casting. Equalizer and boost are available during phone playback.",
                    Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            } else {
                var preset by remember { mutableIntStateOf(repo.preferences.getInt("equalizer", 0)) }
                var boost by remember { mutableIntStateOf(repo.preferences.getInt("boost", 0).coerceIn(0, 9)) }
                Text("Equalizer", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SoundPreset.entries.forEach { option ->
                        val selected = option.setting == preset
                        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                            .background(if (selected) colors.secondaryContainer else Color.Transparent)
                            .selectable(selected, role = Role.RadioButton) {
                                preset = option.setting
                                repo.preferences.edit().putInt("equalizer", preset).apply()
                                change()
                            }.heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            val foreground = if (selected) colors.onSecondaryContainer else colors.onSurface
                            Icon(option.icon, null, Modifier.size(20.dp), tint = foreground)
                            Column(Modifier.weight(1f)) {
                                Text(option.label, style = MaterialTheme.typography.titleSmall, color = foreground)
                                Text(option.description, style = MaterialTheme.typography.bodySmall,
                                    color = if (selected) foreground else colors.onSurfaceVariant)
                            }
                            if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = foreground)
                        }
                    }
                }
                val boostLabel = if (boost == 0) "0 dB" else "+$boost dB"
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Volume boost", style = MaterialTheme.typography.titleSmall)
                    Text(boostLabel, color = colors.primary, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
                }
                Slider(value = boost.toFloat(), onValueChange = { boost = it.roundToInt() }, valueRange = 0f..9f, steps = 8,
                    onValueChangeFinished = { repo.preferences.edit().putInt("boost", boost).apply(); change() },
                    modifier = Modifier.semantics { contentDescription = "Adjust volume boost"; stateDescription = boostLabel },
                    colors = SliderDefaults.colors(activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("0 dB", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    Text("+9 dB", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                Text("High boost can distort loud recordings.", Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
