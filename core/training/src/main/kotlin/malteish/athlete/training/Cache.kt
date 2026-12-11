package malteish.athlete.training

/**
 * Derived figures per session, kept in memory (spec 7: "Abgeleitet: neu berechenbarer Zwischenspeicher"). The key
 * holds the session and recording sequence, durations, parameters and method version, so a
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
 * What one session's TRIMP depends on. [lastSeq] changes when recording adds heart-rate samples or events.
 * Corrections to the distance, effort rating and note have no effect on TRIMP.
 */
data class TrimpKey(
    val sessionId: String,
    val lastSeq: Long,
    val activeMs: Long?,
    val elapsedMs: Long?,
    val restBpm: Int,
    val maxBpm: Int,
    val coefficients: TrimpCoefficients,
    val version: Int = LoadParams.VERSION,
)
