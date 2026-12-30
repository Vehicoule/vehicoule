package org.vehicoule.engine

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A computer: connected or not. Java cannot say when it changes, nor whether data is counted. */
class MachineNetwork(scope: CoroutineScope) : Network {
    private val now = MutableStateFlow(look())
    override val connection: StateFlow<Connection> = now.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            while (true) {
                delay(5.seconds)
                now.value = look()
            }
        }
    }

    private fun look() = if (OkHttp.machineHasNetwork()) Connection.FREE else Connection.NONE
}
