package pl.drpatroleum.protokolant.data

import org.json.JSONObject

enum class MeetingStatus(val label: String) {
    RECORDING("Nagrywanie"),
    QUEUED("W kolejce"),
    TRANSCRIBING("Transkrypcja"),
    WRITING("Pisanie notatki"),
    DONE("Gotowe"),
    CANCELLED("Wstrzymane"),
    ERROR("Błąd"),
}

data class Meeting(
    val id: String,
    val title: String,
    val createdAt: Long,
    val durationMs: Long = 0,
    val status: MeetingStatus = MeetingStatus.RECORDING,
    /** Postęp bieżącego etapu, 0–100. */
    val progress: Int = 0,
    val progressText: String = "",
    val error: String? = null,
    /** Do którego miejsca nagrania jest już transkrypcja (wznawianie po przerwie). */
    val transcribedMs: Long = 0,
    /** Ile fragmentów notatki jest już napisanych (wznawianie po przerwie). */
    val noteParts: Int = 0,
    val noteTotal: Int = 0,
    val titleFromUser: Boolean = false,
    val audioDeleted: Boolean = false,
    val accepted: Boolean = false,
    val whisperModel: String = "",
    val processingStartedAt: Long = 0,
    val processingFinishedAt: Long = 0,
    /** Łączny czas pracy telefonu nad transkrypcją i nad notatką (także po wznowieniach). */
    val transcribeWorkMs: Long = 0,
    val noteWorkMs: Long = 0,
) {
    val isProcessing: Boolean
        get() = status == MeetingStatus.QUEUED || status == MeetingStatus.TRANSCRIBING || status == MeetingStatus.WRITING

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("createdAt", createdAt)
        put("durationMs", durationMs)
        put("status", status.name)
        put("progress", progress)
        put("progressText", progressText)
        put("error", error ?: JSONObject.NULL)
        put("transcribedMs", transcribedMs)
        put("noteParts", noteParts)
        put("noteTotal", noteTotal)
        put("titleFromUser", titleFromUser)
        put("audioDeleted", audioDeleted)
        put("accepted", accepted)
        put("whisperModel", whisperModel)
        put("processingStartedAt", processingStartedAt)
        put("processingFinishedAt", processingFinishedAt)
        put("transcribeWorkMs", transcribeWorkMs)
        put("noteWorkMs", noteWorkMs)
    }

    companion object {
        fun fromJson(o: JSONObject): Meeting = Meeting(
            id = o.getString("id"),
            title = o.optString("title", "Spotkanie"),
            createdAt = o.optLong("createdAt"),
            durationMs = o.optLong("durationMs"),
            status = runCatching { MeetingStatus.valueOf(o.optString("status")) }.getOrDefault(MeetingStatus.ERROR),
            progress = o.optInt("progress"),
            progressText = o.optString("progressText", ""),
            error = if (o.isNull("error")) null else o.optString("error"),
            transcribedMs = o.optLong("transcribedMs"),
            noteParts = o.optInt("noteParts"),
            noteTotal = o.optInt("noteTotal"),
            titleFromUser = o.optBoolean("titleFromUser"),
            audioDeleted = o.optBoolean("audioDeleted"),
            accepted = o.optBoolean("accepted"),
            whisperModel = o.optString("whisperModel", ""),
            processingStartedAt = o.optLong("processingStartedAt"),
            processingFinishedAt = o.optLong("processingFinishedAt"),
            transcribeWorkMs = o.optLong("transcribeWorkMs"),
            noteWorkMs = o.optLong("noteWorkMs"),
        )
    }
}
