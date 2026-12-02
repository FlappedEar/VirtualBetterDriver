package com.flappedear.vbd.assettocorsa

import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The pages laid out field by field as the AC1 structs declare them (pack 4), so the offsets the
 * reader uses are checked against the declared field order, not against themselves.
 */
class AcPagesTest {
    /** A C struct written in field order: 4-byte fields aligned to 4, wchar_t arrays to 2. */
    private class Struct {
        val buf: ByteBuffer = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        private val at = HashMap<String, Int>()

        private fun align(n: Int) {
            while (buf.position() % n != 0) buf.put(0)
        }

        fun int(name: String, v: Int = 0) = apply { align(4); at[name] = buf.position(); buf.putInt(v) }
        fun float(name: String, v: Float = 0f) = apply { align(4); at[name] = buf.position(); buf.putFloat(v) }
        fun floats(name: String, n: Int, vararg v: Float) = apply {
            align(4)
            at[name] = buf.position()
            repeat(n) { buf.putFloat(v.getOrElse(it) { 0f }) }
        }
        fun wide(name: String, n: Int, v: String = "") = apply {
            align(2)
            at[name] = buf.position()
            repeat(n) { buf.putChar(v.getOrElse(it) { '\u0000' }) }
        }

        fun offset(name: String) = at.getValue(name)
        fun end(): Int = buf.position().also { align(4) }
    }

    private fun physics() = Struct()
        .int("packetId", 77).float("gas", 0.75f).float("brake", 0.25f).float("fuel").int("gear", 4).int("rpms", 6500)
        .float("steerAngle", -0.5f).float("speedKmh", 180f).floats("velocity", 3).floats("accG", 3, 1.5f, 1f, -2f)
        .floats("wheelSlip", 4).floats("wheelLoad", 4).floats("wheelsPressure", 4).floats("wheelAngularSpeed", 4)
        .floats("tyreWear", 4).floats("tyreDirtyLevel", 4).floats("tyreCoreTemperature", 4).floats("camberRad", 4)
        .floats("suspensionTravel", 4).float("drs").float("tc").float("heading", 1.25f).float("pitch").float("roll")

    private fun graphics() = Struct()
        .int("packetId", 9).int("status", 2).int("session", 0)
        .wide("currentTime", 15).wide("lastTime", 15).wide("bestTime", 15).wide("split", 15)
        .int("completedLaps", 3).int("position").int("iCurrentTime", 61_234).int("iLastTime").int("iBestTime")
        .float("sessionTimeLeft").float("distanceTraveled").int("isInPit", 0).int("currentSectorIndex")
        .int("lastSectorTime").int("numberOfLaps").wide("tyreCompound", 33).float("replayTimeMultiplier")
        .float("normalizedCarPosition", 0.5f).floats("carCoordinates", 3, 100f, 5f, -200f).float("penaltyTime")
        .int("flag").int("idealLineOn").int("isInPitLane", 1).float("surfaceGrip")

    private fun static() = Struct()
        .wide("smVersion", 15, "1.7").wide("acVersion", 15, "1.16").int("numberOfSessions").int("numCars")
        .wide("carModel", 33, "ks_mazda_mx5_cup").wide("track", 33, "ks_brands_hatch").wide("playerName", 33)
        .wide("playerSurname", 33).wide("playerNick", 33).int("sectorCount").float("maxTorque").float("maxPower")
        .int("maxRpm").float("maxFuel").floats("suspensionMaxTravel", 4).floats("tyreRadius", 4).float("maxTurboBoost")
        .float("deprecated1").float("deprecated2").int("penaltiesEnabled").float("aidFuelRate").float("aidTireRate")
        .float("aidMechanicalDamage").int("aidAllowTyreBlankets").float("aidStability").int("aidAutoClutch")
        .int("aidAutoBlip").int("hasDRS").int("hasERS").int("hasKERS").float("kersMaxJoules")
        .int("engineBrakeSettingsCount").int("ersPowerControllerCount").float("trackSPlineLength", 3908f)
        .wide("trackConfiguration", 15, "indy")

    @Test
    fun `the offsets are those of the declared fields`() {
        val l = AcLayout.AssettoCorsa
        val g = graphics()
        assertEquals(252, g.offset("carCoordinates"))
        assertEquals(l.carCoordinatesOffset, g.offset("carCoordinates"))
        assertEquals(l.isInPitLaneOffset, g.offset("isInPitLane"))
        assertEquals(248, g.offset("normalizedCarPosition"))
        assertEquals(176, g.offset("tyreCompound"))
        assertTrue(g.end() <= l.graphicsBytes)
        val p = physics()
        assertEquals(208, p.offset("heading"))
        assertTrue(p.end() <= l.physicsBytes)
        val s = static()
        assertEquals(520, s.offset("trackSPlineLength"))
        assertEquals(524, s.offset("trackConfiguration"))
        assertEquals(l.staticBytes, s.end())
    }

    @Test
    fun `reads the pages`() {
        val p = AcPhysics.read(physics().buf)
        assertEquals(77, p.packetId)
        assertEquals(0.75, p.gas)
        assertEquals(0.25, p.brake)
        assertEquals(4, p.gear)
        assertEquals(6500.0, p.rpm)
        assertEquals(-0.5, p.steerAngle)
        assertEquals(180.0, p.speedKmh)
        assertEquals(1.5, p.lateralG)
        assertEquals(-2.0, p.longitudinalG)
        assertEquals(1.25, p.heading)

        val g = AcGraphics.read(graphics().buf)
        assertEquals(AcStatus.Live, g.status)
        assertEquals(3, g.completedLaps)
        assertEquals(61_234, g.currentLapMillis)
        assertFalse(g.isInPit)
        assertTrue(g.isInPitLane)
        assertEquals(0.5, g.normalizedCarPosition)
        assertEquals(Triple(100.0, 5.0, -200.0), Triple(g.x, g.y, g.z))

        val s = AcStatic.read(static().buf)
        assertEquals("1.7", s.smVersion)
        assertEquals("1.16", s.acVersion)
        assertEquals("ks_mazda_mx5_cup", s.carModel)
        assertEquals("ks_brands_hatch", s.track)
        assertEquals("indy", s.trackConfiguration)
        assertEquals(3908.0, s.trackSplineLength)
    }

    @Test
    fun `an unknown status is off`() {
        assertEquals(AcStatus.Off, AcStatus.of(17))
        assertEquals(AcStatus.Pause, AcStatus.of(3))
    }
}
