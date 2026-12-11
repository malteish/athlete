package malteish.athlete.training

/**
 * Derived figures per session, kept in memory (spec 7: "Abgeleitet: neu berechenbarer Zwischenspeicher"). The key
 * holds everything the figure depends on (session, its active and elapsed time, parameters, method version), so a
 * changed input is a different key and an old entry is simply never asked for again. Least recently used entries
 * are dropped beyond [maxEntries]. Thread-safe.
 */
class DerivedCache<K : Any, V : Any>(private val maxEntries: Int = 2_000) {
    private val map = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: K): V? = map[key]

    @Synchronized
    fun put(key: K, value: V) {
        map[key] = value
    }

    /** The cached value, or [compute] stored under [key]; a null result is not cached. Inline, so [compute] may suspend. */
    inline fun getOrCompute(key: K, compute: () -> V?): V? = get(key) ?: compute()?.also { put(key, it) }

    @Synchronized
    fun size(): Int = map.size
}

/**
 * What one session's TRIMP depends on. [activeMs] and [elapsedMs] change when a session is continued after an
 * interruption, so its heart rate may have changed; a finished session's heart rate never changes.
 */
data class TrimpKey(
    val sessionId: String,
    val activeMs: Long?,
    val elapsedMs: Long?,
    val restBpm: Int,
    val maxBpm: Int,
    val coefficients: TrimpCoefficients,
    val version: Int = LoadParams.VERSION,
)
