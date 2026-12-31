@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lad.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lad.R
import dev.lad.data.Track
import dev.lad.i18n.rememberText
import dev.lad.util.attempt
import kotlinx.coroutines.launch

@Composable
fun DuplicatesScreen(tracks: List<Track>, vm: LadViewModel) {
    val strings = rememberText()
    val scope = rememberCoroutineScope()
    val hidden by vm.hidden.collectAsStateWithLifecycle()
    var groups by remember { mutableStateOf<List<List<Track>>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0 to 0) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { BitsTitle(strings[R.string.keep_your_favourites]) }
        item { Text(strings[R.string.find_identical_files_using_sha_256]) }
        item {
            Button(
                {
                    busy = true
                    done = false
                    error = null
                    scope.launch {
                        try {
                            attempt {
                                    vm.mediaTools.duplicates(tracks) { a, b ->
                                        scope.launch { progress = a to b }
                                    }
                                }
                                .onSuccess {
                                    groups = it
                                    done = true
                                }
                                .onFailure { error = it.message }
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                shapes = androidx.compose.material3.ButtonDefaults.shapes(),
            ) {
                Text(
                    if (busy) strings.format(R.string.comparing, progress.first, progress.second)
                    else strings[R.string.find_duplicates]
                )
            }
        }
        if (busy) item { LinearWavyProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (done && groups.isEmpty())
            item {
                EmptyState(
                    strings[R.string.no_identical_files_found],
                    strings[R.string.find_identical_files_using_sha_256],
                )
            }
        groups.forEachIndexed { i, group ->
            item {
                SectionTitle(
                    strings.format(R.string.copies, i + 1),
                    strings.plural(R.plurals.identical_files, group.size, group.size),
                )
            }
            item("dup-group-$i") {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    group.forEachIndexed { idx, t ->
                        Surface(
                            shape = segmentedItemShape(idx, group.size),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    strings.metadata(t.title),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    "${t.artist} · ${strings.folder(dev.lad.domain.FolderRules.folder(t.path))}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                FilledTonalButton(
                                    onClick = {
                                        vm.hide(t)
                                        groups =
                                            groups
                                                .map { rows -> rows.filter { it.id != t.id } }
                                                .filter { it.size >= 2 }
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Text(strings[R.string.hide_this_copy])
                                }
                            }
                        }
                    }
                }
            }
        }
        if (hidden.isNotEmpty()) {
            item {
                SectionTitle(
                    strings[R.string.hidden_files],
                    strings[R.string.audio_files_stay_on_your_device],
                )
            }
            item("hidden-group") {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    hidden.forEachIndexed { idx, edit ->
                        Surface(
                            shape = segmentedItemShape(idx, hidden.size),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ListItem(
                                headlineContent = {
                                    Text(
                                        strings.metadata(edit.title),
                                        maxLines = 1,
                                        overflow =
                                            androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        strings.metadata(edit.artist),
                                        maxLines = 1,
                                        overflow =
                                            androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                },
                                colors =
                                    ListItemDefaults.colors(
                                        containerColor = androidx.compose.ui.graphics.Color.Transparent
                                    ),
                                trailingContent = {
                                    FilledTonalButton(
                                        { vm.unhide(edit.trackId) },
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(strings[R.string.restore])
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
