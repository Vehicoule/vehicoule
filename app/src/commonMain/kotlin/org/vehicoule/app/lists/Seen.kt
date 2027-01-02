package org.vehicoule.app.lists

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.Flow

/**
 * What the library says for a page, null until it has answered once. A page one comes back to has
 * at once what it showed under this [key]: empty for a moment, it would be back at its top.
 */
@Composable
internal fun <T : Any> rememberSeen(
    key: String,
    /** What is shown after an answer, when there was one before. */
    after: (before: T, now: T) -> T = { _, now -> now },
    /** Asks again when it changes. */
    turn: Int = 0,
    ask: () -> Flow<T>,
): State<T?> {
    val seen = LocalActions.current.seen
    @Suppress("UNCHECKED_CAST")
    val state =
        remember(seen, key) { seen.of(key) { mutableStateOf<T?>(null) } as MutableState<T?> }
    LaunchedEffect(state, turn) {
        ask().collect { now -> state.value = state.value?.let { after(it, now) } ?: now }
    }
    return state
}
