package org.vehicoule.app.shell

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import org.vehicoule.api.Universe

/** The shortcuts of a Mac that move around. True when it was one of them. */
fun Places.onKey(event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown || !event.isMetaPressed) return false
    when (event.key) {
        Key.One -> choose(Universe.MUSIC)
        Key.Two -> choose(Universe.VIDEO)
        Key.Three -> choose(Universe.BOOKS)
        Key.K -> open(SEARCH)
        Key.LeftBracket -> over?.invoke() ?: close()
        Key.RightBracket -> forward()
        else -> return false
    }
    return true
}
