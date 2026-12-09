// The world map of the position picker: the countries of Natural Earth (from world-atlas, converted by
// scripts/convert-world-map.mjs), in an equirectangular projection repeated every 360 degrees, with pan, pinch, zoom
// buttons and a tap to place the pin.
package fr.plooum.sky.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.plooum.sky.data.Position
import fr.plooum.sky.ui.theme.Accent
import fr.plooum.sky.ui.theme.Night
import fr.plooum.sky.ui.theme.PanelHigh
import fr.plooum.sky.ui.theme.TextMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** The map: land rings and coast or border lines, as (lon, lat) pairs in degrees; longitudes may pass +-180. */
class WorldMapData(val land: List<FloatArray>, val lines: List<FloatArray>) {
    companion object {
        const val ASSET = "world/world-map.bin"

        @Volatile private var cached: WorldMapData? = null

        /** Reads the asset once per run (about 180 000 points). */
        suspend fun load(context: Context): WorldMapData = cached ?: withContext(Dispatchers.IO) {
            context.assets.open(ASSET).use(::read)
        }.also { cached = it }

        /** Reads the format written by scripts/convert-world-map.mjs. */
        fun read(input: InputStream): WorldMapData {
            val d = DataInputStream(BufferedInputStream(input))
            val magic = ByteArray(4).also(d::readFully).toString(Charsets.ISO_8859_1)
            require(magic == "PSKW") { "Not a world map: $magic" }
            require(d.readInt() == 1) { "Unknown world map version" }
            fun list() = List(d.readInt()) {
                val n = d.readInt()
                FloatArray(n * 2) { d.readShort() / 100f }
            }
            return WorldMapData(land = list(), lines = list())
        }
    }
}

/**
 * An equirectangular view of a [width] x [height] pixel canvas: ([centerLon], [centerLat]) at its middle, [scale]
 * pixels per degree. The map repeats every 360 degrees of longitude; latitudes stop at the poles.
 */
data class MapView(val centerLon: Double, val centerLat: Double, val scale: Double, val width: Int, val height: Int) {
    /** Whole world across the width, at the least. */
    val minScale: Double get() = width / 360.0
    /** About 4 degrees across, at the most: closer than the 0.01 degree the position is kept to is not needed. */
    val maxScale: Double get() = width / 4.0

    fun toScreen(lon: Double, lat: Double) = Offset(
        ((lon - centerLon) * scale + width / 2.0).toFloat(),
        ((centerLat - lat) * scale + height / 2.0).toFloat(),
    )

    /** The position under a point of the canvas, or null beyond the poles. */
    fun toPosition(at: Offset): Position? {
        val lat = centerLat - (at.y - height / 2.0) / scale
        if (lat !in -90.0..90.0) return null
        return Position.of(lat, wrapLon(centerLon + (at.x - width / 2.0) / scale))
    }

    fun panned(by: Offset) = copy(centerLon = wrapLon(centerLon - by.x / scale), centerLat = centerLat + by.y / scale).clamped()

    /** Zooms by [factor], the point under [focus] staying in place. */
    fun zoomed(factor: Double, focus: Offset): MapView {
        val s = (scale * factor).coerceIn(minScale, maxScale)
        val dx = focus.x - width / 2.0
        val dy = focus.y - height / 2.0
        // The point under the focus: centerLon + dx / scale, before and after.
        return copy(
            centerLon = wrapLon(centerLon + dx / scale - dx / s),
            centerLat = centerLat - dy / scale + dy / s,
            scale = s,
        ).clamped()
    }

    /** Keeps the poles at the edges, or the equator in the middle when the whole height of the map fits. */
    fun clamped(): MapView {
        val s = scale.coerceIn(minScale, maxScale)
        val half = height / 2.0 / s
        val lat = if (half >= 90) 0.0 else centerLat.coerceIn(-90 + half, 90 - half)
        return copy(scale = s, centerLat = lat)
    }

    companion object {
        /** Longitude in [-180, 180). */
        fun wrapLon(lon: Double): Double = lon - 360 * floor((lon + 180) / 360)

        /** About 40 degrees across (a country and its neighbours) around [center]. */
        fun around(center: Position, size: IntSize) =
            MapView(center.longitude, center.latitude, size.width / 40.0, size.width, size.height).clamped()
    }
}

private val Ocean = Night
private val Land = Color(0xFF1F2A4D)
private val Border = Color(0xFF5B6A9E)
private val Grid = Color(0x228C9CFF)

/** The map, from [start] (centred there), with the pin on [pick]; a tap moves the pin. */
@Composable
fun WorldMap(data: WorldMapData, start: Position, pick: Position?, onPick: (Position) -> Unit, modifier: Modifier = Modifier) {
    val land = remember(data) { path(data.land, close = true) }
    val lines = remember(data) { path(data.lines, close = false) }
    val currentOnPick by rememberUpdatedState(onPick)
    BoxWithConstraints(modifier.clipToBounds()) {
        val size = with(LocalDensity.current) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
        var view by remember(size) { mutableStateOf(MapView.around(start, size)) }
        val description = pick?.let { positionText(it.latitude, it.longitude) } ?: ""
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .pointerInput(size) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        view = view.zoomed(zoom.toDouble(), centroid).panned(pan)
                    }
                }
                .pointerInput(size) {
                    detectTapGestures(
                        onDoubleTap = { view = view.zoomed(2.0, it) },
                        onTap = { at -> view.toPosition(at)?.let(currentOnPick) },
                    )
                },
        ) {
            drawRect(Ocean)
            val v = view
            grid(v)
            // The map spans about -191..191 degrees: drawn once per turn that shows.
            val halfSpan = v.width / 2.0 / v.scale
            val turns = (-2..2).filter { k ->
                val lo = -191.0 + 360 * k
                val hi = 191.0 + 360 * k
                hi >= v.centerLon - halfSpan && lo <= v.centerLon + halfSpan
            }
            val hairline = Stroke(width = (1.dp.toPx() / v.scale).toFloat())
            for (k in turns) {
                withTransform({
                    translate(
                        left = (v.width / 2.0 + (360 * k - v.centerLon) * v.scale).toFloat(),
                        top = (v.height / 2.0 + v.centerLat * v.scale).toFloat(),
                    )
                    scale(v.scale.toFloat(), v.scale.toFloat(), pivot = Offset.Zero)
                }) {
                    drawPath(land, Land)
                    drawPath(lines, Border, style = hairline)
                }
            }
            pick?.let { p ->
                // The copy of the pin nearest the middle of the view.
                val lon = p.longitude + 360 * Math.round((v.centerLon - p.longitude) / 360)
                val at = v.toScreen(lon, p.latitude)
                drawCircle(Accent.copy(alpha = 0.25f), radius = 14.dp.toPx(), center = at)
                drawCircle(Accent, radius = 6.dp.toPx(), center = at)
                drawCircle(TextMain, radius = 6.dp.toPx(), center = at, style = Stroke(width = 1.5.dp.toPx()))
            }
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
        ) {
            ZoomButton("+", "Zoomer") { view = view.zoomed(2.0, Offset(size.width / 2f, size.height / 2f)) }
            ZoomButton("−", "Dézoomer") { view = view.zoomed(0.5, Offset(size.width / 2f, size.height / 2f)) }
        }
    }
}

@Composable
private fun ZoomButton(text: String, label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = PanelHigh,
        contentColor = TextMain,
        modifier = Modifier.size(44.dp).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) { Text(text, fontSize = 22.sp) }
    }
}

/** Meridians and parallels, every 30 degrees far out down to every degree close in. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.grid(v: MapView) {
    val minGap = 70.dp.toPx()
    val step = listOf(1, 2, 5, 10, 15, 30).firstOrNull { it * v.scale >= minGap } ?: 30
    val halfW = v.width / 2.0 / v.scale
    val halfH = v.height / 2.0 / v.scale
    val stroke = 1.dp.toPx()
    var lon = floor((v.centerLon - halfW) / step) * step
    while (lon <= v.centerLon + halfW) {
        val x = v.toScreen(lon, 0.0).x
        val top = max(0f, v.toScreen(lon, 90.0).y)
        val bottom = minOf(v.height.toFloat(), v.toScreen(lon, -90.0).y)
        drawLine(Grid, Offset(x, top), Offset(x, bottom), stroke)
        lon += step
    }
    var lat = (floor(maxOf(-90.0, v.centerLat - halfH) / step) * step).roundToInt()
    while (lat <= minOf(90.0, v.centerLat + halfH)) {
        val y = v.toScreen(0.0, lat.toDouble()).y
        drawLine(Grid, Offset(0f, y), Offset(v.width.toFloat(), y), stroke)
        lat += step
    }
}

/** One path in degrees, y = -latitude (north up once scaled). */
private fun path(list: List<FloatArray>, close: Boolean) = Path().apply {
    for (r in list) {
        moveTo(r[0], -r[1])
        var i = 2
        while (i < r.size) {
            lineTo(r[i], -r[i + 1])
            i += 2
        }
        if (close) close()
    }
}
