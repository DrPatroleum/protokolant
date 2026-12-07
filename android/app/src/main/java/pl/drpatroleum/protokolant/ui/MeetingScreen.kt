package pl.drpatroleum.protokolant.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.drpatroleum.protokolant.ProtokolantApp
import pl.drpatroleum.protokolant.data.MeetingStatus
import pl.drpatroleum.protokolant.export.ExportFormat
import pl.drpatroleum.protokolant.export.Exporter
import pl.drpatroleum.protokolant.processing.TextTools
import pl.drpatroleum.protokolant.service.ProcessingService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeetingScreen(id: String, onBack: () -> Unit, onModels: () -> Unit) {
    val app = ProtokolantApp.instance
    val store = app.store
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val meetings by store.meetings.collectAsState()
    val m = meetings.firstOrNull { it.id == id }
    if (m == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    var tab by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var note by remember(id, m.status) { mutableStateOf(store.readNote(id)) }
    var transcript by remember(id, m.status) { mutableStateOf(store.readTranscript(id)) }
    var draft by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var askAccept by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    var askRename by remember { mutableStateOf(false) }
    var askRedo by remember { mutableStateOf<String?>(null) }

    val hasNote = note.isNotBlank()
    val hasTranscript = transcript.isNotBlank()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(m.title, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = { if (editing) editing = false else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wstecz")
                    }
                },
                actions = {
                    if (editing) {
                        IconButton(onClick = {
                            if (tab == 0) {
                                store.writeNote(id, draft); note = draft
                            } else {
                                store.writeTranscript(id, draft); transcript = draft
                            }
                            editing = false
                        }) { Icon(Icons.Default.Check, contentDescription = "Zapisz") }
                    } else {
                        if ((tab == 0 && hasNote) || (tab == 1 && hasTranscript)) {
                            IconButton(onClick = { draft = if (tab == 0) note else transcript; editing = true }) {
                                Icon(Icons.Default.Edit, contentDescription = "Edytuj")
                            }
                        }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Więcej") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Zmień tytuł") }, onClick = { menu = false; askRename = true })
                            if (!m.isProcessing && hasTranscript) {
                                DropdownMenuItem(text = { Text("Napisz notatkę od nowa") }, onClick = { menu = false; askRedo = "note" })
                            }
                            if (!m.isProcessing && !m.audioDeleted) {
                                DropdownMenuItem(text = { Text("Przetwórz od nowa (transkrypcja i notatka)") }, onClick = { menu = false; askRedo = "all" })
                            }
                            if (!m.audioDeleted && !m.isProcessing) {
                                DropdownMenuItem(text = { Text("Usuń tylko nagranie dźwiękowe") }, onClick = {
                                    menu = false; store.deleteAudio(id)
                                    Toast.makeText(context, "Nagranie usunięte", Toast.LENGTH_SHORT).show()
                                })
                            }
                            DropdownMenuItem(text = { Text("Usuń całe spotkanie", color = Danger) }, onClick = { menu = false; askDelete = true })
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            if (m.status == MeetingStatus.DONE && !editing) {
                Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedButton(onClick = { showExport = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.IosShare, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Eksportuj")
                        }
                        if (!m.accepted) {
                            Button(onClick = { askAccept = true }, modifier = Modifier.weight(1f)) { Text("Akceptuję") }
                        }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            if (m.status != MeetingStatus.DONE) {
                StatusCard(m, onResume = {
                    if (!app.models.allRequiredReady()) onModels() else ProcessingService.enqueue(context, id)
                }, onPause = { ProcessingService.cancel(context, id) })
            } else if (m.accepted) {
                Text(
                    if (m.audioDeleted) "Zaakceptowane. Nagranie dźwiękowe usunięte." else "Zaakceptowane.",
                    style = MaterialTheme.typography.bodySmall, color = Ok,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            WorkTimes(m)
            if (hasNote || hasTranscript) {
                TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
                    Tab(selected = tab == 0, onClick = { if (!editing) tab = 0 }, text = { Text("Notatka") })
                    Tab(selected = tab == 1, onClick = { if (!editing) tab = 1 }, text = { Text("Transkrypcja") })
                }
                if (editing) {
                    OutlinedTextField(
                        value = draft, onValueChange = { draft = it },
                        modifier = Modifier.fillMaxSize().padding(12.dp),
                        textStyle = MaterialTheme.typography.bodyMedium,
                    )
                } else if (tab == 0) {
                    if (hasNote) NoteView(note) else Placeholder("Notatka jeszcze nie jest gotowa.")
                } else {
                    if (hasTranscript) TranscriptView(transcript) else Placeholder("Transkrypcja jeszcze nie jest gotowa.")
                }
            }
        }
    }

    if (showExport) {
        ExportDialog(
            title = m.title,
            note = note,
            transcript = transcript,
            onDismiss = { showExport = false },
        )
    }

    if (askAccept) {
        AlertDialog(
            onDismissRequest = { askAccept = false },
            title = { Text("Akceptujesz transkrypcję i notatkę?") },
            text = {
                Text(
                    if (m.audioDeleted) "Spotkanie zostanie oznaczone jako sprawdzone."
                    else "Możesz teraz usunąć nagranie dźwiękowe. Transkrypcja i notatka zostaną. Usunięcia nagrania nie da się cofnąć.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askAccept = false
                    store.update(id) { it.copy(accepted = true) }
                    if (!m.audioDeleted) store.deleteAudio(id)
                    showExport = true
                }) { Text(if (m.audioDeleted) "Akceptuję" else "Akceptuję i usuń nagranie", color = if (m.audioDeleted) MaterialTheme.colorScheme.primary else Danger) }
            },
            dismissButton = {
                TextButton(onClick = {
                    askAccept = false
                    store.update(id) { it.copy(accepted = true) }
                    showExport = true
                }) { Text(if (m.audioDeleted) "Anuluj" else "Akceptuję, zostaw nagranie") }
            },
        )
    }

    if (askDelete) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text("Usunąć całe spotkanie?") },
            text = { Text("Zostaną usunięte nagranie, transkrypcja i notatka. Tego nie da się cofnąć.") },
            confirmButton = {
                TextButton(onClick = {
                    askDelete = false
                    if (m.isProcessing) ProcessingService.cancel(context, id)
                    store.delete(id)
                    onBack()
                }) { Text("Usuń", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Anuluj") } },
        )
    }

    if (askRename) {
        var t by remember { mutableStateOf(m.title) }
        AlertDialog(
            onDismissRequest = { askRename = false },
            title = { Text("Tytuł spotkania") },
            text = { OutlinedTextField(value = t, onValueChange = { t = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    askRename = false
                    val title = t.trim().ifBlank { m.title }
                    store.update(id) { it.copy(title = title, titleFromUser = true) }
                    if (hasNote && note.startsWith("# ")) {
                        val updated = "# $title\n" + note.substringAfter('\n', "")
                        store.writeNote(id, updated); note = updated
                    }
                }) { Text("Zapisz") }
            },
            dismissButton = { TextButton(onClick = { askRename = false }) { Text("Anuluj") } },
        )
    }

    askRedo?.let { what ->
        AlertDialog(
            onDismissRequest = { askRedo = null },
            title = { Text(if (what == "note") "Napisać notatkę od nowa?" else "Przetworzyć od nowa?") },
            text = {
                Text(
                    if (what == "note") "Obecna notatka zostanie zastąpiona nową, napisaną na podstawie aktualnej transkrypcji (z Twoimi poprawkami)."
                    else "Transkrypcja i notatka zostaną zrobione od nowa z nagrania. Twoje poprawki zostaną utracone.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askRedo = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            if (what == "note") {
                                store.resetNote(id)
                                store.update(id) { it.copy(noteParts = 0, noteTotal = 0, accepted = false, noteWorkMs = 0) }
                            } else {
                                store.resetTranscription(id)
                                store.update(id) { it.copy(transcribedMs = 0, noteParts = 0, noteTotal = 0, accepted = false, transcribeWorkMs = 0, noteWorkMs = 0) }
                            }
                        }
                        note = ""
                        if (what != "note") transcript = ""
                        if (app.models.allRequiredReady()) ProcessingService.enqueue(context, id) else onModels()
                    }
                }) { Text("Tak") }
            },
            dismissButton = { TextButton(onClick = { askRedo = null }) { Text("Anuluj") } },
        )
    }
}

@Composable
private fun StatusCard(m: pl.drpatroleum.protokolant.data.Meeting, onResume: () -> Unit, onPause: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp)) {
            StatusLine(m)
            when {
                m.isProcessing -> {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Przetwarzanie trwa w tle, możesz zamknąć aplikację. Godzina nagrania to zwykle od godziny do kilku godzin pracy telefonu. Najlepiej, żeby telefon był podłączony do ładowarki.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onPause) { Text("Wstrzymaj") }
                }
                m.status == MeetingStatus.CANCELLED || m.status == MeetingStatus.ERROR -> {
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = onResume) { Text("Wznów przetwarzanie") }
                }
            }
        }
    }
}

/** Ile telefon pracował nad transkrypcją i notatką (łącznie z wznowieniami). */
@Composable
private fun WorkTimes(m: pl.drpatroleum.protokolant.data.Meeting) {
    if (m.transcribeWorkMs <= 0 && m.noteWorkMs <= 0) return
    val model = when (m.whisperModel) {
        "whisper-large" -> "Whisper large-v3"
        "whisper-turbo" -> "Whisper large-v3-turbo"
        else -> null
    }
    // Etap, który właśnie trwa, pokazujemy dopiero po jego zakończeniu.
    val lines = buildList {
        if (m.transcribeWorkMs > 0 && m.status != MeetingStatus.TRANSCRIBING) {
            add(
                "Transkrypcja: " + TextTools.formatWork(m.transcribeWorkMs) +
                    (TextTools.ratio(m.transcribeWorkMs, m.durationMs)?.let { " ($it)" } ?: "") +
                    (model?.let { ", $it" } ?: ""),
            )
        }
        if (m.noteWorkMs > 0 && m.status != MeetingStatus.WRITING) {
            add("Notatka: " + TextTools.formatWork(m.noteWorkMs) + ", Bielik 4.5B")
        }
    }
    if (lines.isEmpty()) return
    Text(
        lines.joinToString("\n"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun Placeholder(text: String) {
    Text(text, modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Notatka z prostym formatowaniem: nagłówki „#”, punkty „- ”. */
@Composable
fun NoteView(note: String) {
    val lines = remember(note) { note.lines() }
    SelectionContainer {
        LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp)) {
            items(lines) { line ->
                when {
                    line.startsWith("# ") -> Text(line.drop(2), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 6.dp))
                    line.startsWith("## ") -> Text(line.drop(3), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                    line.startsWith("### ") -> Text(line.drop(4), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                    line.startsWith("- ") -> Row(Modifier.padding(vertical = 2.dp)) {
                        Text("•", modifier = Modifier.width(16.dp), style = MaterialTheme.typography.bodyLarge)
                        Text(line.drop(2), style = MaterialTheme.typography.bodyLarge)
                    }
                    line.trim() == "---" -> HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    line.isBlank() -> Spacer(Modifier.height(4.dp))
                    else -> Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun TranscriptView(transcript: String) {
    val paragraphs = remember(transcript) { transcript.split(Regex("""\n\s*\n""")).filter { it.isNotBlank() } }
    SelectionContainer {
        LazyColumn(
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(paragraphs) { p ->
                val ts = Regex("""^\[(\d[\d:]*)\]\s*""").find(p)
                Text(
                    buildAnnotatedString {
                        if (ts != null) {
                            withStyle(SpanStyle(color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.SemiBold)) { append(ts.groupValues[1]) }
                            append("  ")
                            append(p.substring(ts.range.last + 1))
                        } else {
                            append(p)
                        }
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

@Composable
private fun ExportDialog(title: String, note: String, transcript: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var format by remember { mutableStateOf(ExportFormat.PDF) }
    var withTranscript by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun content() = Exporter.content(note.ifBlank { "# $title\n\n" }, transcript, withTranscript)

    // Osobny „zapisz jako” dla każdego formatu, żeby systemowe okno znało typ pliku.
    val savers = ExportFormat.entries.associateWith { f ->
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(f.mime)) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            busy = true
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = Exporter.bytes(f, content(), title)
                        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("brak dostępu")
                    }.isSuccess
                }
                busy = false
                Toast.makeText(context, if (ok) "Zapisano plik" else "Nie udało się zapisać pliku", Toast.LENGTH_SHORT).show()
                if (ok) onDismiss()
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Eksport notatki") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Format", style = MaterialTheme.typography.labelLarge)
                ExportFormat.entries.forEach { f ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = format == f, onClick = { format = f }).padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = format == f, onClick = { format = f })
                        Text(f.label)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().selectable(selected = withTranscript, onClick = { withTranscript = !withTranscript }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = withTranscript, onCheckedChange = { withTranscript = it }, enabled = transcript.isNotBlank())
                    Text("Dołącz pełną transkrypcję")
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { savers.getValue(format).launch(Exporter.fileName(title, format)) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Zapisz w telefonie") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        busy = true
                        scope.launch {
                            val intent = withContext(Dispatchers.IO) {
                                runCatching { Exporter.emailIntent(context, format, content(), title) }.getOrNull()
                            }
                            busy = false
                            if (intent != null) {
                                runCatching { context.startActivity(intent) }.onFailure {
                                    Toast.makeText(context, "Nie znaleziono aplikacji do poczty", Toast.LENGTH_LONG).show()
                                }
                                onDismiss()
                            } else {
                                Toast.makeText(context, "Nie udało się przygotować pliku", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Wyślij e-mailem") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zamknij") } },
    )
}
