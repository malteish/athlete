package malteish.athlete.inspect

import java.lang.reflect.Method
import java.lang.reflect.Modifier
import malteish.athlete.recording.TrackFilterParams

/**
 * The distance filter versions this build of `core/recording` offers. A newer version (for example one that bridges
 * reception gaps) is found without a compile-time dependency: every public factory on [TrackFilterParams], its
 * companion or the file's top-level functions that returns parameters (without arguments, or for a version number)
 * is asked, and the results are keyed by their [TrackFilterParams.version]. The default constructor counts too.
 * Versions this build does not offer are simply absent.
 */
object TrackVersions {
    val available: Map<Int, TrackFilterParams> by lazy { discover() }

    private fun discover(): Map<Int, TrackFilterParams> {
        val found = sortedMapOf<Int, TrackFilterParams>()
        fun offer(value: Any?) {
            if (value is TrackFilterParams) found.putIfAbsent(value.version, value)
        }
        offer(TrackFilterParams())
        val type = TrackFilterParams::class.java
        val companion = runCatching { type.getField("Companion").get(null) }.getOrNull()
        val holders = listOfNotNull(
            type to null,
            companion?.let { it.javaClass to it },
            runCatching { Class.forName("malteish.athlete.recording.TrackKt") }.getOrNull()?.let { it to null },
        )
        for ((cls, receiver) in holders) {
            for (field in cls.fields) {
                if (Modifier.isStatic(field.modifiers) && field.type == type) offer(runCatching { field.get(null) }.getOrNull())
            }
            for (method in cls.methods) {
                if (method.returnType != type || method.isSynthetic || '$' in method.name) continue
                val static = Modifier.isStatic(method.modifiers)
                if (!static && receiver == null) continue // instance methods of TrackFilterParams such as copy()
                val target = if (static) null else receiver
                when {
                    method.parameterCount == 0 -> offer(call(method, target))
                    method.parameterCount == 1 && method.parameterTypes[0] == Int::class.javaPrimitiveType ->
                        (1..5).forEach { offer(call(method, target, it)) }
                }
            }
        }
        return found
    }

    private fun call(method: Method, target: Any?, vararg args: Any): Any? = runCatching { method.invoke(target, *args) }.getOrNull()
}
