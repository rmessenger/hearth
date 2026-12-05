package dev.hearth.audio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp

@Composable
internal fun CharactersSheet(book: Book, characters: List<CharacterNote>, startAdding: Boolean,
    save: (String?, String, String) -> Unit, remove: (String) -> Unit, snackbar: SnackbarData?,
    snackbarBounds: IntRect, dismiss: () -> Unit) {
    val scroll = rememberLazyListState()
    var adding by rememberSaveable { mutableStateOf(startAdding) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    fun edit(character: CharacterNote?) {
        adding = character == null
        editingId = character?.id
        name = character?.name.orEmpty()
        note = character?.note.orEmpty()
    }
    fun finish() {
        adding = false
        editingId = null
    }
    val editor: @Composable ((() -> Unit)?) -> Unit = { delete ->
        CharacterEditor(name, note, { name = it }, { note = it }, cancel = ::finish, delete = delete,
            save = { save(editingId, name, note); finish() })
    }

    BookListSheet("Characters", book.title, scroll, dismiss, snackbar, snackbarBounds) { _, keepHeight ->
        item(key = "add-character") {
            if (adding) editor(null) else Surface(onClick = { edit(null) }, shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.PersonAdd, null)
                    Text("Add character", style = MaterialTheme.typography.titleSmall)
                }
            }
        }
        if (characters.isEmpty() && !adding) item {
            Text("No characters added yet.", Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(characters.asReversed(), key = { it.id }) { character ->
            if (editingId == character.id) editor {
                keepHeight()
                remove(character.id)
                finish()
            } else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(character.name, style = MaterialTheme.typography.titleSmall)
                    if (character.note.isNotEmpty()) Text(character.note, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { edit(character) }) {
                    Icon(Icons.Rounded.Edit, "Edit ${character.name}", Modifier.size(20.dp))
                }
            }
            if (character.id != characters.first().id) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun CharacterEditor(name: String, note: String, changeName: (String) -> Unit, changeNote: (String) -> Unit,
    cancel: () -> Unit, delete: (() -> Unit)?, save: () -> Unit) {
    val focus = remember { FocusRequester() }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(name, changeName, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Name") },
            singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next))
        OutlinedTextField(note, changeNote, Modifier.fillMaxWidth(), label = { Text("Note (optional)") }, maxLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (delete != null) IconButton(onClick = delete) { Icon(Icons.Rounded.DeleteOutline, "Delete character") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = cancel) { Text("Cancel") }
            TextButton(onClick = save, enabled = name.isNotBlank()) { Text("Save") }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}
