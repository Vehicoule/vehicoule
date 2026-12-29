package org.vehicoule.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vehicoule.api.Engine
import org.vehicoule.api.Player
import org.vehicoule.app.Pickers
import org.vehicoule.app.TestPage
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.engine.Device
import org.vehicoule.engine.OkHttp
import org.vehicoule.engine.deviceChecks
import org.vehicoule.engine.localEngine

/** Holds the engine, so that it outlives the screens. */
class App : Application(), PlaybackHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val coversDir by lazy { File(filesDir, "covers") }
    override val sound by lazy { Media3Sound(this, MainScope()) }
    private val local by lazy {
        localEngine(filesDir, Device(OkHttp(), SystemFolders(this, coversDir), sound), scope)
    }
    override val player: Player
        get() = local.player

    val engine: Engine by lazy {
        // What is not built yet still comes from the demo.
        object : Engine by DemoEngine() {
            override val library = local.library
            override val player = local.player
            override val online = local.online
            override val plugins = local.plugins
        }
    }
    val checks by lazy { deviceChecks(cacheDir) }

    override suspend fun restored() = local.restored()

    override suspend fun flush() = local.flush()

    fun save() = scope.launch { flush() }
}

class MainActivity : ComponentActivity() {
    private var folder = CompletableDeferred<Uri?>()
    private var file = CompletableDeferred<Uri?>()
    private val askFolder = registerForActivityResult(OpenDocumentTree()) { folder.complete(it) }
    private val askFile = registerForActivityResult(OpenDocument()) { file.complete(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as App
        setContent { TestPage(app.engine, Pickers(::pickFolder, ::pickFile), app.checks) }
    }

    override fun onStop() {
        super.onStop()
        (application as App).save()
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
