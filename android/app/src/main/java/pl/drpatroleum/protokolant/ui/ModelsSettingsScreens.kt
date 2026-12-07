package pl.drpatroleum.protokolant.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import pl.drpatroleum.protokolant.ProtokolantApp
import pl.drpatroleum.protokolant.models.ModelCatalog
import pl.drpatroleum.protokolant.models.ModelDef
import pl.drpatroleum.protokolant.models.ModelKind
import pl.drpatroleum.protokolant.models.ModelState
import pl.drpatroleum.protokolant.processing.Cpu
import pl.drpatroleum.protokolant.service.ProcessingService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(onBack: () -> Unit) {
    val app = ProtokolantApp.instance
    val models = app.models
    val context = LocalContext.current
    val states by models.states.collectAsState()
    var whisperChoice by remember { mutableStateOf(app.settings.whisperChoice) }
    var importTarget by remember { mutableStateOf<ModelDef?>(null) }

    LaunchedEffect(Unit) { models.refresh() }
    // Gdy wszystko gotowe, wznów nagrania czekające w kolejce.
    LaunchedEffect(states) {
        if (models.allRequiredReady() && app.store.meetings.value.any { it.isProcessing } && ProcessingService.busy.value == null) {
            ProcessingService.resumePending(context)
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val def = importTarget ?: return@rememberLauncherForActivityResult
        if (uri != null) models.importFrom(def) { context.contentResolver.openInputStream(uri) }
        importTarget = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Modele") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wstecz") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "Modele pobierasz raz, przez dowolną sieć. Potem cała praca odbywa się na telefonie, bez internetu. " +
                        "Wolne miejsce: ${"%.1f".format(models.freeSpaceBytes() / 1e9)} GB.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                val missing = models.requiredModels().filter { states[it.id] !is ModelState.Ready && states[it.id] !is ModelState.Downloading && states[it.id] !is ModelState.Verifying }
                if (missing.isNotEmpty()) {
                    Button(onClick = { missing.forEach { models.download(it) } }, modifier = Modifier.fillMaxWidth()) {
                        Text("Pobierz wszystkie potrzebne")
                    }
                }
            }
            item { SectionTitle("Rozpoznawanie mowy (wybierz jeden)") }
            for (def in listOf(ModelCatalog.WHISPER_TURBO, ModelCatalog.WHISPER_LARGE)) {
                item(key = def.id) {
                    val selected = (def == ModelCatalog.WHISPER_LARGE) == (whisperChoice == "large")
                    ModelCard(
                        def, states[def.id] ?: ModelState.Missing,
                        selectable = true, selected = selected,
                        onSelect = {
                            whisperChoice = if (def == ModelCatalog.WHISPER_LARGE) "large" else "turbo"
                            app.settings.whisperChoice = whisperChoice
                            models.refresh()
                        },
                        onDownload = { models.download(def) },
                        onCancel = { models.cancel(def) },
                        onDelete = { models.delete(def) },
                        onImport = { importTarget = def; importer.launch(arrayOf("*/*")) },
                    )
                }
            }
            item { SectionTitle("Pozostałe") }
            for (def in listOf(ModelCatalog.VAD, ModelCatalog.BIELIK)) {
                item(key = def.id) {
                    ModelCard(
                        def, states[def.id] ?: ModelState.Missing,
                        onDownload = { models.download(def) },
                        onCancel = { models.cancel(def) },
                        onDelete = { models.delete(def) },
                        onImport = { importTarget = def; importer.launch(arrayOf("*/*")) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(t: String) {
    Text(t, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ModelCard(
    def: ModelDef,
    state: ModelState,
    selectable: Boolean = false,
    selected: Boolean = false,
    onSelect: () -> Unit = {},
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onImport: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectable) {
                    RadioButton(selected = selected, onClick = onSelect)
                    Spacer(Modifier.width(4.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(def.title.substringAfter(": "), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(def.sizeLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state is ModelState.Ready) Icon(Icons.Default.CheckCircle, contentDescription = "Gotowy", tint = Ok)
            }
            Spacer(Modifier.height(6.dp))
            Text(def.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            when (state) {
                is ModelState.Ready -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Gotowy do pracy bez internetu", color = Ok, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDelete) { Text("Usuń", color = Danger) }
                }
                is ModelState.Downloading -> Column {
                    LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val txt = if (state.total > 0) "${state.percent}% · ${state.bytes / 1_000_000} z ${state.total / 1_000_000} MB" else "Łączenie…"
                        Text(txt, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = onCancel) { Text("Anuluj") }
                    }
                }
                is ModelState.Verifying -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Sprawdzam plik (suma kontrolna)…", style = MaterialTheme.typography.bodyMedium)
                }
                is ModelState.Failed, ModelState.Missing -> Column {
                    if (state is ModelState.Failed) {
                        Text(state.message, color = Danger, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(6.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onDownload) { Text(if (state is ModelState.Failed) "Spróbuj ponownie" else "Pobierz") }
                        OutlinedButton(onClick = onImport) { Text("Wskaż plik") }
                    }
                }
            }
        }
    }
}

@SuppressLint("BatteryLife")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val app = ProtokolantApp.instance
    val context = LocalContext.current
    var lock by remember { mutableStateOf(app.settings.lockEnabled) }
    var token by remember { mutableStateOf(app.settings.hfToken) }
    val pm = context.getSystemService(PowerManager::class.java)
    var batteryOk by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName)) }
    val batteryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        batteryOk = pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ustawienia") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Wstecz") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth().selectable(selected = lock, onClick = { lock = !lock; app.settings.lockEnabled = lock }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Blokada odciskiem palca", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Przy otwieraniu aplikacji i po powrocie po ponad 30 sekundach. Działa też kod blokady ekranu.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = lock, onCheckedChange = { lock = it; app.settings.lockEnabled = it })
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))

            Text("Praca w tle", style = MaterialTheme.typography.titleMedium)
            Text(
                if (batteryOk) "Oszczędzanie baterii nie przerywa przetwarzania."
                else "System może wstrzymywać długie przetwarzanie, żeby oszczędzać baterię. Zalecane: wyłącz ograniczenia dla Protokolanta.",
                style = MaterialTheme.typography.bodySmall, color = if (batteryOk) Ok else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!batteryOk) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    batteryLauncher.launch(
                        Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
                    )
                }) { Text("Wyłącz ograniczenia baterii") }
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))

            Text("Token Hugging Face (opcjonalnie)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Potrzebny tylko wtedy, gdy pobieranie modelu z Hugging Face zakończy się błędem logowania. Zwykle niepotrzebny.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = token,
                onValueChange = { token = it; app.settings.hfToken = it },
                singleLine = true,
                placeholder = { Text("hf_…") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            HorizontalDivider(Modifier.padding(vertical = 16.dp))

            Text("O aplikacji", style = MaterialTheme.typography.titleMedium)
            val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
            Text(
                "Protokolant $version\n\n" +
                    "Nagrania, transkrypcje i notatki zostają w pamięci telefonu i nigdzie nie są wysyłane. " +
                    "Internet jest potrzebny tylko do jednorazowego pobrania modeli.\n\n" +
                    "Rozpoznawanie mowy: Whisper (OpenAI) przez whisper.cpp. Notatka: Bielik 4.5B v3.0 Instruct (SpeakLeash, licencja Apache 2.0) przez llama.cpp. " +
                    "Obliczenia na ${Cpu.recommendedThreads()} szybkich rdzeniach procesora.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
