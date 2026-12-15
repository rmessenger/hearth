package dev.hearth.audio

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalContext

internal fun ContentResolver.persistLibraryAccess(uri: Uri) {
    try {
        takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    } catch (_: SecurityException) {
        // Read-only providers are still usable for listening.
        takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeleteBookDialog(book: Book, root: Uri?, deleting: Boolean, dismiss: () -> Unit, confirm: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    fun canWrite() = resolver.persistedUriPermissions.any { it.uri == root && it.isWritePermission }
    var writable by remember(root) { mutableStateOf(canWrite()) }
    var accessError by remember { mutableStateOf<String?>(null) }
    val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        when {
            uri == null -> dismiss()
            uri != root -> accessError = "That’s a different folder. Choose your current audiobook folder."
            else -> {
                try {
                    resolver.persistLibraryAccess(uri)
                    writable = canWrite()
                } catch (_: SecurityException) {
                    writable = false
                }
                if (!writable) accessError = "Android didn’t allow changes to this folder. Check its write permissions."
            }
        }
    }
    val count = book.tracks.size
    val audio = if (count == 1) "1 audio file" else "$count audio files"
    var showProgress by remember { mutableStateOf(deleting) }
    LaunchedEffect(deleting) {
        if (deleting) {
            delay(200)
            showProgress = true
        }
    }
    BasicAlertDialog(onDismissRequest = { if (!deleting) dismiss() }) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            if (showProgress) {
                Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text("Deleting book…")
                }
            } else {
                Column(Modifier.padding(24.dp)) {
                    Text(if (writable) "Delete book?" else "Allow file deletion?", style = MaterialTheme.typography.headlineSmall)
                    val message = if (writable) {
                        "This permanently removes “${book.title}” from your library and deletes $audio from your device, " +
                            "along with any recognized cover art, saved progress, bookmarks and character notes."
                    } else {
                        accessError ?: "Choose your audiobook folder again to let Hearth delete files. You’ll confirm before anything is deleted."
                    }
                    Text(message, Modifier.weight(1f, fill = false).padding(top = 16.dp, bottom = 24.dp)
                        .verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        TextButton(onClick = { if (!deleting) dismiss() }) { Text("Cancel") }
                        if (writable) {
                            TextButton(onClick = { if (!deleting) confirm() }) {
                                Text("Delete", color = MaterialTheme.colorScheme.error)
                            }
                        } else {
                            TextButton(onClick = { chooseFolder.launch(root) }) { Text("Choose folder") }
                        }
                    }
                }
            }
        }
    }
}
