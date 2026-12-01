package com.flappedear.vbd.iracing

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/**
 * iRacing's irsdk data layout, the same in live shared memory and in .ibt files (FBBD-490): a header, then
 * (in .ibt files) a disk sub-header, the variable headers, the session info YAML and the variable buffers.
 * Little-endian. Offsets as pyirsdk 1.3.7 reads them; see the Confluence page "Virtual BetterDriver".
 */
object Irsdk {
    const val HeaderBytes = 112
    const val VarBufOffset = 48
    const val VarBufBytes = 16
    const val MaxBufs = 4
    const val DiskSubHeaderOffset = 112
    const val DiskSubHeaderBytes = 32
    const val VarHeaderBytes = 144
    const val NameBytes = 32
    const val DescBytes = 64
    const val UnitBytes = 32

    /** Live shared memory and its data-valid event (Windows, FBBD-491). */
    const val MemMapName = "Local\\IRSDKMemMapFileName"
    const val DataValidEventName = "Local\\IRSDKDataValidEvent"

    /** Header status bit: the sim is running and the data is valid. */
    const val StatusConnected = 1

    /** Session info is UTF-8 when it starts with this; otherwise cp1252. */
    private val Utf8Mark = "---\nWeekendInfo:\n Encoding: UTF8".toByteArray(Charsets.US_ASCII)
    private val Cp1252: Charset = Charset.forName("windows-1252")

    internal fun ByteBuffer.le(): ByteBuffer = order(ByteOrder.LITTLE_ENDIAN)

    /** A NUL-padded string field of [length] bytes at [offset]. */
    internal fun ByteBuffer.fixedString(offset: Int, length: Int): String {
        val bytes = ByteArray(length)
        for (i in 0 until length) bytes[i] = get(offset + i)
        val end = bytes.indexOf(0).let { if (it < 0) length else it }
        return String(bytes, 0, end, Charsets.ISO_8859_1).trim()
    }

    /** The session info YAML from its raw bytes, trailing NULs dropped. */
    fun decodeSessionInfo(raw: ByteArray): String {
        var end = raw.size
        while (end > 0 && raw[end - 1] == 0.toByte()) end--
        val utf8 = raw.size >= Utf8Mark.size && Utf8Mark.indices.all { raw[it] == Utf8Mark[it] }
        return String(raw, 0, end, if (utf8) Charsets.UTF_8 else Cp1252)
    }
}

/** A variable's value type. */
enum class VarType(val bytes: Int) {
    Char(1), Bool(1), Int(4), BitField(4), Float(4), Double(8);

    companion object {
        fun of(code: kotlin.Int): VarType = entries.getOrNull(code) ?: throw IrsdkFormatException("unknown variable type $code")
    }
}

/** One telemetry variable: where it sits in a row and what it means. */
data class VarHeader(
    val name: String,
    val type: VarType,
    /** Byte offset in a row. */
    val offset: Int,
    /** Values per row; more than 1 for arrays such as CarIdxLapDistPct. */
    val count: Int,
    val countAsTime: Boolean,
    val desc: String,
    val unit: String,
)

/** One variable buffer: the tick it holds and where it starts. */
data class VarBuf(val tickCount: Int, val bufOffset: Int)

/** The irsdk header. */
data class IrsdkHeader(
    val version: Int,
    val status: Int,
    val tickRate: Int,
    val sessionInfoUpdate: Int,
    val sessionInfoLen: Int,
    val sessionInfoOffset: Int,
    val numVars: Int,
    val varHeaderOffset: Int,
    val numBuf: Int,
    val bufLen: Int,
    val varBufs: List<VarBuf>,
) {
    val connected: Boolean get() = status and Irsdk.StatusConnected != 0

    /** The buffer with the newest data (live memory rotates through [numBuf] buffers). */
    val latest: VarBuf get() = varBufs.maxBy { it.tickCount }

    /** Bytes from the start that hold everything this header points at. */
    fun extent(): Long = maxOf(
        Irsdk.HeaderBytes.toLong(),
        varHeaderOffset.toLong() + numVars.toLong() * Irsdk.VarHeaderBytes,
        sessionInfoOffset.toLong() + sessionInfoLen,
        varBufs.maxOfOrNull { it.bufOffset.toLong() + bufLen } ?: 0L,
    )

    companion object {
        /** Reads the header at the start of [buf] and checks it is plausible. */
        fun read(buf: ByteBuffer): IrsdkHeader {
            val b = buf.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
            if (b.limit() < Irsdk.HeaderBytes) throw IrsdkFormatException("too short for an irsdk header")
            val numBuf = b.getInt(32)
            if (numBuf !in 1..Irsdk.MaxBufs) throw IrsdkFormatException("bad buffer count $numBuf")
            val header = IrsdkHeader(
                version = b.getInt(0),
                status = b.getInt(4),
                tickRate = b.getInt(8),
                sessionInfoUpdate = b.getInt(12),
                sessionInfoLen = b.getInt(16),
                sessionInfoOffset = b.getInt(20),
                numVars = b.getInt(24),
                varHeaderOffset = b.getInt(28),
                numBuf = numBuf,
                bufLen = b.getInt(36),
                varBufs = (0 until numBuf).map {
                    val at = Irsdk.VarBufOffset + it * Irsdk.VarBufBytes
                    VarBuf(b.getInt(at), b.getInt(at + 4))
                },
            )
            header.check()
            return header
        }
    }

    private fun check() {
        fun bad(what: String): Nothing = throw IrsdkFormatException(what)
        if (numVars !in 0..MaxVars) bad("bad variable count $numVars")
        if (bufLen !in 0..MaxBufLen) bad("bad buffer length $bufLen")
        if (varHeaderOffset < 0 || sessionInfoOffset < 0 || sessionInfoLen < 0) bad("negative offset")
        if (varBufs.any { it.bufOffset < 0 }) bad("negative buffer offset")
    }
}

private const val MaxVars = 10_000
private const val MaxBufLen = 16 shl 20

/** The disk sub-header of an .ibt file. */
data class DiskSubHeader(
    /** Session start, Unix seconds. */
    val sessionStartDate: Long,
    /** Session time (s) of the first and last row. */
    val sessionStartTime: Double,
    val sessionEndTime: Double,
    val sessionLapCount: Int,
    val sessionRecordCount: Int,
) {
    companion object {
        fun read(buf: ByteBuffer): DiskSubHeader {
            val b = buf.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val at = Irsdk.DiskSubHeaderOffset
            if (b.limit() < at + Irsdk.DiskSubHeaderBytes) throw IrsdkFormatException("too short for an .ibt file")
            return DiskSubHeader(b.getLong(at), b.getDouble(at + 8), b.getDouble(at + 16), b.getInt(at + 24), b.getInt(at + 28))
        }
    }
}

/** Data that does not follow the irsdk layout. */
class IrsdkFormatException(message: String) : Exception(message)
