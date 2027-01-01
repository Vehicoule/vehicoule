package org.vehicoule.android

import android.Manifest
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Looper
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.view.doOnPreDraw
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vehicoule.api.Engine
import org.vehicoule.api.Player
import org.vehicoule.app.App as Screens
import org.vehicoule.app.Incoming
import org.vehicoule.app.IncomingInbox
import org.vehicoule.app.Pickers
import org.vehicoule.app.pictures.coverChecks
import org.vehicoule.app.pictures.picturesOf
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.OkHttp
import org.vehicoule.engine.deviceChecks
import org.vehicoule.engine.localEngine
import org.vehicoule.engine.speedChecks

private val LIGHT_VEIL = Color.argb(0xe6, 0xff, 0xff, 0xff)
private val DARK_VEIL = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
private const val DOWNLOAD_PREFS = "download_notifications"
private const val KEY_ASKED_NOTIFICATIONS = "asked_post_notifications"

/** Holds the engine, so that it outlives the screens. */
class App : Application(), PlaybackHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var incomingJob: Job? = null
    private val visible = MutableStateFlow(false)
    private var startedActivities = 0

    override val coversDir by lazy { File(filesDir, "covers") }
    override val sound by lazy { Media3Sound(this, MainScope()) }
    internal val notificationsGranted = MutableStateFlow(false)
    internal val downloadJobs by lazy { downloadJobPlanner() }
    private val local by lazy {
        val downloads = DiskFiles(File(filesDir, "downloads")) { "${Uri.fromFile(it)}" }
        val folders = SystemFolders(this, coversDir)
        val backups = DiskFiles(File(filesDir, "backups"))
        val network = SystemNetwork(this)
        val http = OkHttp(hasNetwork = { network.connection.value != Connection.NONE })
        val device = Device(http, network, folders, downloads, sound, backups, DiskFiles(coversDir))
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

    val pictures by lazy { picturesOf(engine, this) }

    val checks by lazy { deviceChecks(cacheDir) + coverChecks(this) }

    val incoming = IncomingInbox()

    fun activityStarted(started: Boolean) {
        startedActivities += if (started) 1 else -1
        visible.value = startedActivities > 0
    }

    override suspend fun restored() = local.restored()

    override suspend fun flush() = local.flush()

    fun save() {
        scope.launch { flush() }
    }

    /** Reads an incoming link or `.vehicoule` intent off the main thread and hands it to the UI. */
    fun openIntent(intent: Intent?) {
        if (intent == null || !isIncomingViewIntent(intent.action, intent.flags)) return
        val snapshot = Intent(intent)
        incomingJob?.cancel()
        incomingJob =
            scope.launch(Dispatchers.Main.immediate) {
                // Return to the main thread before publishing. A newer intent cancels this
                // delivery.
                readDocument {
                        readIncoming(snapshot, packageName, contentResolver::openInputStream)
                    }
                    ?.let(incoming::offer)
            }
    }

    fun addFolder(picked: Pair<String, String>) = scope.launch {
        engine.library.addFolder(picked.first, picked.second)
    }

    // On disk while its place is picked: Android may stop the app behind the picker.
    private val toSave by lazy { File(noBackupFilesDir, "to-save") }
    private val saving = Mutex()

    suspend fun prepareSave(bytes: ByteArray): Boolean = saving.withLock {
        withContext(Dispatchers.IO) {
            try {
                toSave.writeBytes(bytes)
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    /**
     * Whatever becomes of the screen, and before another save can take the file: hence the start.
     */
    fun finishSave(uri: Uri, saved: CompletableDeferred<Boolean>?) =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val done = saving.withLock { write(uri) }
            // Nobody waits any more when the screen went in between.
            if (saved?.complete(done) != true && done) engine.settings.backupSaved()
        }

    private suspend fun write(uri: Uri): Boolean {
        if (!externalDocument(uri.scheme, uri.authority, packageName)) return false
        return withContext(Dispatchers.IO) {
            try {
                toSave.inputStream().use { from ->
                    // "w" alone may keep the end of a longer file.
                    contentResolver.openOutputStream(uri, "wt")?.use { from.copyTo(it) } != null
                }
            } catch (_: IOException) {
                false
            } catch (_: RuntimeException) {
                // Whatever the app that holds the file answers.
                false
            } finally {
                toSave.delete()
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    private var folder: CompletableDeferred<Uri?>? = null
    private var file: CompletableDeferred<Uri?>? = null
    private var saved: CompletableDeferred<Boolean>? = null
    private val askFolder =
        registerForActivityResult(OpenDocumentTree()) { uri ->
            val waiting = folder
            if (waiting != null) waiting.complete(uri)
            // Android stopped the app behind the picker: this is a new screen, where nobody waits.
            else if (uri != null) keep(uri)?.let((application as App)::addFolder)
        }
    private val askFile = registerForActivityResult(OpenDocument()) { file?.complete(it) }
    private val askSave =
        registerForActivityResult(CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) (application as App).finishSave(uri, saved) else saved?.complete(false)
        }
    // Refused, nothing else changes: downloads continue and UIDT still registers in Task Manager.
    private val askNotifications =
        registerForActivityResult(RequestPermission()) { granted ->
            (application as App).notificationsGranted.value = granted
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as App
        // Handle the launch intent only on a fresh start, never again after a rotation.
        if (savedInstanceState == null) app.openIntent(intent)
        setContent {
            Screens(
                app.engine,
                app.pictures,
                Pickers(
                    folder = ::pickFolder,
                    file = { pickFile(MAX_INCOMING_BYTES) },
                    backupFile = { pickFile(200 shl 20) },
                    shareLink = ::shareLink,
                    shareFile = ::shareFile,
                    saveFile = ::saveFile,
                    incoming = app.incoming,
                ),
                app.checks,
                ::onDownload,
                speedChecks(cacheDir),
                onDark = ::onDark,
            )
        }
        // Once the first frame is out: the first song would wait for it otherwise.
        window.decorView.doOnPreDraw {
            Looper.myQueue().addIdleHandler { false.also { app.sound.requirePlayerOnMain() } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        (application as App).openIntent(intent)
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

    override fun onDestroy() {
        // The page waits for it even once it is left. The next screen gets the answer.
        saved?.complete(false)
        super.onDestroy()
    }

    /** The clock, the battery and the system's own buttons stay readable on what is under them. */
    private fun onDark(clock: Boolean, page: Boolean) =
        enableEdgeToEdge(
            SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { clock },
            // The same veils as by default, before Android 10 where the system draws its own.
            SystemBarStyle.auto(LIGHT_VEIL, DARK_VEIL) { page },
        )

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
        if (folder?.isActive == true) return null
        val answer = CompletableDeferred<Uri?>()
        folder = answer
        // Android 9 opens on "Recent" otherwise, where no folder can be seen.
        val music = "primary:${Environment.DIRECTORY_MUSIC}"
        if (!askFolder.opens(DocumentsContract.buildDocumentUri(STORAGE, music)))
            answer.complete(null)
        return answer.await()?.let(::keep)
    }

    private fun keep(uri: Uri): Pair<String, String>? {
        try {
            // Or the folder is lost when the phone restarts.
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            return null
        }
        val name = DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/')
        return "$uri" to name.substringAfterLast(':').ifEmpty { "Storage" }
    }

    private suspend fun pickFile(limit: Int): ByteArray? {
        if (file?.isActive == true) return null
        val answer = CompletableDeferred<Uri?>()
        file = answer
        if (!askFile.opens(arrayOf("*/*"))) answer.complete(null)
        val uri = answer.await() ?: return null
        val result = readDocument {
            readFileUri(uri, packageName, contentResolver::openInputStream, limit)
        }
        return (result as? Incoming.File)?.bytes
    }

    private fun shareLink(url: String): Boolean {
        val send =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
            }
        startActivity(Intent.createChooser(send, null))
        return false
    }

    private suspend fun shareFile(name: String, bytes: ByteArray) {
        val shared =
            withContext(Dispatchers.IO) {
                try {
                    writeSharedFile(cacheDir, name, bytes)
                } catch (_: IOException) {
                    null
                }
            } ?: return
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", shared)
        val send =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(shared.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        startActivity(Intent.createChooser(send, shared.name))
    }

    private suspend fun saveFile(name: String, bytes: ByteArray): Boolean {
        if (saved?.isActive == true) return false
        val answer = CompletableDeferred<Boolean>()
        saved = answer
        val isReady = (application as App).prepareSave(bytes)
        // Answered already when the screen went meanwhile: it cannot ask any more.
        if (answer.isActive && !(isReady && askSave.opens(name))) answer.complete(false)
        return answer.await()
    }

    /** False when no app of this phone can answer. */
    private fun <T> ActivityResultLauncher<T>.opens(input: T): Boolean =
        try {
            launch(input)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
}
