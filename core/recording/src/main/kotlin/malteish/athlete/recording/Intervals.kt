package malteish.athlete.recording

/**
 * Movement of a timed step (spec 3.1: "Jeder Schritt trägt eine Bewegungsart"). Same values as `movement` in the
 * plan exchange format (docs/formats/plan-format.md), so a plan step maps one to one. Stored by [code].
 */
enum class Movement(val code: String) {
    WALK("walk"),
    RUN("run"),
    HIKE("hike"),
    BIKE("bike"),
    ROW("row"),
    REST("rest"),
    OTHER("other"),
    ;

    companion object {
        fun ofCode(code: String): Movement? = entries.firstOrNull { it.code == code }
    }
}

/** A structured endurance session: a sequence of timed steps and repeat groups (spec 3.1). */
sealed interface ProgramNode {
    data class Step(val movement: Movement, val durationSeconds: Int) : ProgramNode {
        init {
            require(durationSeconds in 1..MAX_STEP_SECONDS) { "step duration out of range" }
        }
    }

    data class Repeat(val count: Int, val steps: List<ProgramNode>) : ProgramNode {
        init {
            require(count in 1..MAX_REPEAT) { "repeat count out of range" }
            require(steps.isNotEmpty()) { "empty repeat group" }
        }
    }

    companion object {
        const val MAX_STEP_SECONDS = 24 * 3600
        const val MAX_REPEAT = 100
    }
}

/** One step after unrolling the repeat groups, with its place in the session. */
data class TimedStep(
    /** 0-based position in the unrolled sequence. */
    val index: Int,
    val movement: Movement,
    val durationMs: Long,
    /** Active time at which the step starts. */
    val startMs: Long,
    /** Round within the innermost repeat group (1-based), and that group's count; both 0 outside a group. */
    val round: Int,
    val rounds: Int,
) {
    val endMs: Long get() = startMs + durationMs
}

/** Where a session stands in its program at a given active time. */
data class ProgramPosition(
    /** Null once all steps are done. */
    val current: TimedStep?,
    val next: TimedStep?,
    /** Time left in [current]; 0 when finished. */
    val remainingMs: Long,
    val stepCount: Int,
) {
    val finished: Boolean get() = current == null
}

/**
 * A program of timed steps. Step timing runs on *active* time (spec 5.2): pauses and interruptions stop the
 * step clock, so after a pause or a continued session the program resumes where active time left off.
 */
class IntervalProgram(val nodes: List<ProgramNode>) {
    val steps: List<TimedStep> = unroll(nodes)

    init {
        require(steps.isNotEmpty()) { "program without steps" }
        require(steps.size <= MAX_STEPS) { "too many steps" }
    }

    val totalMs: Long get() = steps.last().endMs

    fun positionAt(activeMs: Long): ProgramPosition {
        val t = activeMs.coerceAtLeast(0)
        val i = steps.indexOfFirst { t < it.endMs }
        if (i < 0) return ProgramPosition(null, null, 0, steps.size)
        val s = steps[i]
        return ProgramPosition(s, steps.getOrNull(i + 1), s.endMs - t, steps.size)
    }

    /** Active time of each movement up to [activeMs], so run and walk parts are counted separately (spec 3.1). */
    fun movementTotals(activeMs: Long): Map<Movement, Long> {
        val t = activeMs.coerceAtLeast(0)
        val result = linkedMapOf<Movement, Long>()
        for (s in steps) {
            if (t <= s.startMs) break
            val part = minOf(t, s.endMs) - s.startMs
            result[s.movement] = (result[s.movement] ?: 0) + part
        }
        return result
    }

    /** Compact text form stored with the session, e.g. `walk 300; 8x(run 60; walk 120); walk 300`. */
    fun encode(): String = encodeNodes(nodes)

    override fun equals(other: Any?) = other is IntervalProgram && other.nodes == nodes
    override fun hashCode() = nodes.hashCode()
    override fun toString() = encode()

    companion object {
        const val MAX_STEPS = 2_000

        /**
         * The common walk-run pattern: optional warm-up, [repeats] × (first, second), optional cool-down.
         * A zero duration leaves that part out.
         */
        fun walkRun(
            warmUpSeconds: Int,
            repeats: Int,
            first: Movement,
            firstSeconds: Int,
            second: Movement,
            secondSeconds: Int,
            coolDownSeconds: Int,
            warmUpMovement: Movement = Movement.WALK,
        ): IntervalProgram {
            val nodes = buildList {
                if (warmUpSeconds > 0) add(ProgramNode.Step(warmUpMovement, warmUpSeconds))
                val group = buildList {
                    if (firstSeconds > 0) add(ProgramNode.Step(first, firstSeconds))
                    if (secondSeconds > 0) add(ProgramNode.Step(second, secondSeconds))
                }
                if (group.isNotEmpty() && repeats > 0) add(ProgramNode.Repeat(repeats, group))
                if (coolDownSeconds > 0) add(ProgramNode.Step(warmUpMovement, coolDownSeconds))
            }
            return IntervalProgram(nodes)
        }

        /** Parses [encode] output. Throws [IllegalArgumentException] on anything else. */
        fun decode(text: String): IntervalProgram {
            val p = Parser(text)
            val nodes = p.sequence()
            require(p.atEnd()) { "unexpected text at ${p.pos}" }
            return IntervalProgram(nodes)
        }

        private fun encodeNodes(nodes: List<ProgramNode>): String = nodes.joinToString("; ") { n ->
            when (n) {
                is ProgramNode.Step -> "${n.movement.code} ${n.durationSeconds}"
                is ProgramNode.Repeat -> "${n.count}x(${encodeNodes(n.steps)})"
            }
        }

        private fun unroll(nodes: List<ProgramNode>): List<TimedStep> {
            val out = mutableListOf<TimedStep>()
            var t = 0L
            fun walk(list: List<ProgramNode>, round: Int, rounds: Int) {
                for (n in list) {
                    when (n) {
                        is ProgramNode.Step -> {
                            require(out.size < MAX_STEPS) { "too many steps" }
                            out += TimedStep(out.size, n.movement, n.durationSeconds * 1000L, t, round, rounds)
                            t += n.durationSeconds * 1000L
                        }
                        is ProgramNode.Repeat -> for (r in 1..n.count) walk(n.steps, r, n.count)
                    }
                }
            }
            walk(nodes, 0, 0)
            return out
        }
    }

    private class Parser(val s: String) {
        var pos = 0

        fun atEnd(): Boolean {
            skipSpace()
            return pos >= s.length
        }

        fun sequence(): List<ProgramNode> {
            val list = mutableListOf(node())
            while (true) {
                skipSpace()
                if (pos < s.length && s[pos] == ';') {
                    pos++
                    list += node()
                } else {
                    return list
                }
            }
        }

        private fun node(): ProgramNode {
            skipSpace()
            return if (pos < s.length && s[pos].isDigit()) {
                val count = number()
                expect('x')
                expect('(')
                val inner = sequence()
                expect(')')
                ProgramNode.Repeat(count, inner)
            } else {
                val start = pos
                while (pos < s.length && s[pos].isLetter()) pos++
                val movement = Movement.ofCode(s.substring(start, pos)) ?: throw IllegalArgumentException("unknown movement at $start")
                skipSpace()
                ProgramNode.Step(movement, number())
            }
        }

        private fun number(): Int {
            skipSpace()
            val start = pos
            while (pos < s.length && s[pos].isDigit() && pos - start < 9) pos++
            require(pos > start) { "number expected at $start" }
            return s.substring(start, pos).toInt()
        }

        private fun expect(c: Char) {
            skipSpace()
            require(pos < s.length && s[pos] == c) { "'$c' expected at $pos" }
            pos++
        }

        private fun skipSpace() {
            while (pos < s.length && s[pos] == ' ') pos++
        }
    }
}

/** What the announcer should say or signal (spec 3.1: "angesagt per Sprache, Vibration und Anzeige"). */
sealed interface Cue {
    /** A new step began. [skipped] steps in between were passed without their own cue (late tick). */
    data class StepStarted(val step: TimedStep, val next: TimedStep?, val stepCount: Int, val skipped: Int = 0) : Cue

    /** The current step ends in [secondsLeft] seconds. */
    data class EndingSoon(val step: TimedStep, val secondsLeft: Int) : Cue

    /** The program is complete; the session keeps recording until it is stopped. */
    data object Finished : Cue

    /** The session was continued or the program attached mid-way; tells where it stands. */
    data class Resumed(val position: ProgramPosition) : Cue
}

/**
 * Turns active time into cues, each exactly once. Feed it the session's active time on every tick; it only looks at
 * where active time is, never at wall time, so ticks during a pause produce nothing and a continued session picks up
 * at the same step (spec 5.2).
 */
class CueTracker(private val program: IntervalProgram, private val warnBeforeMs: Long = 3_000) {
    private var lastIndex = -1
    private var warnedIndex = -1
    private var finished = false

    /** Index of the step last announced; the size of the program once finished. */
    val announcedIndex: Int get() = lastIndex

    /** First call for a session. A fresh start announces step 1; a later active time announces where it stands. */
    fun start(activeMs: Long): List<Cue> {
        val pos = program.positionAt(activeMs)
        lastIndex = pos.current?.index ?: program.steps.size
        finished = pos.finished
        warnedIndex = if (pos.current != null && pos.remainingMs <= warnBeforeMs) lastIndex else -1
        return when {
            activeMs <= 0 -> listOf(Cue.StepStarted(program.steps[0], program.steps.getOrNull(1), program.steps.size))
            else -> listOf(Cue.Resumed(pos))
        }
    }

    fun update(activeMs: Long): List<Cue> {
        if (lastIndex < 0) return start(activeMs)
        if (finished) return emptyList()
        val pos = program.positionAt(activeMs)
        val index = pos.current?.index ?: program.steps.size
        val cues = mutableListOf<Cue>()
        if (index > lastIndex) {
            val skipped = index - lastIndex - 1
            lastIndex = index
            if (pos.current == null) {
                finished = true
                cues += Cue.Finished
                return cues
            }
            cues += Cue.StepStarted(pos.current, pos.next, pos.stepCount, skipped)
        }
        val current = pos.current ?: return cues
        if (warnedIndex != current.index && pos.remainingMs <= warnBeforeMs && current.durationMs > warnBeforeMs) {
            warnedIndex = current.index
            cues += Cue.EndingSoon(current, ((pos.remainingMs + 999) / 1000).toInt())
        }
        return cues
    }

    /** Milliseconds of active time until the next cue is due, for sleeping between ticks. */
    fun msUntilNextCue(activeMs: Long): Long? {
        if (finished) return null
        val pos = program.positionAt(activeMs)
        val current = pos.current ?: return 0
        val toWarn = pos.remainingMs - warnBeforeMs
        return if (warnedIndex != current.index && toWarn > 0 && current.durationMs > warnBeforeMs) toWarn else pos.remainingMs
    }
}
