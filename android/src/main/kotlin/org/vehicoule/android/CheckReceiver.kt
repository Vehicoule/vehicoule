package org.vehicoule.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.vehicoule.app.pictures.coverChecks
import org.vehicoule.app.playerSpeed
import org.vehicoule.app.runChecks
import org.vehicoule.engine.deviceChecks
import org.vehicoule.engine.speedChecks

private const val TAG = "VehicouleCheck"

/**
 * Checks and measures the release app on a real phone. Only the computer it is plugged into may
 * ask: the manifest says so. The app has to be open. `scripts/measure.sh` calls it and reads the
 * log.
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
        MainScope().launch {
            val passed = runChecks(asked) { name, result -> Log.i(TAG, "$name: $result") }
            Log.i(TAG, if (passed) "Done: passed" else "Done: failed")
        }
    }
}
