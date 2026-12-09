package fr.plooum.sky.ui

import androidx.compose.ui.geometry.Offset
import fr.plooum.sky.data.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class WorldMapTest {
    private val view = MapView(centerLon = 2.35, centerLat = 48.85, scale = 27.0, width = 1080, height = 1500)

    @Test
    fun `the middle of the view is its centre, and a tap gives back the point drawn there`() {
        assertEquals(Position(48.85, 2.35), view.toPosition(Offset(540f, 750f)))
        val at = view.toScreen(-4.49, 48.39)
        assertEquals(Position(48.39, -4.49), view.toPosition(at))
    }

    @Test
    fun `longitudes wrap around the antimeridian`() {
        assertEquals(-170.0, MapView.wrapLon(190.0), 1e-9)
        assertEquals(170.0, MapView.wrapLon(-190.0), 1e-9)
        assertEquals(-180.0, MapView.wrapLon(180.0), 1e-9)
        val fiji = view.copy(centerLon = 179.0, centerLat = -17.0)
        // 2 degrees east of 179 E is 179 W.
        assertEquals(Position(-17.0, -179.0), fiji.toPosition(Offset(540f + 2 * 27f, 750f)))
        assertEquals(-179.0, fiji.panned(Offset(-2 * 27f, 0f)).centerLon, 1e-9)
    }

    @Test
    fun `nothing is picked beyond the poles`() {
        val world = MapView(0.0, 0.0, 1080 / 360.0, 1080, 1500)
        assertNull(world.toPosition(Offset(540f, 5f)))
        assertNotNull(world.toPosition(Offset(540f, 750f)))
    }

    @Test
    fun `zooming keeps the point under the fingers in place`() {
        val focus = Offset(800f, 400f)
        val before = view.toPosition(focus)!!
        val zoomed = view.zoomed(2.0, focus)
        assertEquals(54.0, zoomed.scale, 1e-9)
        assertEquals(before, zoomed.toPosition(focus))
    }

    @Test
    fun `zoom stops at the whole world and at a few degrees`() {
        assertEquals(1080 / 360.0, view.zoomed(1e-6, Offset.Zero).scale, 1e-9)
        assertEquals(1080 / 4.0, view.zoomed(1e6, Offset.Zero).scale, 1e-9)
    }

    @Test
    fun `the poles stay at the edges, the equator in the middle when the whole map fits`() {
        val north = view.copy(centerLat = 89.0).clamped()
        assertEquals(90.0 - 750 / 27.0, north.centerLat, 1e-9)
        val world = MapView(0.0, 60.0, 1080 / 360.0, 1080, 1500).clamped()
        assertEquals(0.0, world.centerLat, 1e-9)
    }

    @Test
    fun `the world map asset reads, with land around Paris and none in mid-Atlantic`() {
        val data = javaClass.classLoader!!.getResourceAsStream(WorldMapData.ASSET).use { WorldMapData.read(it) }
        assertTrue(data.land.size > 1000)
        assertTrue(data.lines.size > 1000)
        val all = data.land + data.lines
        assertTrue(all.all { r -> r.indices.step(2).all { abs(r[it]) <= 191f && abs(r[it + 1]) <= 90f } })
        assertTrue(data.land.any { inside(it, 2.35f, 48.85f) })
        assertTrue(data.land.none { inside(it, -30f, 40f) })
        // Antarctica is closed through the pole, so the pole is land.
        assertTrue(data.land.any { inside(it, 0f, -89.5f) })
    }

    /** Even-odd test of a point against one ring of (lon, lat) pairs. */
    private fun inside(r: FloatArray, lon: Float, lat: Float): Boolean {
        var inside = false
        var j = r.size - 2
        for (i in 0 until r.size step 2) {
            val (xi, yi, xj, yj) = listOf(r[i], r[i + 1], r[j], r[j + 1])
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }
}
