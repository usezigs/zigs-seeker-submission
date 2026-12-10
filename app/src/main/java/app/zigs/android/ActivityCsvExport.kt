package app.zigs.android

import android.content.ContentResolver
import android.net.Uri
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val csvFileTimestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd_HHmmssSSS", Locale.ROOT)
    .withZone(ZoneOffset.UTC)

internal fun activityExportFilename(at: Instant = Instant.now()) = "zigs-activity-${csvFileTimestamp.format(at)}.csv"

internal enum class ActivityExportPhase(val message: String?) {
    Idle(null),
    Picking(null),
    Writing("Saving activity CSV…"),
    Saved("Activity exported"),
    Failed("Activity could not be exported. Choose a writable location and try again."),
    NoPicker("No document picker is available to save the CSV."),
    Interrupted("The export was interrupted. Open Activity and export the records again."),
}

internal data class ActivityExportState(
    val wallet: String? = null,
    val phase: ActivityExportPhase = ActivityExportPhase.Idle,
) {
    val busy get() = phase == ActivityExportPhase.Picking || phase == ActivityExportPhase.Writing
}

// The picker can outlive an Activity instance. Keep the requested rows in the in-memory wallet
// ViewModel until it returns, without placing wallet history in Android's saved instance state.
internal class ActivityCsvExport(private val content: ContentResolver, private val scope: CoroutineScope) {
    private data class Export(val wallet: String, val rows: List<WalletActivityRecord>)

    private val current = MutableStateFlow(ActivityExportState())
    val state = current.asStateFlow()
    private var active: Export? = null
    private var waitingForPicker = false

    @Synchronized
    fun begin(wallet: String, rows: List<WalletActivityRecord>): Boolean {
        if (rows.isEmpty() || active != null || waitingForPicker) return false
        active = Export(wallet, rows.toList())
        waitingForPicker = true
        current.value = ActivityExportState(wallet, ActivityExportPhase.Picking)
        return true
    }

    @Synchronized
    fun pickerFailed() {
        waitingForPicker = false
        active?.let { complete(it, ActivityExportPhase.NoPicker) }
    }

    @Synchronized
    fun picked(uri: Uri?) {
        val selected = active
        val expected = waitingForPicker
        waitingForPicker = false
        if (selected == null) {
            if (!expected && uri != null && current.value.phase == ActivityExportPhase.Idle) {
                current.value = ActivityExportState(phase = ActivityExportPhase.Interrupted)
            }
            return
        }
        if (current.value.phase != ActivityExportPhase.Picking) return
        if (uri == null) {
            complete(selected, ActivityExportPhase.Idle)
            return
        }
        current.value = ActivityExportState(selected.wallet, ActivityExportPhase.Writing)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val output = checkNotNull(content.openOutputStream(uri, "wt"))
                    output.bufferedWriter(Charsets.UTF_8).use { it.write(activityCsv(selected.rows)) }
                    ActivityExportPhase.Saved
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    ActivityExportPhase.Failed
                }
            }
            complete(selected, result)
        }
    }

    @Synchronized
    fun clear() {
        active = null
        current.value = ActivityExportState()
    }

    @Synchronized
    fun dismissStatus() {
        if (!current.value.busy) current.value = ActivityExportState()
    }

    @Synchronized
    private fun complete(export: Export, phase: ActivityExportPhase) {
        if (active !== export) return
        active = null
        current.value = ActivityExportState(export.wallet, phase)
    }
}
