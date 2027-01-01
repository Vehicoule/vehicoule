package org.vehicoule.app.settings

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Settings
import org.vehicoule.app.Pickers
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.backup_made
import org.vehicoule.app.res.not_a_backup
import org.vehicoule.app.res.restored

/** A backup that is made, or one that was read and waits for an answer. */
@Stable
internal class Backups(
    private val settings: Settings,
    private val pick: Pickers,
    private val scope: CoroutineScope,
    private val say: suspend (StringResource) -> Unit,
) {
    class Found(val summary: BackupSummary, val file: ByteArray)

    var found by mutableStateOf<Found?>(null)
        private set

    /** One thing at a time: each of them opens a window of the system. */
    var working by mutableStateOf(false)
        private set

    fun make() = work {
        val file = settings.backup()
        // The page may close before the system answers: a file that was written is still counted.
        val made =
            withContext(NonCancellable) {
                pick.saveFile(NAME, file).also { if (it) settings.backupSaved() }
            }
        if (made) Res.string.backup_made else null
    }

    fun read() = work {
        val file = pick.backupFile() ?: return@work null
        when (val read = settings.readBackup(file)) {
            is Answer.Ok -> null.also { found = Found(read.value, file) }
            is Answer.Failed -> Res.string.not_a_backup
        }
    }

    fun forget() {
        found = null
    }

    fun restore(backup: Found) = work {
        val done = settings.restore(backup.file)
        if (done is Answer.Failed) wordsOf(done.problem) else Res.string.restored
    }

    /** [what] gives what is said at the end. Those words stay a while, and keep nobody waiting. */
    private fun work(what: suspend () -> StringResource?) {
        if (working) return
        working = true
        scope.launch {
            val words =
                try {
                    what()
                } finally {
                    working = false
                }
            if (words != null) say(words)
        }
    }

    private companion object {
        const val NAME = "vehicoule-backup.json.gz"
    }
}
