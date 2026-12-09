package fr.plooum.sky.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LookTest {
    private fun assertVec(expected: V3, actual: V3, tolerance: Double = 1e-9) {
        assertTrue("expected $expected, got $actual", (expected - actual).let { abs(it.x) + abs(it.y) + abs(it.z) } < tolerance)
    }

    private fun assertOrthonormal(b: Basis) {
        for (v in listOf(b.r, b.u, b.f)) assertEquals(1.0, v dot v, 1e-9)
        assertEquals(0.0, b.r dot b.u, 1e-9)
        assertEquals(0.0, b.r dot b.f, 1e-9)
        assertEquals(0.0, b.u dot b.f, 1e-9)
        // Right-handed as seen from behind the screen: right x up = towards the viewer.
        assertVec(b.f * -1.0, b.r cross b.u)
    }

    @Test
    fun `the direction looked at is the centre of the screen, east on the left when facing south`() {
        val b = lookBasis(180.0, 0.0)
        assertOrthonormal(b)
        val proj = Projector(b, FOV_START, 1080f, 2400f)
        val centre = proj.at(0.0, 180.0)!!
        assertEquals(540f, centre.x, 1e-3f)
        assertEquals(1200f, centre.y, 1e-3f)
        assertTrue(proj.at(0.0, 150.0)!!.x < 540f)       // south-east
        assertTrue(proj.at(0.0, 210.0)!!.x > 540f)       // south-west
        assertTrue(proj.at(30.0, 180.0)!!.y < 1200f)      // higher is up
        // The horizon is level when the view is.
        assertEquals(1200f, proj.at(0.0, 200.0)!!.y, 1e-3f)
        // Behind the observer: not drawn.
        assertNull(proj.at(0.0, 0.0))
    }

    @Test
    fun `the field of view spans the larger side of the screen`() {
        val proj = Projector(lookBasis(0.0, 0.0), 100.0, 1080f, 2400f)
        assertEquals(0f, proj.at(50.0, 0.0)!!.y, 1e-2f)
        assertEquals(2400f, proj.at(-50.0, 0.0)!!.y, 1e-2f)
    }

    @Test
    fun `the inverse projection finds the direction under a pixel`() {
        val proj = Projector(lookBasis(123.0, 37.0), 70.0, 1080f, 2400f)
        for ((alt, az) in listOf(37.0 to 123.0, 10.0 to 100.0, 60.0 to 150.0, -5.0 to 140.0)) {
            val p = proj.at(alt, az)!!
            assertVec(vec(alt, az), proj.direction(p.x.toDouble(), p.y.toDouble()), 1e-5)
        }
        val a = aim(vec(37.0, 123.0))
        assertEquals(37.0, a.alt, 1e-9)
        assertEquals(123.0, a.az, 1e-9)
    }

    @Test
    fun `the phone held up in portrait looks out of its back`() {
        // Device x east, y up, z (out of the screen) south: the back faces north.
        val upright = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
        val b = sensorBasis(upright, 0)
        assertOrthonormal(b)
        assertVec(V3(0.0, 1.0, 0.0), b.f, 1e-6)
        assertVec(V3(0.0, 0.0, 1.0), b.u, 1e-6)
        // The sensor's north is the magnetic one: 2 degrees east of the true north here.
        assertEquals(2.0, aim(sensorBasis(upright, 0, 2.0).f).az, 1e-6)
        // Flat on a table, screen up: looking at the ground.
        val flat = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        assertEquals(-90.0, aim(sensorBasis(flat, 0).f).alt, 1e-6)
    }

    @Test
    fun `in landscape the screen's up follows the turned phone`() {
        // Turned counterclockwise, facing north: device x up, y west, z south.
        val m = floatArrayOf(0f, -1f, 0f, 0f, 0f, -1f, 1f, 0f, 0f)
        val b = sensorBasis(m, 90)
        assertVec(V3(1.0, 0.0, 0.0), b.r, 1e-6)
        assertVec(V3(0.0, 0.0, 1.0), b.u, 1e-6)
        assertVec(V3(0.0, 1.0, 0.0), b.f, 1e-6)
    }

    @Test
    fun `smoothing the sensor keeps the frame orthonormal`() {
        val b = smooth(lookBasis(10.0, 20.0), lookBasis(40.0, -10.0), 0.35)
        assertOrthonormal(b)
        val a = aim(b.f)
        assertTrue(a.az in 10.0..40.0 && a.alt in -10.0..20.0)
    }

    @Test
    fun `sky above the horizon and ground below it`() {
        val proj = Projector(lookBasis(180.0, 0.0), FOV_START, 1080f, 2400f)
        val step = 16f
        val bw = 1080 / 16 + 1
        val bh = 2400 / 16 + 1
        val out = IntArray(bw * bh)
        backgroundPixels(out, bw, bh, step, proj, sunAlt = -30.0, milkyWay = null, milkyWayAlpha = 0.0)
        assertTrue(out.all { it ushr 24 == 0xFF })
        // Night: the near ground is dark gray-blue, the sky over 50 degrees close to the zenith's colour.
        assertEquals(0xFF090C10.toInt(), out[(bh - 1) * bw + bw / 2])
        val (zenith, _) = skyRgb(-30.0)
        val top = out[bw / 2]
        assertTrue(abs((top shr 16 and 0xFF) - zenith[0]) <= 2 && abs((top and 0xFF) - zenith[2]) <= 3)
    }
}
