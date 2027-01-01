package org.vehicoule.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.vehicoule.app.pictures.coverChecks
import org.vehicoule.app.playerSpeed
import org.vehicoule.app.runChecks
import org.vehicoule.engine.deviceChecks
import org.vehicoule.engine.speedChecks

private const val TAG = "VehicouleCheck"

/**
 * Checks and measures the release app on a real phone. Only the computer it is plugged into may
 * ask: the manifest says so. The app has to stay in front, or Android may stop it in the middle.
 * Each line of the log starts with the `run` the caller gave. `scripts/measure.sh` reads them.
 */
class CheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as App
        val asked =
            when (intent.action) {
                "check" -> deviceChecks(app.cacheDir) + coverChecks(app)
                // The player first: downloads may still run.
                "speed" ->
                    mapOf("Player" to suspend { playerSpeed(app.engine) }) +
                        speedChecks(app.cacheDir)
                else -> return
            }
        val run = intent.getStringExtra("run")
        CoroutineScope(Dispatchers.Default).launch {
            val passed = runChecks(asked) { name, result -> Log.i(TAG, "$run $name: $result") }
            Log.i(TAG, if (passed) "$run Done: passed" else "$run Done: failed")
        }
    }
}
