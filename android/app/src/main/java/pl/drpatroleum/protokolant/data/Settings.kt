package pl.drpatroleum.protokolant.data

import android.content.Context

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("ustawienia", Context.MODE_PRIVATE)

    /** Blokada odciskiem palca (albo kodem ekranu blokady) przy otwieraniu aplikacji. */
    var lockEnabled: Boolean
        get() = prefs.getBoolean("lock", true)
        set(v) = prefs.edit().putBoolean("lock", v).apply()

    /** Który model rozpoznawania mowy jest używany: "turbo" albo "large". */
    var whisperChoice: String
        get() = prefs.getString("whisper", "turbo") ?: "turbo"
        set(v) = prefs.edit().putString("whisper", v).apply()

    /** Token Hugging Face (opcjonalny, tylko gdy pobieranie z HF wymaga logowania). */
    var hfToken: String
        get() = prefs.getString("hf_token", "") ?: ""
        set(v) = prefs.edit().putString("hf_token", v.trim()).apply()

    fun downloadId(model: String): Long = prefs.getLong("dl_$model", -1)
    fun setDownloadId(model: String, id: Long) = prefs.edit().putLong("dl_$model", id).apply()

    var askedNotifications: Boolean
        get() = prefs.getBoolean("asked_notif", false)
        set(v) = prefs.edit().putBoolean("asked_notif", v).apply()
}
