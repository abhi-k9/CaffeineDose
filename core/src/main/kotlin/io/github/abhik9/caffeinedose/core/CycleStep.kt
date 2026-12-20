package io.github.abhik9.caffeinedose.core

import kotlin.time.Duration

/** A step of "Tap again for longer": what each tap on a shortcut (Quick Settings tile, home screen widget) starts. */
sealed interface CycleStep {
    data class Minutes(val minutes: Int) : CycleStep

    /** Until the charger is unplugged: the longest step. */
    data object WhileCharging : CycleStep

    companion object {
        /** The steps that can be chosen, from the shortest. */
        val CHOICES: List<CycleStep> = listOf(5, 15, 30, 60, 120, 240, 480).map(::Minutes) + WhileCharging
        val DEFAULT: List<CycleStep> = listOf(Minutes(15), Minutes(60), Minutes(240))

        private const val WHILE_CHARGING = "charging"

        /** Steps stored as text, e.g. `15,60,charging`. */
        fun encode(steps: List<CycleStep>): String = steps.joinToString(",") { step ->
            when (step) {
                is Minutes -> step.minutes.toString()
                WhileCharging -> WHILE_CHARGING
            }
        }

        /** Reads saved steps in ascending order. Unknown values are skipped and an empty result uses [DEFAULT]. */
        fun decode(text: String?): List<CycleStep> = text.orEmpty().split(",")
            .mapNotNull { token -> if (token == WHILE_CHARGING) WhileCharging else token.toIntOrNull()?.let(::Minutes) }
            .filter { it in CHOICES }
            .ordered()
            .ifEmpty { DEFAULT }
    }
}

/** From the shortest step to the longest, without duplicates. */
fun List<CycleStep>.ordered(): List<CycleStep> = distinct().sortedBy { step ->
    when (step) {
        is CycleStep.Minutes -> step.minutes
        CycleStep.WhileCharging -> Int.MAX_VALUE
    }
}

/**
 * Select the shortest step longer than the remaining time, rounded up to the minute. Lists supplied
 * by callers may be unsorted or contain duplicates. Only [AwakeTimer.tap] needs to check power, and
 * only if charging actually wins. A tap during a charging session always stops it.
 */
fun nextCycleStep(steps: List<CycleStep>, running: Timer?, remaining: Duration): CycleStep? {
    if (running?.untilUnplugged == true) return null
    val left = if (running == null) 0 else ceilMinutes(remaining)
    var next: CycleStep.Minutes? = null
    for (step in steps) {
        if (step is CycleStep.Minutes && step.minutes > left && (next == null || step.minutes < next.minutes)) next = step
    }
    return next ?: CycleStep.WhileCharging.takeIf { it in steps }
}
