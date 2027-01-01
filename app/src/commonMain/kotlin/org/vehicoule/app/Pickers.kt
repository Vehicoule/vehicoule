package org.vehicoule.app

/** What the app asks the system. Null when the user changed their mind. */
class Pickers(
    val folder: suspend () -> Pair<String, String>?,
    val file: suspend () -> ByteArray?,
    /** True when it was only copied, and nothing on the screen says so. */
    val shareLink: suspend (String) -> Boolean = { false },
    val shareFile: suspend (name: String, bytes: ByteArray) -> Unit = { _, _ -> },
    val saveFile: suspend (name: String, bytes: ByteArray) -> Boolean = { _, _ -> false },
    val incoming: IncomingInbox = IncomingInbox(),
    val backupFile: suspend () -> ByteArray? = file,
)
