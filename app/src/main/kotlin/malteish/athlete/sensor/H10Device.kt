package malteish.athlete.sensor

/** Only a successful, empty listing means the H10 is free. An unknown identifier blocks all writes. */
data class H10Slot(val ongoing: Boolean, val key: String?)

interface H10Device {
    suspend fun slot(id: String): H10Slot
    suspend fun startMemory(id: String, key: String)
    suspend fun stopMemory(id: String)
    suspend fun readMemory(id: String, key: String): List<Int>
    suspend fun clearMemory(id: String, key: String)
}
