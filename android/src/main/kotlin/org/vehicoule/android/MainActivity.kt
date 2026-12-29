package org.vehicoule.android

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.vehicoule.app.TestPage
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.engine.deviceChecks

/** Holds the engine, so that it outlives the screens. */
class App : Application() {
    val engine by lazy { DemoEngine() }
    val checks by lazy { deviceChecks(cacheDir) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as App
        setContent { TestPage(app.engine, app.checks) }
    }
}
