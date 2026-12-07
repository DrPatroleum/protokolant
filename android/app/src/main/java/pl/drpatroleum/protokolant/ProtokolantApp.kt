package pl.drpatroleum.protokolant

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import pl.drpatroleum.protokolant.data.MeetingStore
import pl.drpatroleum.protokolant.data.Settings
import pl.drpatroleum.protokolant.models.ModelManager

class ProtokolantApp : Application() {

    lateinit var store: MeetingStore
        private set
    lateinit var settings: Settings
        private set
    lateinit var models: ModelManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        store = MeetingStore(this)
        models = ModelManager(this, settings)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_RECORDING, "Nagrywanie", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Trwające nagrywanie spotkania" },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_PROCESSING, "Przetwarzanie", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Postęp transkrypcji i pisania notatki" },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_DONE, "Gotowe notatki", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Powiadomienie, gdy notatka jest gotowa" },
        )
    }

    companion object {
        const val CH_RECORDING = "nagrywanie"
        const val CH_PROCESSING = "przetwarzanie"
        const val CH_DONE = "gotowe"
        lateinit var instance: ProtokolantApp
            private set
    }
}
