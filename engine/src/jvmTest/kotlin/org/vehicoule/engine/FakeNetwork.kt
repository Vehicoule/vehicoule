package org.vehicoule.engine

import kotlinx.coroutines.flow.MutableStateFlow

/** Changes when the test says so. */
internal class FakeNetwork(now: Connection = Connection.FREE) : Network {
    override val connection = MutableStateFlow(now)
}
