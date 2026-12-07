package pl.drpatroleum.protokolant.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import pl.drpatroleum.protokolant.ProtokolantApp
import pl.drpatroleum.protokolant.audio.Wav
import pl.drpatroleum.protokolant.data.MeetingStatus
import pl.drpatroleum.protokolant.service.ProcessingService
import pl.drpatroleum.protokolant.service.RecordingService

sealed class Screen {
    data object Home : Screen()
    data object Recording : Screen()
    data class MeetingDetail(val id: String) : Screen()
    data object Models : Screen()
    data object Settings : Screen()
}

class MainActivity : FragmentActivity() {

    private var screen by mutableStateOf<Screen>(Screen.Home)
    private val backStack = ArrayList<Screen>()
    private var locked by mutableStateOf(false)
    private var lastStoppedAt = 0L
    private var unlockedOnce = false
    private var promptShowing = false

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = ProtokolantApp.instance
        recoverAfterCrash()
        handleIntent(intent)

        if (Build.VERSION.SDK_INT >= 33 && !app.settings.askedNotifications &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            app.settings.askedNotifications = true
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            ProtokolantTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (locked) {
                        LockScreen(onUnlock = { showPrompt() })
                    } else {
                        BackHandler(enabled = backStack.isNotEmpty()) { goBack() }
                        when (val s = screen) {
                            Screen.Home -> HomeScreen(
                                onOpen = { navigate(Screen.MeetingDetail(it)) },
                                onRecord = { requestRecording() },
                                onOpenRecording = { navigate(Screen.Recording) },
                                onModels = { navigate(Screen.Models) },
                                onSettings = { navigate(Screen.Settings) },
                            )
                            Screen.Recording -> RecordingScreen(
                                onFinished = { id -> replace(if (id != null) Screen.MeetingDetail(id) else Screen.Home) },
                                onBack = { goBack() },
                            )
                            is Screen.MeetingDetail -> MeetingScreen(id = s.id, onBack = { goBack() }, onModels = { navigate(Screen.Models) })
                            Screen.Models -> ModelsScreen(onBack = { goBack() })
                            Screen.Settings -> SettingsScreen(onBack = { goBack() })
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_MEETING)
        if (id != null) {
            backStack.clear()
            backStack.add(Screen.Home)
            screen = Screen.MeetingDetail(id)
        } else if (intent?.getStringExtra(EXTRA_SCREEN) == "recording" && RecordingService.state.value.active) {
            backStack.clear()
            backStack.add(Screen.Home)
            screen = Screen.Recording
        }
    }

    private fun navigate(s: Screen) {
        backStack.add(screen)
        screen = s
    }

    private fun replace(s: Screen) {
        screen = s
    }

    private fun goBack() {
        screen = if (backStack.isNotEmpty()) backStack.removeAt(backStack.size - 1) else Screen.Home
    }

    private fun requestRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startRecording() {
        if (!RecordingService.state.value.active) RecordingService.send(this, RecordingService.ACTION_START)
        navigate(Screen.Recording)
    }

    /** Porządki po nieoczekiwanym zamknięciu aplikacji: dokończenie nagrań i wznowienie przetwarzania. */
    private fun recoverAfterCrash() {
        val app = ProtokolantApp.instance
        val store = app.store
        store.reload()
        if (!RecordingService.state.value.active) {
            for (m in store.meetings.value.filter { it.status == MeetingStatus.RECORDING }) {
                val f = store.audioFile(m.id)
                Wav.fixHeader(f)
                val d = Wav.durationMs(f)
                if (d < 1500) store.delete(m.id)
                else store.update(m.id) { it.copy(durationMs = d, status = MeetingStatus.QUEUED, progressText = "Czeka na przetworzenie") }
            }
        }
        if (ProcessingService.busy.value == null && app.models.allRequiredReady() &&
            store.meetings.value.any { it.isProcessing }
        ) {
            ProcessingService.resumePending(this)
        }
    }

    // ------------------------------------------------------------------ blokada

    override fun onStart() {
        super.onStart()
        val settings = ProtokolantApp.instance.settings
        val away = SystemClock.elapsedRealtime() - lastStoppedAt
        if (settings.lockEnabled && canAuthenticate() && (!unlockedOnce || away > LOCK_AFTER_MS)) {
            locked = true
            window.decorView.post { if (locked) showPrompt() }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!locked) lastStoppedAt = SystemClock.elapsedRealtime()
    }

    private fun canAuthenticate(): Boolean =
        BiometricManager.from(this).canAuthenticate(BIOMETRIC_STRONG or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS

    private fun showPrompt() {
        if (promptShowing) return
        promptShowing = true
        val prompt = BiometricPrompt(
            this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    promptShowing = false
                    locked = false
                    unlockedOnce = true
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    promptShowing = false
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Protokolant")
            .setSubtitle("Odblokuj, żeby zobaczyć nagrania i notatki")
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build()
        prompt.authenticate(info)
    }

    companion object {
        const val EXTRA_MEETING = "meeting"
        const val EXTRA_SCREEN = "screen"
        private const val LOCK_AFTER_MS = 30_000L
    }
}

@androidx.compose.runtime.Composable
private fun LockScreen(onUnlock: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(16.dp))
        Text("Protokolant jest zablokowany", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            "Nagrania i notatki są chronione odciskiem palca.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onUnlock) { Text("Odblokuj") }
    }
}
