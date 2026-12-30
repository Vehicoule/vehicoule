package org.vehicoule.android

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.core.content.edit
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vehicoule.api.Engine
import org.vehicoule.api.Player
import org.vehicoule.app.Pickers
import org.vehicoule.app.TestPage
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.OkHttp
import org.vehicoule.engine.deviceChecks
import org.vehicoule.engine.localEngine

private const val DOWNLOAD_PREFS = "download_notifications"
private const val KEY_ASKED_NOTIFICATIONS = "asked_post_notifications"

/** Holds the engine, so that it outlives the screens. */
class App : Application(), PlaybackHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val visible = MutableStateFlow(false)
    private var startedActivities = 0

    override val coversDir by lazy { File(filesDir, "covers") }
    override val sound by lazy { Media3Sound(this, MainScope()) }
    internal val notificationsGranted = MutableStateFlow(false)
    internal val downloadJobs by lazy { downloadJobPlanner() }
    private val local by lazy {
        val downloads = DiskFiles(File(filesDir, "downloads")) { "${Uri.fromFile(it)}" }
        val folders = SystemFolders(this, coversDir)
        val device = Device(OkHttp(), SystemNetwork(this), folders, downloads, sound)
        localEngine(filesDir, device, scope).also { engine ->
            scope.launch(Dispatchers.Main) {
                downloadJobs.watch(engine.downloads, engine.settings.values, visible)
            }
        }
    }
    override val player: Player
        get() = local.player

    val engine: Engine
        get() = local

    val checks by lazy { deviceChecks(cacheDir) }

    fun activityStarted(started: Boolean) {
        startedActivities += if (started) 1 else -1
        visible.value = startedActivities > 0
    }

    override suspend fun restored() = local.restored()

    override suspend fun flush() = local.flush()

    fun save() = scope.launch { flush() }

    fun addFolder(picked: Pair<String, String>) = scope.launch {
        engine.library.addFolder(picked.first, picked.second)
    }
}

class MainActivity : ComponentActivity() {
    private var folder: CompletableDeferred<Uri?>? = null
    private var file = CompletableDeferred<Uri?>()
    private val askFolder =
        registerForActivityResult(OpenDocumentTree()) { uri ->
            val waiting = folder
            if (waiting != null) waiting.complete(uri)
            // Android stopped the app behind the picker: this is a new screen, where nobody waits.
            else if (uri != null) (application as App).addFolder(keep(uri))
        }
    private val askFile = registerForActivityResult(OpenDocument()) { file.complete(it) }
    // Refused, nothing else changes: downloads continue and UIDT still registers in Task Manager.
    private val askNotifications =
        registerForActivityResult(RequestPermission()) { granted ->
            (application as App).notificationsGranted.value = granted
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as App
        setContent {
            TestPage(app.engine, Pickers(::pickFolder, ::pickFile), app.checks, ::onDownload)
        }
    }

    override fun onStart() {
        super.onStart()
        (application as App).activityStarted(true)
    }

    override fun onStop() {
        (application as App).activityStarted(false)
        super.onStop()
        (application as App).save()
    }

    private fun onDownload() {
        if (Build.VERSION.SDK_INT < 33) return
        val prefs = getSharedPreferences(DOWNLOAD_PREFS, MODE_PRIVATE)
        firstDownload(
            Build.VERSION.SDK_INT,
            prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false),
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
            markAsked = { prefs.edit { putBoolean(KEY_ASKED_NOTIFICATIONS, true) } },
            ask = { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
        )
    }

    private suspend fun pickFolder(): Pair<String, String>? {
        val answer = CompletableDeferred<Uri?>()
        folder = answer
        // Android 9 opens on "Recent" otherwise, where no folder can be seen.
        val music = "primary:${Environment.DIRECTORY_MUSIC}"
        askFolder.launch(DocumentsContract.buildDocumentUri(STORAGE, music))
        return answer.await()?.let(::keep)
    }

    private fun keep(uri: Uri): Pair<String, String> {
        // Or the folder is lost when the phone restarts.
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val name = DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/')
        return "$uri" to name.substringAfterLast(':').ifEmpty { "Storage" }
    }

    private suspend fun pickFile(): ByteArray? {
        file = CompletableDeferred()
        askFile.launch(arrayOf("*/*"))
        val uri = file.await() ?: return null
        return withContext(Dispatchers.IO) {
            contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }
    }
}
