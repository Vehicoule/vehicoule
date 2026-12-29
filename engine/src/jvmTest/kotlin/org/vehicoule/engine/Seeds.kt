package org.vehicoule.engine

/**
 * The random sequences to try: always the same on a pull request, new ones every night. A failure
 * names its seed, and `SEED=<it>` runs that one alone.
 */
internal fun seeds(usual: Int): LongRange {
    System.getenv("SEED")?.toLong()?.let {
        return it..it
    }
    val count = usual * (System.getenv("SEED_TIMES")?.toLong() ?: 1)
    val night = System.getenv("SEED_NIGHT")?.toLong() ?: 0
    return night * count + 1..(night + 1) * count
}
