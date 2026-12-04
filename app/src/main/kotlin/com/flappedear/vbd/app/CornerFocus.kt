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

/** A segment comparison uses the selected laps. The session's coaching advice has its own caption. */
internal fun cornerFocus(study: LapStudy, corner: StudySector, report: SessionReport): JComponent {
    val name = SessionReports.polishName(corner.name)
    val feature = AnalysisSurface(true)
    val numbers = panel(GridLayout(1, 3, 14, 0))
    val delta = corner.diff
    fun metric(caption: String, value: String, color: Color) = panel(BorderLayout()).apply {
        add(label(caption, 12, muted), BorderLayout.NORTH)
        add(digits(value, 30, color))
    }
    numbers.add(metric("Okr. ${study.mine.number}", plain(corner.mine) + " s", mineColor))
    numbers.add(metric("Okr. ${study.reference.number} · wzorzec", plain(corner.reference) + " s", referenceColor))
    val result = when {
        delta == null -> "Różnica" to muted
        delta > 0.0005 -> "Strata" to coral
        delta < -0.0005 -> "Zysk" to mint
        else -> "Równo" to ink
    }
    numbers.add(metric(result.first, delta?.let { signed(it) + " s" } ?: "—", result.second))
    feature.add(panel(BorderLayout(12, 0)).apply {
        add(CornerLocator(study, corner), BorderLayout.WEST)
        add(panel(BorderLayout()).apply {
            add(label(name, 34, ink, true).apply { font = AppType.heading(34) })
            add(label("${corner.startMeters.toInt()}–${corner.endMeters.toInt()} m od startu", 12, muted), BorderLayout.SOUTH)
        })
        add(numbers, BorderLayout.EAST)
    })
    val target = report.next.firstOrNull { it.name == name }?.what
        ?: report.lessons?.corners?.firstOrNull { it.name == name }?.lesson?.removePrefix("$name: ")
    if (target != null) {
        feature.add(panel(BorderLayout(12, 0)).apply {
            border = javax.swing.BorderFactory.createCompoundBorder(
                javax.swing.BorderFactory.createMatteBorder(1, 0, 0, 0, rule), pad(8, 0))
            add(label("Cel na kolejny przejazd", 13, amber, true), BorderLayout.WEST)
            add(text(target, 14))
        }, BorderLayout.SOUTH)
    }
    return feature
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
        g.color = Color(0x78838A)
        g.stroke = BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(line)
        g.color = amber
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
