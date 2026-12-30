package org.vehicoule.android

import android.Manifest
import android.app.Activity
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
import androidx.compose.runtime.LaunchedEffect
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
import org.vehicoule.api.Downloads
import org.vehicoule.api.Engine
import org.vehicoule.api.Player
import org.vehicoule.api.Settings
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
class App : Application(), PlaybackHost, DownloadHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val visible = MutableStateFlow(false)
    private var startedActivities = 0

    override val coversDir by lazy { File(filesDir, "covers") }
    override val sound by lazy { Media3Sound(this, MainScope()) }
    override val downloadJobs by lazy { DownloadJobController(this, visible, scope) }
    private val local by lazy {
        val downloads = DiskFiles(File(filesDir, "downloads")) { "${Uri.fromFile(it)}" }
        val folders = SystemFolders(this, coversDir)
        val device = Device(OkHttp(), SystemNetwork(this), folders, downloads, sound)
        localEngine(filesDir, device, scope).also { engine ->
            downloadJobs.watch(engine.downloads.states, engine.settings.values)
        }
    }
    override val player: Player
        get() = local.player

    override val downloads: Downloads
        get() = local.downloads

    override val settings: Settings
        get() = local.settings

    val engine: Engine
        get() = local

    val checks by lazy { deviceChecks(cacheDir) }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    startedActivities++
                    visible.value = true
                }

                override fun onActivityStopped(activity: Activity) {
                    startedActivities = (startedActivities - 1).coerceAtLeast(0)
                    visible.value = startedActivities > 0
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) =
                    Unit

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) =
                    Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    override suspend fun restored() = local.restored()

    override suspend fun flush() = local.flush()

    fun save() = scope.launch { flush() }
}

class MainActivity : ComponentActivity() {
    private var folder = CompletableDeferred<Uri?>()
    private var file = CompletableDeferred<Uri?>()
    private val askFolder = registerForActivityResult(OpenDocumentTree()) { folder.complete(it) }
    private val askFile = registerForActivityResult(OpenDocument()) { file.complete(it) }
    // Refused, nothing else changes: downloads continue and UIDT still registers in Task Manager.
    private val askNotifications = registerForActivityResult(RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as App
        setContent {
            LaunchedEffect(app) {
                app.engine.downloads.states.collect { states ->
                    maybeAskNotifications(hasActiveDownloads(states))
                }
            }
            TestPage(app.engine, Pickers(::pickFolder, ::pickFile), app.checks)
        }
    }

    override fun onStop() {
        super.onStop()
        (application as App).save()
    }

    private fun maybeAskNotifications(hasActive: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val prefs = getSharedPreferences(DOWNLOAD_PREFS, MODE_PRIVATE)
        val granted =
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        val asked = prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false)
        if (
            shouldAskNotificationPermission(
                sdkInt = Build.VERSION.SDK_INT,
                hasActiveDownloads = hasActive,
                alreadyGranted = granted,
                alreadyAsked = asked,
            )
        ) {
            prefs.edit { putBoolean(KEY_ASKED_NOTIFICATIONS, true) }
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private suspend fun pickFolder(): Pair<String, String>? {
        folder = CompletableDeferred()
        // Android 9 opens on "Recent" otherwise, where no folder can be seen.
        val music = "primary:${Environment.DIRECTORY_MUSIC}"
        askFolder.launch(DocumentsContract.buildDocumentUri(STORAGE, music))
        val uri = folder.await() ?: return null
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
