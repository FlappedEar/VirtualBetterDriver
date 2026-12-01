package com.flappedear.vbd.iracing

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Writes a synthetic .ibt file in the irsdk layout, for tests until real recordings are in the repo. */
class IbtBuilder(private val sessionInfo: String, private val tickRate: Int = 60) {
    private class Var(val name: String, val type: VarType, val count: Int, val unit: String, var offset: Int = 0)

    private val vars = mutableListOf<Var>()
    private val rows = mutableListOf<Map<String, Double>>()
    var startDate: Long = 1_764_582_000L
    var startTime: Double = 100.0

    fun variable(name: String, type: VarType, unit: String = "", count: Int = 1) = apply { vars += Var(name, type, count, unit) }

    fun row(values: Map<String, Double>) = apply { rows += values }

    fun build(cutRows: Int = 0): ByteArray {
        var off = 0
        for (v in vars) {
            v.offset = off
            off += v.type.bytes * v.count
        }
        val bufLen = off
        val varHeaderOffset = Irsdk.HeaderBytes + Irsdk.DiskSubHeaderBytes
        val info = sessionInfo.toByteArray(Charsets.UTF_8) + ByteArray(3)
        val infoOffset = varHeaderOffset + vars.size * Irsdk.VarHeaderBytes
        val dataOffset = infoOffset + info.size
        val total = dataOffset + bufLen * (rows.size - cutRows)
        val b = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 2).putInt(4, 1).putInt(8, tickRate).putInt(12, 0).putInt(16, info.size).putInt(20, infoOffset)
            .putInt(24, vars.size).putInt(28, varHeaderOffset).putInt(32, 1).putInt(36, bufLen)
            .putInt(Irsdk.VarBufOffset, rows.size).putInt(Irsdk.VarBufOffset + 4, dataOffset)
        b.putLong(112, startDate).putDouble(120, startTime).putDouble(128, startTime + rows.size.toDouble() / tickRate)
            .putInt(136, 1).putInt(140, rows.size)
        vars.forEachIndexed { i, v ->
            val at = varHeaderOffset + i * Irsdk.VarHeaderBytes
            b.putInt(at, v.type.ordinal).putInt(at + 4, v.offset).putInt(at + 8, v.count)
            put(b, at + 16, v.name)
            put(b, at + 48, "${v.name} for tests")
            put(b, at + 112, v.unit)
        }
        b.position(infoOffset)
        b.put(info)
        rows.take(rows.size - cutRows).forEachIndexed { r, values ->
            val base = dataOffset + r * bufLen
            for (v in vars) {
                val x = values[v.name] ?: 0.0
                val at = base + v.offset
                when (v.type) {
                    VarType.Char -> b.put(at, x.toInt().toByte())
                    VarType.Bool -> b.put(at, if (x != 0.0) 1 else 0)
                    VarType.Int, VarType.BitField -> b.putInt(at, x.toInt())
                    VarType.Float -> b.putFloat(at, x.toFloat())
                    VarType.Double -> b.putDouble(at, x)
                }
            }
        }
        return b.array()
    }

    private fun put(b: ByteBuffer, at: Int, s: String) {
        s.toByteArray(Charsets.ISO_8859_1).forEachIndexed { i, c -> b.put(at + i, c) }
    }
}
