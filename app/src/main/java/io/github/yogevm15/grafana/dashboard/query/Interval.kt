package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.dashboard.vars.intervalMs

/** How far apart the points should be to get about [points] of them, but not closer than [min], in ms. */
fun calculateInterval(window: TimeWindow, points: Int, min: String?): Long {
    val rounded = roundInterval(window.span.toDouble() / points.coerceAtLeast(1))
    return maxOf(rounded, min?.let(::intervalMs) ?: 1, 1)
}

/** Pairs of a limit and the interval used below it, in ms. The same list as in Grafana, so that both get the same points. */
private val ROUNDED = longArrayOf(
    10, 1, 15, 10, 35, 20, 75, 50, 150, 100, 350, 200, 750, 500, 1_500, 1_000, 3_500, 2_000, 7_500, 5_000, 12_500, 10_000,
    17_500, 15_000, 25_000, 20_000, 45_000, 30_000, 90_000, 60_000, 210_000, 120_000, 450_000, 300_000, 750_000, 600_000,
    1_050_000, 900_000, 1_500_000, 1_200_000, 2_700_000, 1_800_000, 5_400_000, 3_600_000, 9_000_000, 7_200_000,
    16_200_000, 10_800_000, 32_400_000, 21_600_000, 86_400_000, 43_200_000, 604_800_000, 86_400_000,
    1_814_400_000, 604_800_000, 3_628_800_000, 2_592_000_000,
)

internal fun roundInterval(ms: Double): Long {
    for (i in ROUNDED.indices step 2) if (ms < ROUNDED[i]) return ROUNDED[i + 1]
    return 31_536_000_000
}
