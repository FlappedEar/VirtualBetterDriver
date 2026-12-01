package com.flappedear.vbd.iracing

import com.flappedear.vbd.iracing.Irsdk.fixedString
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The variables of a header, by name. */
class Variables(val all: List<VarHeader>, private val bufLen: Int) {
    private val byName = all.associateBy { it.name }

    operator fun get(name: String): VarHeader? = byName[name]

    operator fun contains(name: String): Boolean = name in byName

    init {
        for (v in all) {
            if (v.count < 1 || v.offset < 0 || v.offset.toLong() + v.count.toLong() * v.type.bytes > bufLen) {
                throw IrsdkFormatException("variable ${v.name} lies outside the row")
            }
        }
    }

    companion object {
        /** Reads the [header]'s variable headers from [buf]. */
        fun read(buf: ByteBuffer, header: IrsdkHeader): Variables {
            val b = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val end = header.varHeaderOffset.toLong() + header.numVars.toLong() * Irsdk.VarHeaderBytes
            if (end > b.limit()) throw IrsdkFormatException("variable headers run past the end")
            val vars = (0 until header.numVars).map { i ->
                val at = header.varHeaderOffset + i * Irsdk.VarHeaderBytes
                VarHeader(
                    name = b.fixedString(at + 16, Irsdk.NameBytes),
                    type = VarType.of(b.getInt(at)),
                    offset = b.getInt(at + 4),
                    count = b.getInt(at + 8),
                    countAsTime = b.get(at + 12) != 0.toByte(),
                    desc = b.fixedString(at + 16 + Irsdk.NameBytes, Irsdk.DescBytes),
                    unit = b.fixedString(at + 16 + Irsdk.NameBytes + Irsdk.DescBytes, Irsdk.UnitBytes),
                )
            }
            return Variables(vars, header.bufLen)
        }
    }
}

/** One row of telemetry: the values of every variable at one tick. */
class Row(private val buf: ByteBuffer, private val base: Int) {
    /** [v]'s value number [index] as a double; booleans are 0 or 1. */
    fun double(v: VarHeader, index: Int = 0): Double {
        require(index in 0 until v.count) { "index $index out of ${v.name}[${v.count}]" }
        val at = base + v.offset + index * v.type.bytes
        return when (v.type) {
            VarType.Char -> buf.get(at).toDouble()
            VarType.Bool -> if (buf.get(at) != 0.toByte()) 1.0 else 0.0
            VarType.Int -> buf.getInt(at).toDouble()
            VarType.BitField -> buf.getInt(at).toUInt().toDouble()
            VarType.Float -> buf.getFloat(at).toDouble()
            VarType.Double -> buf.getDouble(at)
        }
    }

    /** [v]'s first value, or NaN without the variable. */
    fun doubleOrNaN(v: VarHeader?): Double = if (v == null) Double.NaN else double(v)

    internal companion object {
        fun of(buf: ByteBuffer, base: Int) = Row(buf.duplicate().order(ByteOrder.LITTLE_ENDIAN), base)
    }
}
