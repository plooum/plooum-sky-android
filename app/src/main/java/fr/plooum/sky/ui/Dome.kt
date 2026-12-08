// The dome: the sky above the observer, zenith in the centre, horizon as a circle, north up and east on the left
// (a map held overhead). Drawing and gestures ported from frontend/js/views/sky.js of the Plooum website (sceneHtml,
// moonSvg, xy and the pointer handlers), from SVG to a Compose Canvas.
package fr.plooum.sky.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import fr.plooum.sky.R
import fr.plooum.sky.Selection
import fr.plooum.sky.astro.PLANETS
import fr.plooum.sky.astro.Sky
import fr.plooum.sky.astro.SkyData
import fr.plooum.sky.astro.direction
import fr.plooum.sky.ui.theme.Line
import fr.plooum.sky.ui.theme.Muted
import fr.plooum.sky.ui.theme.TextMain
import io.github.cosinekitty.astronomy.Body
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

// Dome geometry, in view units: the horizon is a circle of radius R around the zenith.
private const val SIZE = 400f
private const val C = SIZE / 2
private const val HR = 182f
private const val RAD = PI / 180
private const val HIT_RADIUS = 18f      // tolerant for fingers, in view units

/** Stereographic projection centred on the zenith, in view units: north up, east on the left. */
fun domeXY(alt: Double, az: Double): Offset {
    val r = HR * tan((90 - alt) * RAD / 2)
    return Offset((C - r * sin(az * RAD)).toFloat(), (C - r * cos(az * RAD)).toFloat())
}

// Sky colours (zenith, horizon) by altitude of the Sun, interpolated between the keys.
private class SkyKey(val alt: Double, val zenith: IntArray, val horizon: IntArray)

private val SKY_COLORS = listOf(
    SkyKey(6.0, intArrayOf(78, 160, 230), intArrayOf(176, 222, 250)),
    SkyKey(0.0, intArrayOf(74, 120, 192), intArrayOf(242, 178, 122)),
    SkyKey(-6.0, intArrayOf(36, 58, 115), intArrayOf(182, 106, 122)),
    SkyKey(-12.0, intArrayOf(16, 27, 69), intArrayOf(74, 63, 120)),
    SkyKey(-18.0, intArrayOf(6, 9, 20), intArrayOf(26, 34, 80)),
    SkyKey(-24.0, intArrayOf(3, 5, 13), intArrayOf(11, 16, 48)),
)

private fun rgb(c: IntArray) = Color(c[0], c[1], c[2])
private fun mix(p: IntArray, q: IntArray, t: Double) = IntArray(3) { k -> (p[k] + (q[k] - p[k]) * t).roundToInt() }

/** (zenith, horizon) colours for an altitude of the Sun. */
fun skyColors(sunAlt: Double): Pair<Color, Color> {
    val first = SKY_COLORS.first()
    val last = SKY_COLORS.last()
    if (sunAlt >= first.alt) return rgb(first.zenith) to rgb(first.horizon)
    if (sunAlt <= last.alt) return rgb(last.zenith) to rgb(last.horizon)
    var i = 0
    while (sunAlt < SKY_COLORS[i + 1].alt) i++
    val a = SKY_COLORS[i]
    val b = SKY_COLORS[i + 1]
    val t = (a.alt - sunAlt) / (a.alt - b.alt)
    return rgb(mix(a.zenith, b.zenith, t)) to rgb(mix(a.horizon, b.horizon, t))
}

/** A body that can be tapped: position in view units. */
class Hit(val body: Body, val name: String, val at: Offset, val alt: Double, val az: Double)

fun domeHits(sky: Sky): List<Hit> = buildList {
    for (p in sky.planets) if (p.alt > 0) add(Hit(p.body, p.name, domeXY(p.alt, p.az), p.alt, p.az))
    if (sky.moon.alt > 0) add(Hit(Body.Moon, "Lune", domeXY(sky.moon.alt, sky.moon.az), sky.moon.alt, sky.moon.az))
    if (sky.sun.alt > 0) add(Hit(Body.Sun, "Soleil", domeXY(sky.sun.alt, sky.sun.az), sky.sun.alt, sky.sun.az))
}

/**
 * The dome, square, as wide as possible up to 640 dp. Dragging sideways moves the time (the whole dome width is
 * 6 hours, dragging right moves forward): [onOffset] gets the new offset in minutes. A tap selects the nearest body,
 * a double tap goes back to now.
 */
@Composable
fun Dome(
    sky: Sky,
    data: SkyData,
    constellations: Boolean,
    offset: Int,
    selection: Selection?,
    zone: ZoneId,
    onOffset: (Int) -> Unit,
    onSelect: (Body?) -> Unit,
    onDoubleTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = 160)
    val hits = remember(sky) { domeHits(sky) }
    val currentOffset by rememberUpdatedState(offset)
    val currentHits by rememberUpdatedState(hits)
    val description = stringResource(R.string.dome_description)

    BoxWithConstraints(modifier.widthIn(max = 640.dp).fillMaxWidth().aspectRatio(1f)) {
        val widthPx = constraints.maxWidth.toFloat()
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .pointerInput(Unit) {
                    var start = 0
                    var dx = 0f
                    detectHorizontalDragGestures(
                        onDragStart = {
                            start = currentOffset
                            dx = 0f
                        },
                    ) { change, delta ->
                        change.consume()
                        dx += delta
                        val domePx = max(1f, size.width * (2 * HR) / SIZE)
                        onOffset((start + dx / domePx * 360).roundToInt())
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { onDoubleTap() },
                        onTap = { pos ->
                            val s = size.width / SIZE
                            val p = Offset(pos.x / s, pos.y / s)
                            val best = currentHits
                                .map { it to hypot(it.at.x - p.x, it.at.y - p.y) }
                                .filter { it.second <= HIT_RADIUS }
                                .minByOrNull { it.second }
                            onSelect(best?.first?.body)
                        },
                    )
                },
        ) {
            drawSky(sky, data, constellations, measurer)
        }
        if (selection != null) {
            hits.find { it.body == selection.body }?.let { hit ->
                Bubble(hit, selection, zone, widthPx, onClose = { onSelect(null) })
            }
        }
    }
}

@Composable
private fun Bubble(hit: Hit, selection: Selection, zone: ZoneId, widthPx: Float, onClose: () -> Unit) {
    val s = widthPx / SIZE
    val below = hit.at.y < SIZE * 0.3f
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier
            .widthIn(min = 170.dp, max = 260.dp)
            .layout { measurable, constraints ->
                val p = measurable.measure(Constraints(maxWidth = (widthPx * 0.8f).roundToInt().coerceAtLeast(1)))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val cx = (hit.at.x * s).coerceIn(widthPx * 0.26f, widthPx * 0.74f)
                    val gap = 14.dp.roundToPx()
                    val y = if (below) hit.at.y * s + 18.dp.roundToPx() else hit.at.y * s - p.height - gap
                    val x = (cx - p.width / 2f).coerceIn(0f, max(0f, widthPx - p.width))
                    p.place(x.roundToInt(), y.roundToInt().coerceAtLeast(0))
                }
            },
    ) {
        Box {
            Column(Modifier.padding(start = 12.dp, top = 8.dp, end = 32.dp, bottom = 8.dp)) {
                Text(hit.name, style = MaterialTheme.typography.titleSmall, color = TextMain)
                Text(
                    stringResource(R.string.bubble_height_direction, hit.alt.roundToInt(), direction(hit.az)),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (selection.day.isNotEmpty()) {
                    Text(
                        stringResource(R.string.bubble_rise_set, hhmm(selection.rise, zone), hhmm(selection.set, zone)),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.align(androidx.compose.ui.Alignment.TopEnd).size(32.dp)) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.bubble_close), tint = Muted)
            }
        }
    }
}

private fun blend(day: IntArray, night: IntArray, t: Double) = rgb(mix(day, night, t))

private val LABEL_SHADOW = Shadow(Color(0x99000000), Offset(0f, 0f), 4f)

/** Draws [text] centred on x with its baseline at y (SVG text-anchor: middle). */
private fun DrawScope.label(measurer: TextMeasurer, text: String, x: Float, y: Float, style: TextStyle) {
    val layout = measurer.measure(text, style)
    drawText(layout, topLeft = Offset(x - layout.size.width / 2f, y - layout.firstBaseline))
}

private fun DrawScope.drawSky(sky: Sky, data: SkyData, constellations: Boolean, measurer: TextMeasurer) {
    val s = size.width / SIZE
    fun at(alt: Double, az: Double) = domeXY(alt, az) * s
    val center = Offset(C * s, C * s)
    val radius = HR * s
    val (zenith, horizon) = skyColors(sky.sunAlt)
    // Stars and constellations stay visible by day: they turn navy blue as the sky brightens.
    val dark = ((-sky.sunAlt - 3) / 15).coerceIn(0.0, 1.0)
    val starFill = blend(intArrayOf(13, 42, 92), intArrayOf(255, 255, 255), dark).copy(alpha = 0.85f)
    val lineStroke = blend(intArrayOf(29, 63, 122), intArrayOf(159, 180, 255), dark).copy(alpha = 0.5f)
    val nameFill = blend(intArrayOf(29, 63, 122), intArrayOf(207, 216, 255), dark).copy(alpha = 0.7f)
    val labelStyle = TextStyle(color = Color.White, fontSize = (9 * s).toSp(), shadow = LABEL_SHADOW)

    drawCircle(Brush.radialGradient(listOf(zenith, horizon), center, radius), radius, center)
    val clip = Path().apply { addOval(Rect(center, radius)) }
    clipPath(clip) {
        if (constellations && sky.constellations != null) {
            val stroke = Stroke(width = 0.7f * s)
            for (run in sky.constellations.lines) {
                val path = Path()
                run.forEachIndexed { i, p ->
                    val o = at(p.alt, p.az)
                    if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                }
                drawPath(path, lineStroke, style = stroke)
            }
            val nameStyle = TextStyle(color = nameFill, fontSize = (8 * s).toSp())
            for ((name, p) in sky.constellations.names) {
                if (p.alt <= 5) continue
                val o = at(p.alt, p.az)
                label(measurer, name, o.x, o.y, nameStyle)
            }
        }
        for (i in data.stars.indices) {
            val alt = sky.starAlt[i]
            if (alt <= 0) continue
            val r = max(0.6, 0.6 + (4.6 - data.stars[i].mag) * 0.5).toFloat() * s
            drawCircle(starFill, r, at(alt, sky.starAz[i]))
        }
        for (p in sky.planets) {
            if (p.alt <= 0) continue
            val o = at(p.alt, p.az)
            drawCircle(Color(PLANETS.first { it.body == p.body }.color), 3 * s, o)
            label(measurer, p.name, o.x, o.y - 7 * s, labelStyle)
        }
        if (sky.moon.alt > 0) {
            val o = at(sky.moon.alt, sky.moon.az)
            drawMoon(o, s, sky.moonPhase, at(sky.sun.alt, sky.sun.az), dark)
            label(measurer, "Lune", o.x, o.y + 20 * s, labelStyle)
        }
        if (sky.sun.alt > 0) {
            val o = at(sky.sun.alt, sky.sun.az)
            drawCircle(Color(0xFFFFD54F).copy(alpha = 0.3f), 16 * s, o)
            drawCircle(Color(0xFFFFF3B0), 9 * s, o)
        }
    }
    drawCircle(Muted, radius, center, style = Stroke(width = 1.5f * s))
    val cardinal = TextStyle(color = TextMain, fontSize = (13 * s).toSp(), fontWeight = FontWeight.SemiBold)
    label(measurer, "N", C * s, 14 * s, cardinal)
    label(measurer, "E", 9 * s, (C + 5) * s, cardinal)
    label(measurer, "S", C * s, (SIZE - 5) * s, cardinal)
    label(measurer, "O", (SIZE - 9) * s, (C + 5) * s, cardinal)
}

/** The Moon with its phase, the lit side facing the Sun as seen on the dome. */
private fun DrawScope.drawMoon(o: Offset, s: Float, phase: Double, sun: Offset, dark: Double) {
    val r = 9 * s
    val angle = Math.toDegrees(atan2((sun.y - o.y).toDouble(), (sun.x - o.x).toDouble())).toFloat()
    val k = (abs(cos(phase * RAD)) * r).toFloat()
    val crescent = cos(phase * RAD) > 0
    drawCircle(Color.White.copy(alpha = (0.12 * dark + 0.05).toFloat()), r + 5 * s, o)
    drawCircle(Color(0xFF2B3040), r, o)
    drawCircle(Color(0xFF8A90A0), r, o, style = Stroke(width = 0.6f * s))
    // Right half of the disc, then back along half an ellipse: on the right (crescent) or the left (gibbous).
    val lit = Path().apply {
        moveTo(0f, -r)
        arcTo(Rect(-r, -r, r, r), -90f, 180f, false)
        if (k < 0.01f) lineTo(0f, -r) else arcTo(Rect(-k, -r, k, r), 90f, if (crescent) -180f else 180f, false)
        close()
    }
    translate(o.x, o.y) {
        rotate(angle, pivot = Offset.Zero) { drawPath(lit, Color(0xFFF6F2DC)) }
    }
}
