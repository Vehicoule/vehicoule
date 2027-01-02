package org.vehicoule.engine

import com.dokar.quickjs.QuickJsException
import java.io.File
import kotlin.time.measureTimedValue
import kotlinx.coroutines.delay

/**
 * What cannot be known from a test on a computer: does the native code we ship work here? Each
 * throws when it fails.
 */
fun deviceChecks(folder: File): Map<String, suspend () -> String> =
    mapOf("Database" to { checkDatabase(folder) }, "Plugins" to ::checkScript)

/** Writes, refuses a duplicate, reopens, and searches without accents. */
internal suspend fun checkDatabase(folder: File): String {
    val file = File.createTempFile("check", ".db", folder)
    try {
        Database(file.path).run {
            use {
                for (i in 1..10_000) {
                    val title = if (i == 5_000) "Élégie d'été" else "Song $i"
                    itemQueries.put("$i", "music", "track", title, title)
                    itemQueries.index("", "$i")
                }
            }
            // The error is made by native code, which the native desktop app must allow.
            val refused = runCatching {
                use {
                    sourceQueries.put("p", "1", "1", "origin")
                    sourceQueries.put("p", "1", "1", "origin")
                }
            }
            check("UNIQUE" in "${refused.exceptionOrNull()?.message}") {
                "a duplicate gave $refused"
            }
            close()
        }
        val (found, time) =
            measureTimedValue {
                Database(file.path).run {
                    use { itemQueries.searchTitles("eleg* ete", 5).executeAsList() }
                        .also { close() }
                }
            }
        check(found == listOf("Élégie d'été")) { "search returned $found" }
        return "10,000 rows, reopened and searched in ${time.inWholeMilliseconds} ms"
    } finally {
        for (suffix in listOf("", "-wal", "-shm")) File(file.path + suffix).delete()
    }
}

/** Runs a script that waits for an answer, and stops the hostile ones. */
internal suspend fun checkScript(): String {
    // Short only for what must go over it: the others may run on a busy computer.
    val short = Limits(computeMs = 300, totalMs = 2_000)
    val answer =
        withScript(Limits(computeMs = 1_000)) {
            // Longer than the limit: waiting is not computing.
            function("ask") { args -> "${args[0]}".also { delay(1_500) } }
            run<String>("(await ask('Élégie')).normalize('NFD').replace(/\\p{M}/gu, '')")
        }
    check(answer == "Elegie") { "a script answered $answer" }

    for ((name, code) in tooLong) check(end(short, code) is ScriptTooLong) {
        "$name ended with ${end(short, code)}"
    }
    for ((name, code) in tooBig) check(end(Limits(), code) is QuickJsException) {
        "$name ended with ${end(Limits(), code)}"
    }

    val reachable = withScript {
        run<String>(
            "['fetch','require','std','os','process'].filter(n => n in globalThis).join()",
        )
    }
    check(reachable == "") { "a script can reach $reachable" }
    return "${(tooLong.keys + tooBig.keys).joinToString()} stopped"
}

private val tooLong =
    mapOf(
        "loop" to "while (true) {}",
        "regex" to "/^(a+)+$/.test('a'.repeat(40) + 'b')",
        "promises" to "while (true) await null",
        "waiting for itself" to "while (true) await hold()",
    )

private val tooBig =
    mapOf(
        "memory" to "const a = []; while (true) a.push(new Array(1000).fill(1))",
        "recursion" to "const f = () => f(); f()",
    )

private suspend fun end(limits: Limits, code: String): Throwable? = runCatching {
    withScript(limits) {
        function("hold") { delay(100) }
        run<Any?>(code)
    }
}
    .exceptionOrNull()
