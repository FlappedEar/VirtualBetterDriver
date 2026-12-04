package com.flappedear.vbd.app

import com.flappedear.betterdriver.feature.analysis.MapFrame
import com.flappedear.vbd.coach.LapStudy
import com.flappedear.vbd.coach.SessionReport
import com.flappedear.vbd.coach.SessionReports
import com.flappedear.vbd.coach.StudySector
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.awt.geom.Path2D
import javax.swing.JComponent

/** FBBD-527. The difference is for this segment, distinct from the cumulative delta on the chart. */
internal fun sectorResult(study: LapStudy, corner: StudySector): JComponent {
    val delta = corner.diff
    val caption = when {
        delta == null -> "Różnica czasu"
        delta > 0.0005 -> "Strata w zakręcie"
        delta < -0.0005 -> "Zysk w zakręcie"
        else -> "Równo w zakręcie"
    }
    val color = when {
        delta == null -> muted
        delta > 0.0005 -> coral
        delta < -0.0005 -> mint
        else -> ink
    }
    fun lap(caption: String, seconds: Double?, color: Color) = panel(BorderLayout(12, 0)).apply {
        add(label(caption, 12, color, true))
        add(digits(seconds?.let { plain(it) + " s" } ?: "—", 22), BorderLayout.EAST)
    }
    return panel(BorderLayout(14, 0)).apply {
        border = pad(12, 16)
        add(panel(BorderLayout()).apply {
            add(label(caption, 14, ink, true), BorderLayout.NORTH)
            add(digits(delta?.let { signed(it) + " s" } ?: "—", 46, color).apply {
                font = AppType.race(46)
                border = pad(0, 3)
            })
        })
        add(panel(GridLayout(2, 1, 0, 1)).apply {
            add(lap("Okr. ${study.mine.number}", corner.mine, mineColor))
            add(lap("Okr. ${study.reference.number} · wzorzec", corner.reference, referenceColor))
        }, BorderLayout.EAST)
    }
}

internal fun mapHeading(study: LapStudy?, corner: StudySector?): JComponent = panel(BorderLayout(12, 0)).apply {
    border = javax.swing.BorderFactory.createEmptyBorder(12, 18, 5, 16)
    val name = corner?.let { SessionReports.polishName(it.name) } ?: "Mapa toru"
    add(panel(BorderLayout()).apply {
        add(label(name, 37, printInk, true).apply { font = AppType.race(37); border = pad(0, 3) })
        val distance = when {
            corner != null -> "${corner.startMeters.toInt()}–${corner.endMeters.toInt()} m od startu"
            study != null -> "Długość okrążenia  ·  ${study.lengthMeters.toInt()} m"
            else -> null
        }
        distance?.let { add(label(it, 12, printMuted), BorderLayout.SOUTH) }
    })
    if (study != null && corner != null) add(CornerLocator(study, corner), BorderLayout.EAST)
}

internal fun cornerGoal(report: SessionReport, corner: StudySector): JComponent? {
    val name = SessionReports.polishName(corner.name)
    val target = report.next.firstOrNull { it.name == name }?.what
        ?: report.lessons?.corners?.firstOrNull { it.name == name }?.lesson?.removePrefix("$name: ")
        ?: return null
    return panel(BorderLayout(0, 4)).apply {
        border = javax.swing.BorderFactory.createCompoundBorder(
            javax.swing.BorderFactory.createMatteBorder(0, 3, 0, 0, signal), pad(4, 12))
        add(label("Cel na kolejny przejazd", 13, signal, true), BorderLayout.NORTH)
        add(text(target, 15, ink))
    }
}

/** The whole circuit remains visible as a locator while the main map zooms into the selected corner. */
private class CornerLocator(private val study: LapStudy, private val corner: StudySector) : JComponent() {
    init {
        preferredSize = Dimension(86, 62)
        toolTipText = "Położenie zakrętu na torze"
    }

    override fun paintComponent(graphics: Graphics) {
        if (study.outline.size < 2) return
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val f = MapFrame(study.outline.minOf { it.eastMeters }..study.outline.maxOf { it.eastMeters },
            study.outline.minOf { it.northMeters }..study.outline.maxOf { it.northMeters },
            width.toFloat(), height.toFloat(), 6f)
        val line = Path2D.Float()
        for ((i, p) in study.outline.withIndex()) {
            if (i == 0) line.moveTo(f.x(p.eastMeters), f.y(p.northMeters)) else line.lineTo(f.x(p.eastMeters), f.y(p.northMeters))
        }
        if (study.closed) line.closePath()
        g.color = Color(0x7F8A7C)
        g.stroke = BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(line)
        g.color = printInk
        g.stroke = BasicStroke(3.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (run in study.mine.line) {
            val part = Path2D.Float()
            var inside = false
            for (p in run) {
                val d = p.distanceMeters
                val here = if (corner.endMeters >= corner.startMeters) d in corner.startMeters..corner.endMeters
                    else d >= corner.startMeters || d <= corner.endMeters
                if (here) {
                    if (inside) part.lineTo(f.x(p.eastMeters), f.y(p.northMeters)) else part.moveTo(f.x(p.eastMeters), f.y(p.northMeters))
                }
                inside = here
            }
            g.draw(part)
        }
        g.dispose()
    }
}
