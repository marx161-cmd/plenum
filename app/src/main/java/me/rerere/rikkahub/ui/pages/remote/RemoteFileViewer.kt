package me.rerere.rikkahub.ui.pages.remote

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.components.richtext.MaterialMarkdown
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import java.io.File

private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
private val TEXT_EXT = setOf("txt", "log", "json", "yaml", "yml", "kt", "py", "sh", "glsl", "toml", "ini", "csv", "xml", "html", "css", "js", "ts", "c", "h", "cpp", "rs", "go", "java", "conf", "service", "md")
private const val MAX_INLINE_TEXT = 512 * 1024

/** Show a file fetched from comrade: image viewer, markdown, code/text, otherwise hand it to another app. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteFileViewer(
    file: File,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onOpenExternally: () -> Unit,
) {
    val ext = file.extension.lowercase()
    when {
        ext in IMAGE_EXT -> ImagePreviewDialog(
            images = listOf(file.toUri().toString()),
            actions = { TextButton(onClick = onSave) { Text(stringResource(R.string.remote_save)) } },
            onDismissRequest = onDismiss,
        )
        (ext in TEXT_EXT || ext.isEmpty()) && file.length() <= MAX_INLINE_TEXT -> {
            val content = remember(file) { runCatching { file.readText() }.getOrElse { "" } }
            ModalBottomSheet(onDismissRequest = onDismiss) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 24.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(file.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = onSave) { Text(stringResource(R.string.remote_save)) }
                        TextButton(onClick = onOpenExternally) { Text(stringResource(R.string.remote_open_externally)) }
                    }
                    if (ext == "md") MaterialMarkdown(content = content) else HighlightCodeBlock(code = content, language = ext.ifEmpty { "text" })
                }
            }
        }
        else -> LaunchedEffect(file) {
            onOpenExternally()
            onDismiss()
        }
    }
}

/** ACTION_VIEW through the app's FileProvider (the cache dir is exported in file_paths.xml). */
fun Context.openRemoteFileExternally(file: File) {
    val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, contentResolver.getType(uri) ?: "*/*")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { startActivity(Intent.createChooser(intent, null)) }
}
