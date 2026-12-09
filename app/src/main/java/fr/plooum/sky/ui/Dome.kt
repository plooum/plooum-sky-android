// The dome: the sky above the observer, zenith in the centre, horizon as a circle, north up and east on the left
// (a map held overhead). Drawing and gestures ported from frontend/js/views/sky.js of the Plooum website (sceneHtml,
// moonSvg, xy, deepSvg, domeMilkyWay and the pointer handlers; deepShapes of frontend/js/sky-deep.js), from SVG to a
// Compose Canvas.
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
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import fr.plooum.sky.R
import fr.plooum.sky.Selection
import fr.plooum.sky.astro.DeepKind
import fr.plooum.sky.astro.DeepPosition
import fr.plooum.sky.astro.MILKY_WAY_ALPHA
import fr.plooum.sky.astro.MILKY_WAY_RGB
import fr.plooum.sky.astro.MilkyWayMap
import fr.plooum.sky.astro.PLANETS
import fr.plooum.sky.astro.SatLayer
import fr.plooum.sky.astro.SatNow
import fr.plooum.sky.astro.Unseen
import fr.plooum.sky.astro.Sky
import fr.plooum.sky.astro.SkyData
import fr.plooum.sky.astro.deepVisibility
import fr.plooum.sky.astro.direction
import fr.plooum.sky.ui.theme.Line
import fr.plooum.sky.ui.theme.Muted
import fr.plooum.sky.ui.theme.TextMain
import io.github.cosinekitty.astronomy.Body
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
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

internal fun rgb(c: IntArray) = Color(c[0], c[1], c[2])
internal fun mix(p: IntArray, q: IntArray, t: Double) = IntArray(3) { k -> (p[k] + (q[k] - p[k]) * t).roundToInt() }

/** (zenith, horizon) colours as [r, g, b] for an altitude of the Sun. */
fun skyRgb(sunAlt: Double): Pair<IntArray, IntArray> {
    val first = SKY_COLORS.first()
    val last = SKY_COLORS.last()
    if (sunAlt >= first.alt) return first.zenith to first.horizon
    if (sunAlt <= last.alt) return last.zenith to last.horizon
    var i = 0
    while (sunAlt < SKY_COLORS[i + 1].alt) i++
    val a = SKY_COLORS[i]
    val b = SKY_COLORS[i + 1]
    val t = (a.alt - sunAlt) / (a.alt - b.alt)
    return mix(a.zenith, b.zenith, t) to mix(a.horizon, b.horizon, t)
}

/** (zenith, horizon) colours for an altitude of the Sun. */
fun skyColors(sunAlt: Double): Pair<Color, Color> = skyRgb(sunAlt).let { (z, h) -> rgb(z) to rgb(h) }

/** How dark the sky is: 0 by day, 1 at night (from 3 to 18 degrees of the Sun under the horizon). */
fun darkness(sunAlt: Double) = ((-sunAlt - 3) / 15).coerceIn(0.0, 1.0)

/**
 * Something that can be tapped, a body, a deep-sky object or a satellite: position in view units (pixels in the 360°
 * view).
 */
class Hit(
    val name: String,
    val at: Offset,
    val alt: Double,
    val az: Double,
    val body: Body? = null,
    val deep: DeepPosition? = null,
    val sat: SatNow? = null,
) {
    fun matches(s: Selection) = (body != null && body == s.body) || (deep != null && deep.obj.id == s.deepId) ||
        (sat != null && sat.sat.norad == s.satNorad)

    /** Names what was tapped across redraws. */
    val key: String get() = body?.name ?: deep?.obj?.id ?: sat?.let { "sat-${it.sat.norad}" } ?: name
}

/** The hit nearest to [p] within [radius], if any. */
fun nearest(hits: List<Hit>, p: Offset, radius: Float): Hit? = hits
    .map { it to hypot(it.at.x - p.x, it.at.y - p.y) }
    .filter { it.second <= radius }
    .minByOrNull { it.second }
    ?.first

fun domeHits(sky: Sky, deep: List<DeepShape>, sats: SatLayer? = null): List<Hit> = buildList {
    for (d in deep) add(Hit(d.pos.obj.title, d.at, d.pos.alt, d.pos.az, deep = d.pos))
    sats?.sats?.forEach { s -> if (s.alt > 0) add(Hit(s.sat.name, domeXY(s.alt, s.az), s.alt, s.az, sat = s)) }
    for (p in sky.planets) if (p.alt > 0) add(Hit(p.name, domeXY(p.alt, p.az), p.alt, p.az, body = p.body))
    if (sky.moon.alt > 0) add(Hit("Lune", domeXY(sky.moon.alt, sky.moon.az), sky.moon.alt, sky.moon.az, body = Body.Moon))
    if (sky.sun.alt > 0) add(Hit("Soleil", domeXY(sky.sun.alt, sky.sun.az), sky.sun.alt, sky.sun.az, body = Body.Sun))
}

/**
 * A deep-sky object as drawn, in view units: centre, half axes ([rx] along the major axis, its real size), angle of
 * the major axis (radians, screen), and the name written under it ("" for none).
 */
class DeepShape(val pos: DeepPosition, val at: Offset, val rx: Float, val ry: Float, val angle: Float, val text: String)

// Fainter objects named on the dome all the same: the best known.
private val DOME_NAMED = setOf("M42", "M13", "NGC 5139", "NGC 104")

/** Only the best-known objects are named on the dome: the brightest, the galaxies and a few famous ones. */
fun domeLabel(p: DeepPosition): String {
    val o = p.obj
    return if (o.name.isNotEmpty() && (o.mag <= 3.4 || o.kind == DeepKind.Galaxy || o.id in DOME_NAMED)) o.name else ""
}

/**
 * The deep-sky objects above the horizon, shaped by a projection (the dome's by default, null for points it does not
 * show): sizes and orientations follow it.
 */
fun deepShapes(
    deep: List<DeepPosition>,
    project: (Double, Double) -> Offset? = ::domeXY,
    label: (DeepPosition) -> String = ::domeLabel,
): List<DeepShape> = deep
    .filter { it.alt > 0 }
    .mapNotNull { o ->
        val p = project(o.alt, o.az) ?: return@mapNotNull null
        val n = project(o.north.alt, o.north.az)
        val e = project(o.east.alt, o.east.az)
        // Units per degree towards the celestial north and east, and the direction of the major axis.
        val nx = if (n != null) n.x - p.x else 0f
        val ny = if (n != null) n.y - p.y else -1f
        val ex = if (e != null) e.x - p.x else -1f
        val ey = if (e != null) e.y - p.y else 0f
        val scale = (hypot(nx, ny) + hypot(ex, ey)) / 2
        val pa = (o.obj.pa * RAD).toFloat()
        val ax = cos(pa) * nx + sin(pa) * ex
        val ay = cos(pa) * ny + sin(pa) * ey
        DeepShape(
            pos = o,
            at = p,
            rx = (o.obj.major / 120 * scale).toFloat(),
            ry = (o.obj.minor / 120 * scale).toFloat(),
            angle = atan2(ay, ax),
            text = label(o),
        )
    }

// The Milky Way is computed on this many pixels across the dome, then scaled.
private const val MW_PX = 200

/** Horizontal unit vectors (x east, y north, z up) of the Milky Way pixels, NaN outside the dome. */
private val MW_VECTORS: FloatArray by lazy {
    val v = FloatArray(MW_PX * MW_PX * 3) { Float.NaN }
    val unit = SIZE / MW_PX
    for (j in 0 until MW_PX) for (i in 0 until MW_PX) {
        val dx = C - (i + 0.5f) * unit
        val dy = C - (j + 0.5f) * unit
        val r = hypot(dx, dy)
        if (r > HR + unit) continue
        val alt = (90 - 2 * atan(r / HR) * 180 / PI) * RAD
        val az = atan2(dx.toDouble(), dy.toDouble())
        val k = (j * MW_PX + i) * 3
        v[k] = (cos(alt) * sin(az)).toFloat()
        v[k + 1] = (cos(alt) * cos(az)).toFloat()
        v[k + 2] = sin(alt).toFloat()
    }
    v
}

/** The Milky Way on the dome, [MW_PX] pixels square (ARGB), faded by [vis]. */
fun milkyWayPixels(map: MilkyWayMap, lat: Double, lst: Double, vis: Double): IntArray {
    val out = IntArray(MW_PX * MW_PX)
    val v = MW_VECTORS
    val sampler = map.sampler(lat, lst)
    for (i in out.indices) {
        val k = i * 3
        if (v[k].isNaN()) continue
        val b = sampler.at(v[k].toDouble(), v[k + 1].toDouble(), v[k + 2].toDouble())
        if (b <= 0) continue
        val a = (255 * b * MILKY_WAY_ALPHA * vis).roundToInt().coerceIn(0, 255)
        out[i] = (a shl 24) or MILKY_WAY_RGB
    }
    return out
}

private fun milkyWayImage(map: MilkyWayMap, lat: Double, lst: Double, vis: Double): ImageBitmap =
    android.graphics.Bitmap.createBitmap(milkyWayPixels(map, lat, lst, vis), MW_PX, MW_PX, android.graphics.Bitmap.Config.ARGB_8888)
        .asImageBitmap()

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
    milkyWay: MilkyWayMap?,
    sats: SatLayer?,
    offset: Int,
    selection: Selection?,
    zone: ZoneId,
    onOffset: (Int) -> Unit,
    onSelect: (Hit?) -> Unit,
    onDoubleTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = 160)
    // The deep sky fades in at dusk: the Milky Way under everything, the objects under the constellations.
    val vis = if (sky.deep != null) deepVisibility(darkness(sky.sunAlt)) else 0.0
    val shapes = remember(sky, vis > 0) { if (vis > 0) deepShapes(sky.deep!!) else emptyList() }
    // Recomputed when the sky turns by a quarter of a degree (a minute) or the twilight changes it by 2 %.
    val mwImage = remember(milkyWay, sky.lat, (sky.lst * 4).roundToLong(), (vis * 50).roundToInt()) {
        if (milkyWay != null && vis > 0) milkyWayImage(milkyWay, sky.lat, sky.lst, vis) else null
    }
    val hits = remember(sky, shapes, sats) { domeHits(sky, shapes, sats) }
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
                            onSelect(nearest(currentHits, Offset(pos.x / s, pos.y / s), HIT_RADIUS))
                        },
                    )
                },
        ) {
            drawSky(sky, data, constellations, shapes, vis.toFloat(), mwImage, sats, measurer)
        }
        if (selection != null) {
            hits.find { it.matches(selection) }?.let { hit ->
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
            .layout { measurable, constraints ->
                val p = measurable.measure(Constraints(maxWidth = (widthPx * 0.8f).roundToInt().coerceAtLeast(1)))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val cx = (hit.at.x * s).coerceIn(widthPx * 0.26f, widthPx * 0.74f)
                    val gap = 14.dp.roundToPx()
                    val y = if (below) hit.at.y * s + 18.dp.roundToPx() else hit.at.y * s - p.height - gap
                    val x = (cx - p.width / 2f).coerceIn(0f, max(0f, widthPx - p.width))
                    p.place(x.roundToInt(), y.roundToInt().coerceAtLeast(0))
                }
            }
            .widthIn(min = 170.dp, max = 260.dp),
    ) {
        Box {
            Column(Modifier.padding(start = 12.dp, top = 8.dp, end = 32.dp, bottom = 8.dp)) {
                Text(hit.name, style = MaterialTheme.typography.titleSmall, color = TextMain)
                Text(
                    stringResource(R.string.bubble_height_direction, hit.alt.roundToInt(), direction(hit.az)),
                    style = MaterialTheme.typography.bodySmall,
                )
                val deep = hit.deep
                val sat = hit.sat
                if (sat != null) {
                    sat.unseen?.let {
                        Text(stringResource(unseenText(it)), style = MaterialTheme.typography.bodySmall)
                    }
                } else if (deep != null) {
                    Text(
                        stringResource(R.string.bubble_deep, deep.obj.kind.label, frNumber(deep.obj.mag)),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (selection.day.isNotEmpty()) {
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

internal fun blend(day: IntArray, night: IntArray, t: Double) = rgb(mix(day, night, t))

internal val LABEL_SHADOW = Shadow(Color(0x99000000), Offset(0f, 0f), 4f)

/** Draws [text] centred on x with its baseline at y (SVG text-anchor: middle). */
internal fun DrawScope.label(measurer: TextMeasurer, text: String, x: Float, y: Float, style: TextStyle) {
    val layout = measurer.measure(text, style)
    drawText(layout, topLeft = Offset(x - layout.size.width / 2f, y - layout.firstBaseline))
}

private fun DrawScope.drawSky(
    sky: Sky,
    data: SkyData,
    constellations: Boolean,
    deep: List<DeepShape>,
    vis: Float,
    milkyWay: ImageBitmap?,
    sats: SatLayer?,
    measurer: TextMeasurer,
) {
    val s = size.width / SIZE
    fun at(alt: Double, az: Double) = domeXY(alt, az) * s
    val center = Offset(C * s, C * s)
    val radius = HR * s
    val (zenith, horizon) = skyColors(sky.sunAlt)
    // Stars and constellations stay visible by day: they turn navy blue as the sky brightens.
    val dark = darkness(sky.sunAlt)
    val starFill = blend(intArrayOf(13, 42, 92), intArrayOf(255, 255, 255), dark).copy(alpha = 0.85f)
    val lineStroke = blend(intArrayOf(29, 63, 122), intArrayOf(159, 180, 255), dark).copy(alpha = 0.5f)
    val nameFill = blend(intArrayOf(29, 63, 122), intArrayOf(207, 216, 255), dark).copy(alpha = 0.7f)
    val labelStyle = TextStyle(color = Color.White, fontSize = (9 * s).toSp(), shadow = LABEL_SHADOW)

    drawCircle(Brush.radialGradient(listOf(zenith, horizon), center, radius), radius, center)
    val clip = Path().apply { addOval(Rect(center, radius)) }
    clipPath(clip) {
        if (milkyWay != null) {
            drawImage(milkyWay, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Low)
        }
        if (deep.isNotEmpty()) drawDeep(deep, s, vis, measurer)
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
            val sun = at(sky.sun.alt, sky.sun.az)
            val angle = Math.toDegrees(atan2((sun.y - o.y).toDouble(), (sun.x - o.x).toDouble())).toFloat()
            drawMoon(o, 9 * s, 5 * s, 0.6f * s, sky.moonPhase, angle, dark)
            label(measurer, "Lune", o.x, o.y + 20 * s, labelStyle)
        }
        if (sky.sun.alt > 0) {
            val o = at(sky.sun.alt, sky.sun.az)
            drawCircle(Color(0xFFFFD54F).copy(alpha = 0.3f), 16 * s, o)
            drawCircle(Color(0xFFFFF3B0), 9 * s, o)
        }
        if (sats != null) drawSatellites(sats, s, ::at, labelStyle, measurer)
    }
    drawCircle(Muted, radius, center, style = Stroke(width = 1.5f * s))
    val cardinal = TextStyle(color = TextMain, fontSize = (13 * s).toSp(), fontWeight = FontWeight.SemiBold)
    label(measurer, "N", C * s, 14 * s, cardinal)
    label(measurer, "E", 9 * s, (C + 5) * s, cardinal)
    label(measurer, "S", C * s, (SIZE - 5) * s, cardinal)
    label(measurer, "O", (SIZE - 9) * s, (C + 5) * s, cardinal)
}

/** Galaxies as ellipses, nebulae as squares, globular clusters as discs, open clusters as dotted circles. */
private fun DrawScope.drawDeep(deep: List<DeepShape>, s: Float, vis: Float, measurer: TextMeasurer) {
    val thin = 0.7f * s
    val dotted = Stroke(width = thin, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.5f * s, 1.5f * s)))
    for (d in deep) {
        val k = d.pos.obj.kind
        val col = Color(k.red, k.green, k.blue)
        fun c(alpha: Float) = col.copy(alpha = alpha * vis)
        val o = d.at * s
        val deg = Math.toDegrees(d.angle.toDouble()).toFloat()
        when (k) {
            DeepKind.Galaxy -> rotate(deg, pivot = o) {
                val rx = max(d.rx, 3.5f) * s
                val ry = max(d.ry, 1.8f) * s
                val oval = Rect(o.x - rx, o.y - ry, o.x + rx, o.y + ry)
                drawOval(c(0.35f), oval.topLeft, oval.size)
                drawOval(c(0.85f), oval.topLeft, oval.size, style = Stroke(width = thin))
            }
            DeepKind.Nebula -> rotate(deg, pivot = o) {
                val r = max(d.rx, 3f) * s
                val corner = androidx.compose.ui.geometry.CornerRadius(1.5f * s)
                val topLeft = Offset(o.x - r, o.y - r)
                val box = androidx.compose.ui.geometry.Size(2 * r, 2 * r)
                drawRoundRect(c(0.18f), topLeft, box, corner)
                drawRoundRect(c(0.85f), topLeft, box, corner, style = Stroke(width = thin))
            }
            DeepKind.Globular -> {
                val r = max(d.rx, 2.6f) * s
                drawCircle(c(0.3f), r, o)
                drawCircle(c(0.85f), r, o, style = Stroke(width = thin))
            }
            DeepKind.Open -> drawCircle(c(0.85f), max(d.rx, 3.5f) * s, o, style = dotted)
        }
        if (d.text.isNotEmpty()) {
            val style = TextStyle(color = c(1f), fontSize = (7.5f * s).toSp(), shadow = LABEL_SHADOW)
            label(measurer, d.text, o.x, o.y + (max(d.ry, 3f) + 9) * s, style)
        }
    }
}

/** "Non visible : en plein jour" or "... dans l'ombre de la Terre". */
internal fun unseenText(u: Unseen) = if (u == Unseen.Day) R.string.sat_unseen_day else R.string.sat_unseen_shadow

/**
 * Satellites above the horizon (white dot and name; a pale empty circle when they cannot be seen) and the track of
 * the pass the time falls in (dashed, a dot at its end; fainter for a pass that cannot be seen). [s]: pixels per view
 * unit (dp on the 360° view), [at] the projection, null for points it does not show.
 */
internal fun DrawScope.drawSatellites(
    sats: SatLayer,
    s: Float,
    at: (Double, Double) -> Offset?,
    labelStyle: TextStyle,
    measurer: TextMeasurer,
    dot: Float = 2.8f * s,
    labelGap: Float = 8 * s,
    dash: Float = 3 * s,
    trackAlpha: Float = if (sats.trackHidden) 0.35f else 0.8f,
    halo: Boolean = true,
) {
    val track = sats.track
    if (track != null && track.size > 1) {
        val path = Path()
        var prev: Offset? = null
        for (p in track) {
            val o = at(p.alt, p.az)
            if (o != null) if (prev == null) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
            prev = o
        }
        val white = Color.White.copy(alpha = trackAlpha)
        drawPath(path, white, style = Stroke(width = 1.4f * s, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
        at(track.last().alt, track.last().az)?.let { drawCircle(white, 2.2f * s, it) }
    }
    for (n in sats.sats) {
        if (n.alt <= 0) continue
        val o = at(n.alt, n.az) ?: continue
        if (n.unseen == null) {
            if (halo) drawCircle(Color.White.copy(alpha = 0.25f), dot * 5 / 2.8f, o)
            drawCircle(Color.White, dot, o)
            label(measurer, n.sat.name, o.x, o.y - labelGap, labelStyle)
        } else {
            drawCircle(Color.White.copy(alpha = 0.55f), dot, o, style = Stroke(width = s))
            label(measurer, n.sat.name, o.x, o.y - labelGap, labelStyle.copy(color = labelStyle.color.copy(alpha = 0.55f)))
        }
    }
}

/** "3,4" */
internal fun frNumber(v: Double) = v.toString().removeSuffix(".0").replace('.', ',')

/**
 * The Moon of radius [r] with its phase, a glow [halo] wider; the lit side towards [angle] (degrees, clockwise from
 * the right of the screen): where the Sun is.
 */
internal fun DrawScope.drawMoon(o: Offset, r: Float, halo: Float, line: Float, phase: Double, angle: Float, dark: Double) {
    val k = (abs(cos(phase * RAD)) * r).toFloat()
    val crescent = cos(phase * RAD) > 0
    drawCircle(Color.White.copy(alpha = (0.12 * dark + 0.05).toFloat()), r + halo, o)
    drawCircle(Color(0xFF2B3040), r, o)
    drawCircle(Color(0xFF8A90A0), r, o, style = Stroke(width = line))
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
