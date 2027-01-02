package org.vehicoule.desktop

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowSizeTest {
    @Test
    fun `it comes back as it was left, and fits a smaller screen`() {
        val folder = createTempDirectory("vehicoule-window").toFile()
        try {
            val file = File(folder, "window")
            val large = DpSize(2560.dp, 1400.dp)
            assertEquals(DpSize(1200.dp, 800.dp), sizeIn(file, large))
            keepSize(file, DpSize(1612.5.dp, 1000.dp))
            assertEquals(DpSize(1612.dp, 1000.dp), sizeIn(file, large))
            assertEquals(DpSize(1470.dp, 890.dp), sizeIn(file, DpSize(1470.dp, 890.dp)))
            for (broken in listOf("", "large", "12", "1x2x3")) {
                file.writeText(broken)
                assertEquals(DpSize(1200.dp, 800.dp), sizeIn(file, large))
            }
        } finally {
            folder.deleteRecursively()
        }
    }
}
