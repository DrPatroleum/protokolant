package pl.drpatroleum.protokolant.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pl.drpatroleum.protokolant.ProtokolantApp
import pl.drpatroleum.protokolant.data.Meeting
import pl.drpatroleum.protokolant.data.MeetingStatus
import pl.drpatroleum.protokolant.processing.TextTools
import pl.drpatroleum.protokolant.service.RecordingService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpen: (String) -> Unit,
    onRecord: () -> Unit,
    onOpenRecording: () -> Unit,
    onModels: () -> Unit,
    onSettings: () -> Unit,
) {
    val app = ProtokolantApp.instance
    val meetings by app.store.meetings.collectAsState()
    val rec by RecordingService.state.collectAsState()
    val modelStates by app.models.states.collectAsState()
    val modelsReady = remember(modelStates) { app.models.allRequiredReady() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Protokolant", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = onModels) { Icon(Icons.Default.Download, contentDescription = "Modele") }
                    IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, contentDescription = "Ustawienia") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        floatingActionButton = {
            if (!rec.active) {
                ExtendedFloatingActionButton(
                    onClick = onRecord,
                    icon = { Icon(Icons.Default.Mic, contentDescription = null) },
                    text = { Text("Nagraj spotkanie") },
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = Color.White,
                )
            }
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (rec.active) {
                item {
                    Card(
                        Modifier.fillMaxWidth().clickable(onClick = onOpenRecording),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondary),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.FiberManualRecord, contentDescription = null, tint = Color.White)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(if (rec.paused) "Nagrywanie wstrzymane" else "Trwa nagrywanie", color = Color.White, fontWeight = FontWeight.SemiBold)
                                Text(TextTools.formatClock(rec.elapsedMs), color = Color.White)
                            }
                            Text("Otwórz", color = Color.White)
                        }
                    }
                }
            }
            if (!modelsReady) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Pobierz modele", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Do pracy bez internetu aplikacja potrzebuje dwóch modeli (ok. 6 GB). Pobierasz je raz, potem nagrania, transkrypcje i notatki nie opuszczają telefonu. Nagrywać możesz już teraz.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = onModels) { Text("Przejdź do modeli") }
                        }
                    }
                }
            }
            if (meetings.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Nie ma jeszcze nagrań", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Naciśnij „Nagraj spotkanie”. Po zakończeniu nagrania transkrypcja i notatka powstaną same, w tle.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(meetings.filter { it.status != MeetingStatus.RECORDING }, key = { it.id }) { m ->
                MeetingCard(m, onClick = { onOpen(m.id) })
            }
        }
    }
}

@Composable
private fun MeetingCard(m: Meeting, onClick: () -> Unit) {
    val date = remember(m.createdAt) { SimpleDateFormat("d MMM yyyy, HH:mm", Locale("pl")).format(Date(m.createdAt)) }
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(m.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text("$date · ${TextTools.formatDuration(m.durationMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            StatusLine(m)
        }
    }
}

@Composable
fun StatusLine(m: Meeting) {
    val color = when (m.status) {
        MeetingStatus.DONE -> Ok
        MeetingStatus.ERROR -> Danger
        MeetingStatus.CANCELLED -> Muted
        else -> MaterialTheme.colorScheme.primary
    }
    val text = when (m.status) {
        MeetingStatus.DONE -> if (m.accepted) "Gotowe, zaakceptowane" else "Gotowe do sprawdzenia"
        MeetingStatus.ERROR -> "Błąd: ${m.error ?: ""}"
        else -> m.progressText.ifBlank { m.status.label }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (m.status == MeetingStatus.TRANSCRIBING || m.status == MeetingStatus.WRITING) {
        Spacer(Modifier.height(8.dp))
        val p by animateFloatAsState(m.progress / 100f, label = "postep")
        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingScreen(onFinished: (String?) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val rec by RecordingService.state.collectAsState()
    var lastId by remember { mutableStateOf<String?>(null) }
    var stopping by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    LaunchedEffect(rec.meetingId) { if (rec.meetingId != null) lastId = rec.meetingId }
    LaunchedEffect(rec.active, stopping) {
        if (stopping && !rec.active) onFinished(lastId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Nagrywanie") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (rec.error != null) {
                Text(rec.error!!, color = Danger, style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onBack) { Text("Wróć") }
                return@Column
            }
            val level by animateFloatAsState(if (rec.paused) 0f else rec.level, label = "poziom")
            Box(
                Modifier.size(180.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.12f + 0.5f * level)),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(120.dp).clip(CircleShape).background(if (rec.paused) Muted else MaterialTheme.colorScheme.secondary), contentAlignment = Alignment.Center) {
                    Icon(if (rec.paused) Icons.Default.Pause else Icons.Default.Mic, contentDescription = null, tint = Color.White, modifier = Modifier.size(52.dp))
                }
            }
            Spacer(Modifier.height(28.dp))
            Text(TextTools.formatClock(rec.elapsedMs), fontSize = 48.sp, fontWeight = FontWeight.Light)
            Text(
                if (rec.paused) "Wstrzymane" else if (rec.active) "Nagrywam. Możesz zgasić ekran." else "Uruchamiam mikrofon…",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(40.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { RecordingService.send(context, if (rec.paused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE) },
                    enabled = rec.active && !stopping,
                ) {
                    Icon(if (rec.paused) Icons.Default.PlayArrow else Icons.Default.Pause, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (rec.paused) "Wznów" else "Pauza")
                }
                Button(
                    onClick = {
                        stopping = true
                        RecordingService.send(context, RecordingService.ACTION_STOP)
                    },
                    enabled = rec.active && !stopping,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Zakończ")
                }
            }
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = { confirmDiscard = true }, enabled = rec.active && !stopping) {
                Text("Odrzuć nagranie", color = Danger)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Po zakończeniu transkrypcja i notatka powstaną same, w tle. Postęp zobaczysz w powiadomieniu.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Odrzucić nagranie?") },
            text = { Text("Nagranie zostanie usunięte bez zapisywania.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    lastId = null
                    stopping = true
                    RecordingService.send(context, RecordingService.ACTION_DISCARD)
                }) { Text("Odrzuć", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Nagrywaj dalej") } },
        )
    }
}
