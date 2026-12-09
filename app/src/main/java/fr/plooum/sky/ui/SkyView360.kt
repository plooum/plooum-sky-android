// The 360° view of the Ciel screen: the observer stands at the centre and sees the sky around them in perspective,
// the ground below the horizon. "Boussole", on at first, aims the view with the phone's orientation (hold it up like a
// window on the sky); off, drag to look around. Pinch to zoom, tap a body for its name. The time is the dome's: the slider moves the
// same offset. Ported from frontend/js/sky-immersive.js of the Plooum website, from a 2D canvas to Compose.
package fr.plooum.sky.ui

import android.graphics.Bitmap
import android.hardware.GeomagneticField
import android.view.Surface as AndroidSurface
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.plooum.sky.MAX_OFFSET_MIN
import fr.plooum.sky.R
import fr.plooum.sky.astro.DeepKind
import fr.plooum.sky.astro.MILKY_WAY_ALPHA
import fr.plooum.sky.astro.MILKY_WAY_RGB
import fr.plooum.sky.astro.MilkyWayMap
import fr.plooum.sky.astro.PLANETS
import fr.plooum.sky.astro.SatLayer
import fr.plooum.sky.astro.Sky
import fr.plooum.sky.astro.SkyData
import fr.plooum.sky.astro.deepVisibility
import fr.plooum.sky.astro.direction
import fr.plooum.sky.location.Orientation
import io.github.cosinekitty.astronomy.Body
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val BG_STEP_DP = 6f       // the sky and ground are computed in blocks of this size, then smoothed
private const val TAP_DP = 22f
private const val SENSOR_WAIT_MS = 2500L
private const val SMOOTH = 0.35         // low-pass on the sensor orientation (1 = raw)

private val GROUND_DAY = doubleArrayOf(70.0, 84.0, 62.0)
private val GROUND_NIGHT = doubleArrayOf(9.0, 12.0, 16.0)
private val GROUND_FAR_DAY = doubleArrayOf(120.0, 128.0, 110.0)
private val GROUND_FAR_NIGHT = doubleArrayOf(22.0, 27.0, 38.0)

/**
 * The sky and the ground behind everything, one opaque colour per block of [step] pixels ([bw] x [bh] blocks): the
 * inverse projection gives the altitude of each block. Blocks across the horizon mix sky and ground by how much of
 * them is above it, so there is no staircase once scaled up. [milkyWay] gives its brightness towards a direction.
 */
fun backgroundPixels(
    out: IntArray,
    bw: Int,
    bh: Int,
    step: Float,
    proj: Projector,
    sunAlt: Double,
    milkyWay: MilkyWayMap.Sampler?,
    milkyWayAlpha: Double,
) {
    val (zen, hor) = skyRgb(sunAlt)
    val dark = darkness(sunAlt)
    val near = DoubleArray(3) { GROUND_DAY[it] + (GROUND_NIGHT[it] - GROUND_DAY[it]) * dark }
    val far = DoubleArray(3) { GROUND_FAR_DAY[it] + (GROUND_FAR_NIGHT[it] - GROUND_FAR_DAY[it]) * dark }
    val mw = doubleArrayOf((MILKY_WAY_RGB shr 16 and 0xFF).toDouble(), (MILKY_WAY_RGB shr 8 and 0xFF).toDouble(), (MILKY_WAY_RGB and 0xFF).toDouble())
    val b = proj.basis
    val c = DoubleArray(3)
    val pxs = DoubleArray(bw) { ((it + 0.5) * step - proj.width / 2.0) / proj.scale }
    var i = 0
    for (y in 0 until bh) {
        val py = (proj.height / 2.0 - (y + 0.5) * step) / proj.scale
        for (x in 0 until bw) {
            // Inverse projection, inlined: this runs for every block of every frame.
            val px = pxs[x]
            val rho2 = px * px + py * py
            val dz = (4 - rho2) / (4 + rho2)
            val m = (1 + dz) / 2
            val pm = px * m
            val qm = py * m
            val z = pm * b.r.z + qm * b.u.z + dz * b.f.z
            val span = step * m / proj.scale
            val above = (0.5 + z / span).coerceIn(0.0, 1.0)
            val t = if (z <= 0) 0.0 else if (z >= 0.85) 1.0 else (z / 0.85).pow(0.55)
            c[0] = hor[0] + (zen[0] - hor[0]) * t
            c[1] = hor[1] + (zen[1] - hor[1]) * t
            c[2] = hor[2] + (zen[2] - hor[2]) * t
            if (milkyWay != null && z > -span) {
                val glow = milkyWay.at(pm * b.r.x + qm * b.u.x + dz * b.f.x, pm * b.r.y + qm * b.u.y + dz * b.f.y, z)
                if (glow > 0) {
                    val a = glow * milkyWayAlpha
                    c[0] += (mw[0] - c[0]) * a
                    c[1] += (mw[1] - c[1]) * a
                    c[2] += (mw[2] - c[2]) * a
                }
            }
            if (above < 1) {
                val g = min(1.0, max(0.0, -z) * 6)
                for (k in 0..2) {
                    val ground = far[k] + (near[k] - far[k]) * g
                    c[k] = ground + (c[k] - ground) * above
                }
            }
            out[i++] = (0xFF shl 24) or (c[0].roundToInt().coerceIn(0, 255) shl 16) or
                (c[1].roundToInt().coerceIn(0, 255) shl 8) or c[2].roundToInt().coerceIn(0, 255)
        }
    }
}

/** Degrees the screen is turned from the phone's natural orientation, counterclockwise. */
private fun screenAngle(view: View): Int = when (view.display?.rotation) {
    AndroidSurface.ROTATION_90 -> 90
    AndroidSurface.ROTATION_180 -> 180
    AndroidSurface.ROTATION_270 -> 270
    else -> 0
}

/**
 * Where the observer looks: azimuth ([yaw]) and altitude ([pitch]) in degrees, field of view, or the phone's
 * orientation while the compass is on. Read while drawing only, so turning the view redraws without recomposing.
 */
@Stable
class Look(yaw: Double, pitch: Double, fov: Double) {
    var yaw by mutableDoubleStateOf(yaw)
    var pitch by mutableDoubleStateOf(pitch)
    var fov by mutableDoubleStateOf(fov)
    var sensor by mutableStateOf<Basis?>(null)

    fun basis(): Basis = sensor ?: lookBasis(yaw, pitch)

    companion object {
        val Saver = listSaver<Look, Double>(save = { listOf(it.yaw, it.pitch, it.fov) }, restore = { Look(it[0], it[1], it[2]) })
    }
}

/** What a frame shows, in pixels: the projection, the deep-sky shapes and what can be tapped. */
private class Frame(val proj: Projector, val zoom: Float, val vis: Double, val shapes: List<DeepShape>, val hits: List<Hit>)

private fun frameOf(sky: Sky, sats: SatLayer?, look: Look, w: Float, h: Float, dp: Float): Frame {
    val proj = Projector(look.basis(), look.fov, w, h)
    val zoom = sqrt(FOV_START / look.fov).coerceIn(0.8, 2.0).toFloat() * dp
    val vis = if (sky.deep != null) deepVisibility(darkness(sky.sunAlt)) else 0.0
    // At a wide angle, only the brightest objects and the galaxies are named.
    val wide = look.fov > 80
    val shapes = if (vis > 0) {
        deepShapes(sky.deep!!, proj::at) { p ->
            val o = p.obj
            if (wide && !(o.mag <= 5 || o.kind == DeepKind.Galaxy)) "" else o.name.ifEmpty { o.id }
        }.filter { proj.onScreen(it.at, it.rx + 40 * dp) }
    } else {
        emptyList()
    }
    val hits = buildList {
        for (d in shapes) add(Hit(d.pos.obj.title, d.at, d.pos.alt, d.pos.az, deep = d.pos))
        sats?.sats?.forEach { s ->
            val pt = if (s.alt > 0) proj.at(s.alt, s.az) else null
            if (pt != null && proj.onScreen(pt, 40 * dp)) add(Hit(s.sat.name, pt, s.alt, s.az, sat = s))
        }
        for (p in sky.planets) {
            val pt = if (p.alt > 0) proj.at(p.alt, p.az) else null
            if (pt != null && proj.onScreen(pt, 40 * dp)) add(Hit(p.name, pt, p.alt, p.az, body = p.body))
        }
        val moon = if (sky.moon.alt > 0) proj.at(sky.moon.alt, sky.moon.az) else null
        if (moon != null && proj.onScreen(moon, 40 * dp)) add(Hit("Lune", moon, sky.moon.alt, sky.moon.az, body = Body.Moon))
        val sun = if (sky.sun.alt > -0.5) proj.at(sky.sun.alt, sky.sun.az) else null
        if (sun != null && proj.onScreen(sun, 40 * dp)) add(Hit("Soleil", sun, sky.sun.alt, sky.sun.az, body = Body.Sun))
    }
    return Frame(proj, zoom, vis, shapes, hits)
}

/** Full screen over the page: the 360° view at [shown], for the place at ([lat] of [sky], [lon]). */
@Composable
fun SkyView360(
    sky: Sky,
    lon: Double,
    data: SkyData,
    milkyWay: MilkyWayMap?,
    sats: SatLayer?,
    constellations: Boolean,
    shown: Long,
    now: Long,
    zone: ZoneId,
    offset: Int,
    onOffset: (Int) -> Unit,
    onNow: () -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current.density
    val orientation = remember { Orientation(context) }
    val measurer = rememberTextMeasurer(cacheSize = 200)

    // Facing the equator at first: where the planets and the Moon pass. The horizon a little below the middle.
    val look = rememberSaveable(saver = Look.Saver) { Look(if (sky.lat < 0) 0.0 else 180.0, 15.0, FOV_START) }
    // The compass is on from the start when the phone has the sensors; turning it off frees the view to be dragged.
    var compass by rememberSaveable { mutableStateOf(orientation.available) }
    var message by remember { mutableIntStateOf(0) }       // string resource, 0 for none
    var tip by remember { mutableStateOf<String?>(null) }
    val currentSky by rememberUpdatedState(sky)
    val currentSats by rememberUpdatedState(sats)

    // Stopping the compass keeps looking where the phone was pointing.
    fun stopCompass(note: Int) {
        look.sensor?.let {
            val a = aim(it.f)
            look.yaw = a.az
            look.pitch = a.alt.coerceIn(-89.0, 89.0)
        }
        look.sensor = null
        compass = false
        message = note
    }

    if (compass) {
        DisposableEffect(Unit) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
        LaunchedEffect(Unit) {
            message = R.string.view360_hold
            var seen = false
            launch {
                delay(SENSOR_WAIT_MS)
                if (!seen) stopCompass(R.string.view360_no_sensor)
            }
            // The rotation vector's north is the magnetic one.
            val declination = GeomagneticField(sky.lat.toFloat(), lon.toFloat(), 0f, System.currentTimeMillis()).declination
            orientation.readings().collect { r ->
                seen = true
                if (!r.absolute) message = R.string.view360_relative
                val raw = sensorBasis(r.matrix, screenAngle(view), if (r.absolute) declination.toDouble() else 0.0)
                look.sensor = look.sensor?.let { smooth(it, raw, SMOOTH) } ?: raw
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF03050D))) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = constraints.maxWidth.toFloat()
            val h = constraints.maxHeight.toFloat()
            val step = BG_STEP_DP * density
            val bw = ceil(w / step).toInt() + 1
            val bh = ceil(h / step).toInt() + 1
            val bgPixels = remember(bw, bh) { IntArray(bw * bh) }
            val bgBitmap = remember(bw, bh) { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) }
            val bgImage = remember(bgBitmap) { bgBitmap.asImageBitmap() }
            val description = stringResource(R.string.view360_description)

            Canvas(
                Modifier
                    .fillMaxSize()
                    .semantics { contentDescription = description }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoomBy, _ ->
                            look.fov = (look.fov / zoomBy).coerceIn(FOV_MIN, FOV_MAX)
                            if (look.sensor == null) {
                                // Degrees per pixel: the sky follows the finger.
                                val per = look.fov / max(size.width, size.height)
                                look.yaw = ((look.yaw - pan.x * per) % 360 + 360) % 360
                                look.pitch = (look.pitch + pan.y * per).coerceIn(-89.0, 89.0)
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { p ->
                            val hits = frameOf(currentSky, currentSats, look, size.width.toFloat(), size.height.toFloat(), density).hits
                            tip = nearest(hits, p, TAP_DP * density)?.key
                        }
                    },
            ) {
                val frame = frameOf(sky, sats, look, size.width, size.height, density)
                val mw = milkyWay
                val sample = if (mw != null && frame.vis > 0) mw.sampler(sky.lat, sky.lst) else null
                backgroundPixels(bgPixels, bw, bh, step, frame.proj, sky.sunAlt, sample, MILKY_WAY_ALPHA * frame.vis)
                bgBitmap.setPixels(bgPixels, 0, bw, 0, 0, bw, bh)
                drawImage(
                    bgImage,
                    dstSize = IntSize((bw * step).roundToInt(), (bh * step).roundToInt()),
                    filterQuality = FilterQuality.Low,
                )
                drawScene(sky, data, frame, constellations, darkness(sky.sunAlt), density, measurer)
                if (sats != null) {
                    drawSatellites(
                        sats, density, frame.proj::at, TextStyle(color = Color.White, fontSize = 12.sp, shadow = LABEL_SHADOW), measurer,
                        dot = 3 * frame.zoom, labelGap = 9 * frame.zoom, dash = 4 * density, trackAlpha = 0.8f, halo = false,
                    )
                }
            }

            tip?.let { key -> Tip(key, sky, sats, look, w, h, density) }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            ) {
                Head(look, Modifier.weight(1f))
                IconButton(
                    onClick = onClose,
                    colors = IconButtonDefaults.iconButtonColors(containerColor = Color(0x88000000), contentColor = Color.White),
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.view360_close))
                }
            }

            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xCC060A18),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.13f)),
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        TimeInfo(shown, now, zone, Modifier)
                        val sliderLabel = stringResource(R.string.view360_time)
                        Slider(
                            value = offset.toFloat(),
                            onValueChange = { onOffset((it / 5).roundToInt() * 5) },
                            valueRange = -MAX_OFFSET_MIN.toFloat()..MAX_OFFSET_MIN.toFloat(),
                            modifier = Modifier.semantics { contentDescription = sliderLabel },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = onNow) { Text(stringResource(R.string.dome_now)) }
                            if (orientation.available) {
                                val label = stringResource(R.string.view360_compass)
                                if (compass) {
                                    FilledTonalButton(onClick = { stopCompass(0) }) { Text(label) }
                                } else {
                                    OutlinedButton(onClick = {
                                        message = 0
                                        compass = true
                                    }) { Text(label) }
                                }
                            }
                        }
                        if (message != 0) {
                            Text(
                                stringResource(message),
                                color = Color.White.copy(alpha = 0.8f),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** "Regard vers S (180°) · hauteur 15°" */
@Composable
private fun Head(look: Look, modifier: Modifier) {
    val a = aim(look.basis().f)
    Text(
        stringResource(R.string.view360_head, direction(a.az), a.az.roundToInt() % 360, a.alt.roundToInt()),
        color = Color.White.copy(alpha = 0.87f),
        style = MaterialTheme.typography.bodyMedium,
        modifier = modifier,
    )
}

/** The name of the body tapped ([key]), above it (below near the top of the screen); none once it leaves the screen. */
@Composable
private fun Tip(key: String, sky: Sky, sats: SatLayer?, look: Look, widthPx: Float, heightPx: Float, density: Float) {
    val hit = frameOf(sky, sats, look, widthPx, heightPx, density).hits.find { it.key == key } ?: return
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xEE0B1124),
        contentColor = Color.White,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
        shadowElevation = 8.dp,
        modifier = Modifier
            .layout { measurable, constraints ->
                val p = measurable.measure(Constraints(maxWidth = 240.dp.roundToPx().coerceAtMost(constraints.maxWidth)))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val edge = 90.dp.toPx()
                    val cx = if (widthPx > 2 * edge) hit.at.x.coerceIn(edge, widthPx - edge) else widthPx / 2
                    val y = if (hit.at.y < 140.dp.toPx()) hit.at.y + 18.dp.toPx() else hit.at.y - p.height - 16.dp.toPx()
                    p.place((cx - p.width / 2f).roundToInt(), y.roundToInt())
                }
            },
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(hit.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(R.string.bubble_height_direction, hit.alt.roundToInt(), direction(hit.az)),
                style = MaterialTheme.typography.bodySmall,
            )
            hit.deep?.let {
                Text(
                    stringResource(R.string.bubble_deep, it.obj.kind.label, frNumber(it.obj.mag)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            hit.sat?.unseen?.let { Text(stringResource(unseenText(it)), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun DrawScope.drawScene(
    sky: Sky,
    data: SkyData,
    frame: Frame,
    constellations: Boolean,
    dark: Double,
    dp: Float,
    measurer: TextMeasurer,
) {
    val proj = frame.proj
    val zoom = frame.zoom
    fun at(alt: Double, az: Double) = proj.at(alt, az)
    val labelStyle = TextStyle(color = Color.White, fontSize = 12.sp, shadow = LABEL_SHADOW)

    // The Sun's glow first: everything else shows on top of it.
    val sunPt = if (sky.sun.alt > -1) at(sky.sun.alt, sky.sun.az) else null
    if (sunPt != null && proj.onScreen(sunPt, 200 * dp)) {
        val r = 90 * zoom
        drawCircle(Brush.radialGradient(listOf(Color(255, 230, 150, 140), Color(255, 230, 150, 0)), sunPt, r), r, sunPt)
    }

    if (frame.shapes.isNotEmpty()) drawDeep360(frame.shapes, frame.vis.toFloat(), zoom, dp, measurer)

    if (constellations && sky.constellations != null) {
        val path = Path()
        for (run in sky.constellations.lines) {
            var prev: Offset? = null
            for (p in run) {
                val pt = at(p.alt, p.az)
                if (pt != null && prev != null) {
                    path.moveTo(prev.x, prev.y)
                    path.lineTo(pt.x, pt.y)
                }
                prev = pt
            }
        }
        drawPath(path, blend(intArrayOf(29, 63, 122), intArrayOf(159, 180, 255), dark).copy(alpha = 0.5f), style = Stroke(width = dp))
        val nameStyle = TextStyle(color = blend(intArrayOf(29, 63, 122), intArrayOf(207, 216, 255), dark).copy(alpha = 0.75f), fontSize = 11.sp)
        for ((name, p) in sky.constellations.names) {
            if (p.alt <= 5) continue
            val pt = at(p.alt, p.az)
            if (proj.onScreen(pt, 40 * dp)) label(measurer, name, pt!!.x, pt.y, nameStyle)
        }
    }

    val starFill = blend(intArrayOf(13, 42, 92), intArrayOf(255, 255, 255), dark).copy(alpha = 0.9f)
    for (i in data.stars.indices) {
        val alt = sky.starAlt[i]
        if (alt <= 0) continue
        val pt = at(alt, sky.starAz[i])
        if (!proj.onScreen(pt, 4 * dp)) continue
        drawCircle(starFill, max(0.6, 0.6 + (4.6 - data.stars[i].mag) * 0.55).toFloat() * zoom, pt!!)
    }

    for (p in sky.planets) {
        if (p.alt <= 0) continue
        val pt = at(p.alt, p.az)
        if (!proj.onScreen(pt, 40 * dp)) continue
        drawCircle(Color(PLANETS.first { it.body == p.body }.color), 3.6f * zoom, pt!!)
        label(measurer, p.name, pt.x, pt.y - 9 * zoom, labelStyle)
    }

    if (sky.moon.alt > 0) {
        val pt = at(sky.moon.alt, sky.moon.az)
        if (pt != null && proj.onScreen(pt, 40 * dp)) {
            // The lit side faces the Sun: the screen direction of a point a little towards it.
            val mv = vec(sky.moon.alt, sky.moon.az)
            val sv = vec(sky.sun.alt, sky.sun.az)
            val toward = proj.project((mv + (sv - mv) * 0.02).unit())
            val angle = if (toward != null) Math.toDegrees(atan2((toward.y - pt.y).toDouble(), (toward.x - pt.x).toDouble())).toFloat() else 0f
            val r = 10 * zoom
            drawMoon(pt, r, 6 * dp, 0.6f * dp, sky.moonPhase, angle, dark)
            label(measurer, "Lune", pt.x, pt.y + r + 15 * dp, labelStyle)
        }
    }

    if (sky.sun.alt > -0.5 && sunPt != null && proj.onScreen(sunPt, 40 * dp)) {
        drawCircle(Color(0xFFFFF3B0), 10 * zoom, sunPt)
    }

    // The horizon and the 8 directions, on top so they stay readable.
    val horizon = Path()
    var prev: Offset? = null
    for (az in 0..360 step 2) {
        val pt = at(0.0, az.toDouble())
        if (pt != null && prev != null && abs(pt.x - prev.x) < size.width) {
            horizon.moveTo(prev.x, prev.y)
            horizon.lineTo(pt.x, pt.y)
        }
        prev = pt
    }
    drawPath(horizon, Color.White.copy(alpha = (0.35 + 0.15 * (1 - dark)).toFloat()), style = Stroke(width = 1.2f * dp))
    for (az in 0 until 360 step 45) {
        val pt = at(0.0, az.toDouble())
        if (!proj.onScreen(pt, 40 * dp)) continue
        val main = az % 90 == 0
        drawRect(Color.White.copy(alpha = 0.6f), Offset(pt!!.x - 0.75f * dp, pt.y - 6 * dp), Size(1.5f * dp, 12 * dp))
        val style = TextStyle(
            color = if (main) Color.White else Color.White.copy(alpha = 0.85f),
            fontSize = if (main) 17.sp else 13.sp,
            fontWeight = if (main) FontWeight.SemiBold else FontWeight.Normal,
            shadow = LABEL_SHADOW,
        )
        label(measurer, direction(az.toDouble()), pt.x, pt.y + (if (main) 26 else 22) * dp, style)
    }
}

/** The deep-sky objects as on the dome, with minimum sizes that grow with the zoom. */
private fun DrawScope.drawDeep360(deep: List<DeepShape>, vis: Float, zoom: Float, dp: Float, measurer: TextMeasurer) {
    val line = Stroke(width = dp)
    val dotted = Stroke(width = dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2 * dp, 2 * dp)))
    for (d in deep) {
        val k = d.pos.obj.kind
        val col = Color(k.red, k.green, k.blue)
        fun c(alpha: Float) = col.copy(alpha = alpha * vis)
        val o = d.at
        val deg = Math.toDegrees(d.angle.toDouble()).toFloat()
        when (k) {
            DeepKind.Galaxy -> rotate(deg, pivot = o) {
                val rx = max(d.rx, 4.5f * zoom)
                val ry = max(d.ry, 2.2f * zoom)
                val oval = Rect(o.x - rx, o.y - ry, o.x + rx, o.y + ry)
                drawOval(c(0.3f), oval.topLeft, oval.size)
                drawOval(c(0.85f), oval.topLeft, oval.size, style = line)
            }
            DeepKind.Nebula -> rotate(deg, pivot = o) {
                val r = max(d.rx, 4f * zoom)
                drawRect(c(0.15f), Offset(o.x - r, o.y - r), Size(2 * r, 2 * r))
                drawRect(c(0.85f), Offset(o.x - r, o.y - r), Size(2 * r, 2 * r), style = line)
            }
            DeepKind.Globular -> {
                val r = max(d.rx, 3.2f * zoom)
                drawCircle(c(0.3f), r, o)
                drawCircle(c(0.85f), r, o, style = line)
            }
            DeepKind.Open -> drawCircle(c(0.85f), max(d.rx, 4.5f * zoom), o, style = dotted)
        }
        if (d.text.isNotEmpty()) {
            val below = max(d.ry, (if (k == DeepKind.Galaxy) 2.2f else 4f) * zoom)
            label(measurer, d.text, o.x, o.y + below + 13 * dp, TextStyle(color = c(1f), fontSize = 11.sp, shadow = LABEL_SHADOW))
        }
    }
}
