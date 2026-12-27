package io.github.yogevm15.grafana.dashboard.panels.matrix

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import org.json.JSONObject

/** Colors for low to high values, as set in `options.color` of a heatmap. The JSON may be missing or odd. */
internal fun heatPalette(color: JSONObject?, isDark: Boolean): IntArray {
    val steps = (color?.opt("steps").asDouble() ?: 64.0).coerceIn(2.0, 256.0).toInt()
    if (color?.text("mode") == "opacity") {
        val fill = namedColor(color.text("fill") ?: "dark-orange", isDark).orElse(Color(0xFFFF780A))
        val exponent = if (color.text("scale") == "linear") 1.0 else (color.opt("exponent").asDouble() ?: 0.5).coerceIn(0.01, 10.0)
        return IntArray(steps) { fill.copy(alpha = (it / (steps - 1.0)).pow(exponent).toFloat() * fill.alpha).toArgb() }
    }
    val name = color?.text("scheme")?.takeIf { it in SCHEMES || it in FORMULAS } ?: if (color?.text("scheme") == null) "Oranges" else "Spectral"
    // Low values keep close to the background, whichever theme it is.
    val isTurned = when (name) {
        in ALWAYS_TURNED -> true
        in BRIGHT_AT_THE_END -> !isDark
        else -> isDark
    }
    val isReversed = isTurned != (color?.optBoolean("reverse") == true)
    return IntArray(steps) { schemeColor(name, (if (isReversed) steps - 1 - it else it) / (steps - 1.0)) }
}

internal fun Color.orElse(other: Color): Color = if (this == Color.Unspecified) other else this

/** The color of a d3 scheme at [t], 0 to 1, in the scheme's own direction. */
internal fun schemeColor(name: String, t: Double): Int {
    FORMULAS[name]?.let { return it(t.coerceIn(0.0, 1.0)) }
    val hex = SCHEMES.getValue(name)
    val last = hex.length / 6 - 1
    val i = floor(t.coerceIn(0.0, 1.0) * last).toInt().coerceAtMost(last - 1)
    val u = t.coerceIn(0.0, 1.0) * last - i
    fun channel(at: Int, c: Int) = hex.substring(at * 6 + c * 2, at * 6 + c * 2 + 2).toInt(16).toDouble()
    val rgb = List(3) { c ->
        val b = channel(i, c)
        val d = channel(i + 1, c)
        if (name in SAMPLED) return@List b + (d - b) * u
        // A curve that passes near the colors, not through them, so there are no visible corners.
        val a = if (i > 0) channel(i - 1, c) else 2 * b - d
        val e = if (i < last - 1) channel(i + 2, c) else 2 * d - b
        ((1 - u).pow(3) * a + (4 - 6 * u * u + 3 * u * u * u) * b + (1 + 3 * u + 3 * u * u - 3 * u * u * u) * d + u * u * u * e) / 6
    }
    return argb(rgb[0], rgb[1], rgb[2])
}

private fun argb(r: Double, g: Double, b: Double): Int {
    fun c(v: Double) = v.roundToInt().coerceIn(0, 255)
    return 0xFF shl 24 or (c(r) shl 16) or (c(g) shl 8) or c(b)
}

private fun cubehelix(hue: Double, saturation: Double, l: Double): Int {
    val h = (hue + 120) * PI / 180
    val a = saturation * l * (1 - l)
    return argb(
        255 * (l + a * (-0.14861 * cos(h) + 1.78277 * sin(h))),
        255 * (l + a * (-0.29227 * cos(h) - 0.90649 * sin(h))),
        255 * (l + a * 1.97294 * cos(h)),
    )
}

private fun mix(a: Double, b: Double, t: Double) = a + (b - a) * t

/** c0 + c1 t + c2 t² + … */
private fun curve(t: Double, vararg c: Double) = c.foldRight(0.0) { k, sum -> k + t * sum }

private val FORMULAS: Map<String, (Double) -> Int> = mapOf(
    "Turbo" to { t ->
        argb(
            curve(t, 34.61, 1172.33, -10793.56, 33300.12, -38394.49, 14825.05),
            curve(t, 23.31, 557.33, 1225.33, -3574.96, 1073.77, 707.56),
            curve(t, 27.2, 3211.1, -15327.97, 27814.0, -22569.18, 6838.66),
        )
    },
    "Cividis" to { t ->
        argb(
            curve(t, -4.54, -35.34, 2381.73, -6402.7, 7024.72, -2710.57),
            curve(t, 32.49, 170.73, 52.82, -131.46, 176.58, -67.37),
            curve(t, 81.24, 442.36, -2482.43, 6167.24, -6614.94, 2475.67),
        )
    },
    "Warm" to { t -> cubehelix(mix(-100.0, 80.0, t), mix(0.75, 1.5, t), mix(0.35, 0.8, t)) },
    "Cool" to { t -> cubehelix(mix(260.0, 80.0, t), mix(0.75, 1.5, t), mix(0.35, 0.8, t)) },
    "Cubehelix" to { t -> cubehelix(mix(300.0, -240.0, t), 0.5, t) },
    "Rainbow" to { t -> abs(t - 0.5).let { cubehelix(360 * t - 100, 1.5 - 1.5 * it, 0.8 - 0.9 * it) } },
    "Sinebow" to { t ->
        fun wave(shift: Double) = 255 * sin((0.5 - t) * PI + shift).pow(2)
        argb(wave(0.0), wave(PI / 3), wave(PI * 2 / 3))
    },
)

private val ALWAYS_TURNED = setOf("BrBG", "PiYG", "PRGn", "PuOr", "RdBu", "RdGy", "RdYlBu", "RdYlGn", "Spectral", "Rainbow", "Sinebow")
private val BRIGHT_AT_THE_END = setOf("Turbo", "Cividis", "Viridis", "Magma", "Inferno", "Plasma", "Warm", "Cool", "Cubehelix")

/** These list many colors at even steps instead of the points of a curve. */
private val SAMPLED = setOf("Viridis", "Magma", "Inferno", "Plasma")

/** The color schemes of ColorBrewer and matplotlib that Grafana offers. */
private val SCHEMES = mapOf(
    "Viridis" to "44015448186a472d7b4240863b528b33638d2c728e26828e21918c1fa08828ae803fbc735ec96284d44baddc30d8e219fde725",
    "Magma" to "0000040a08221d114736106b51127c6a1c818326819c2e7fb73779d0416fe75263f56b5cfc8961fea772fec488fde2a3fcfdbf",
    "Inferno" to "0000040b0724210c4a3d096557106e71196e8a226aa32c61bc3754d24644e45a31f1731df98e09fcac11f9cb35f2ea69fcffa4",
    "Plasma" to "0d08873105974c02a16600a77e03a89511a1aa2395bc3587cc4778da5a6ae66c5cf0804ef89540fdac33fdc527f8df25f0f921",
    "BrBG" to "5430058c510abf812ddfc27df6e8c3f5f5f5c7eae580cdc135978f01665e003c30",
    "PiYG" to "8e0152c51b7dde77aef1b6dafde0eff7f7f7e6f5d0b8e1867fbc414d9221276419",
    "PRGn" to "40004b762a839970abc2a5cfe7d4e8f7f7f7d9f0d3a6dba05aae611b783700441b",
    "PuOr" to "2d004b5427888073acb2abd2d8daebf7f7f7fee0b6fdb863e08214b358067f3b08",
    "RdBu" to "67001fb2182bd6604df4a582fddbc7f7f7f7d1e5f092c5de4393c32166ac053061",
    "RdGy" to "67001fb2182bd6604df4a582fddbc7ffffffe0e0e0bababa8787874d4d4d1a1a1a",
    "RdYlBu" to "a50026d73027f46d43fdae61fee090ffffbfe0f3f8abd9e974add14575b4313695",
    "RdYlGn" to "a50026d73027f46d43fdae61fee08bffffbfd9ef8ba6d96a66bd631a9850006837",
    "Spectral" to "9e0142d53e4ff46d43fdae61fee08bffffbfe6f598abdda466c2a53288bd5e4fa2",
    "Blues" to "f7fbffdeebf7c6dbef9ecae16baed64292c62171b508519c08306b",
    "Greens" to "f7fcf5e5f5e0c7e9c0a1d99b74c47641ab5d238b45006d2c00441b",
    "Greys" to "fffffff0f0f0d9d9d9bdbdbd969696737373525252252525000000",
    "Oranges" to "fff5ebfee6cefdd0a2fdae6bfd8d3cf16913d94801a636037f2704",
    "Purples" to "fcfbfdefedf5dadaebbcbddc9e9ac8807dba6a51a354278f3f007d",
    "Reds" to "fff5f0fee0d2fcbba1fc9272fb6a4aef3b2ccb181da50f1567000d",
    "BuGn" to "f7fcfde5f5f9ccece699d8c966c2a441ae76238b45006d2c00441b",
    "BuPu" to "f7fcfde0ecf4bfd3e69ebcda8c96c68c6bb188419d810f7c4d004b",
    "GnBu" to "f7fcf0e0f3dbccebc5a8ddb57bccc44eb3d32b8cbe0868ac084081",
    "OrRd" to "fff7ecfee8c8fdd49efdbb84fc8d59ef6548d7301fb300007f0000",
    "PuBuGn" to "fff7fbece2f0d0d1e6a6bddb67a9cf3690c002818a016c59014636",
    "PuBu" to "fff7fbece7f2d0d1e6a6bddb74a9cf3690c00570b0045a8d023858",
    "PuRd" to "f7f4f9e7e1efd4b9dac994c7df65b0e7298ace125698004367001f",
    "RdPu" to "fff7f3fde0ddfcc5c0fa9fb5f768a1dd3497ae017e7a017749006a",
    "YlGnBu" to "ffffd9edf8b1c7e9b47fcdbb41b6c41d91c0225ea8253494081d58",
    "YlGn" to "ffffe5f7fcb9d9f0a3addd8e78c67941ab5d238443006837004529",
    "YlOrBr" to "ffffe5fff7bcfee391fec44ffe9929ec7014cc4c02993404662506",
    "YlOrRd" to "ffffccffeda0fed976feb24cfd8d3cfc4e2ae31a1cbd0026800026",
)
