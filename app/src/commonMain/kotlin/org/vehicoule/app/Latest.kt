package org.vehicoule.app

/** The last ones used, each under its key. The one that was read last is the last one [lost]. */
internal class Latest<K, V : Any>(private val lost: (V) -> Unit, private val kept: Int = KEPT) {
    private val all = LinkedHashMap<K, V>()

    val entries: Map<K, V>
        get() = all

    /** The one of [key], made the first time. */
    fun of(key: K, make: () -> V): V {
        val value = all.remove(key) ?: make()
        all[key] = value
        if (all.size > kept) all.remove(all.keys.first())?.let(lost)
        return value
    }

    fun forget(key: K) {
        all.remove(key)?.let(lost)
    }

    fun clear() {
        all.values.forEach(lost)
        all.clear()
    }

    companion object {
        /** Home and Explore of each universe, and some pages opened from them. */
        const val KEPT = 16
    }
}
