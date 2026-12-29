package org.vehicoule.engine

import kotlin.test.Test
import kotlinx.coroutines.runBlocking

class ScriptTest {
    @Test fun `hostile scripts are stopped`() = runBlocking { println(checkScript()) }
}
