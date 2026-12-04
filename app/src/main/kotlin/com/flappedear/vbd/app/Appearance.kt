package com.flappedear.vbd.app

import com.formdev.flatlaf.FlatDarkLaf
import java.awt.Color
import java.awt.Font
import javax.swing.UIManager
import javax.swing.plaf.FontUIResource

internal object AppType {
    private fun face(resource: String): Font =
        requireNotNull(javaClass.getResourceAsStream("/fonts/$resource.ttf")).use { Font.createFont(Font.TRUETYPE_FONT, it) }

    private val regular = face("inter_regular")
    private val semibold = face("inter_semibold")
    private val display = face("saira_semi_condensed_bold")

    fun body(size: Int, bold: Boolean = false): Font = (if (bold) semibold else regular).deriveFont(size.toFloat())
    fun heading(size: Int): Font = display.deriveFont(size.toFloat())
    private val italicDisplay = display.deriveFont(java.awt.geom.AffineTransform.getShearInstance(-0.15, 0.0))
    fun race(size: Int): Font = italicDisplay.deriveFont(size.toFloat())
    fun figure(size: Int): Font = heading(size)
}

internal fun configureAppearance() {
    FlatDarkLaf.setup()
    UIManager.put("defaultFont", FontUIResource(AppType.body(14)))
    UIManager.put("Component.accentColor", amber)
    UIManager.put("Component.focusColor", mint)
    UIManager.put("Component.arc", 10)
    UIManager.put("Button.arc", 10)
    UIManager.put("TextComponent.arc", 8)
    UIManager.put("Panel.background", Color(0x12171D))
    UIManager.put("Button.background", Color(0x28313A))
    UIManager.put("ComboBox.background", Color(0x242D35))
    UIManager.put("Table.background", Color(0x1C232B))
    UIManager.put("Table.alternateRowColor", Color(0x202830))
    UIManager.put("Table.selectionBackground", Color(0x374C53))
    UIManager.put("ToggleButton.selectedBackground", Color(0x35322D))
    UIManager.put("ScrollBar.width", 10)
}
