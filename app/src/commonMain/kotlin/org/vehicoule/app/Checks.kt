package org.vehicoule.app

/** Runs them one by one and says whether all of them passed. */
suspend fun runChecks(
    checks: Map<String, suspend () -> String>,
    report: (name: String, result: String) -> Unit,
): Boolean {
    var passed = true
    for ((name, check) in checks) {
        val result = runCatching { check() }
        if (result.isFailure) passed = false
        report(name, result.fold({ "OK: $it" }, { "FAILED: $it" }))
    }
    return passed
}
