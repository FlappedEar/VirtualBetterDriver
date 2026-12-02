package com.flappedear.vbd.app

import com.flappedear.vbd.coach.imagery.MapKeyStore
import java.awt.Color
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.Box
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JPasswordField

/**
 * The driver's MapTiler key for satellite images of sim tracks (FBBD-529), typed in here and nowhere
 * else, kept only on this PC, encrypted for this Windows user ([MapKeyStore]); the field never shows
 * it again. With a key, each layout's map has its edges read from the images from the next drive on.
 */
internal class MapKeyPanel(private val store: MapKeyStore, private val muted: Color, private val good: Color) :
    JPanel(GridBagLayout()) {
    private val key = JPasswordField(28)
    private val status = JLabel(" ").apply { foreground = muted }

    init {
        isOpaque = false
        val c = GridBagConstraints().apply {
            insets = Insets(6, 0, 6, 16)
            anchor = GridBagConstraints.WEST
        }
        add(label("Klucz MapTiler"), c.apply { gridx = 0; gridy = 0 })
        add(key, c.apply { gridx = 1; weightx = 1.0; fill = GridBagConstraints.HORIZONTAL })
        val save = JButton("Zapisz").apply { addActionListener { save() } }
        val forget = JButton("Usuń").apply { addActionListener { forget() } }
        add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false
            add(save)
            add(Box.createHorizontalStrut(8))
            add(forget)
        }, c.apply { gridx = 1; gridy = 1; weightx = 0.0; fill = GridBagConstraints.NONE; insets = Insets(12, 0, 0, 0) })
        add(status, c.apply { gridy = 2; insets = Insets(6, 0, 0, 0) })
        add(label(
            "<html>Zdjęcia satelitarne toru: krawędzie z nich, gdy okrążenia do nich pasują.<br>" +
                "Klucz z cloud.maptiler.com (Account, API keys); zapisany zaszyfrowany dla tego użytkownika Windows.</html>",
        ), c.apply { gridy = 3 })
        showKept()
        if (!store.available) {
            listOf(key, save, forget).forEach { it.isEnabled = false }
            say("Zapis klucza działa tylko w Windows.", muted)
        }
    }

    private fun label(text: String) = JLabel(text).apply {
        foreground = muted
        font = font.deriveFont(Font.PLAIN, 13f)
    }

    private fun showKept() {
        key.text = ""
        val kept = store.load() != null
        key.toolTipText = if (kept) "Zapisany; wpisz, żeby zmienić" else null
        say(if (kept) "Klucz zapisany. Krawędzie ze zdjęć od następnej jazdy." else "Brak klucza: krawędzie z przejechanych okrążeń.", muted)
    }

    private fun save() {
        val typed = String(key.password).trim()
        if (typed.isEmpty()) return say("Wpisz klucz.", muted)
        runCatching { store.save(typed) }
            .onSuccess { showKept(); say("Zapisano. Krawędzie ze zdjęć od następnej jazdy.", good) }
            .onFailure { say("Nie zapisano: ${it.message}", muted) }
    }

    private fun forget() {
        store.delete()
        showKept()
    }

    private fun say(text: String, color: Color) {
        status.text = text
        status.foreground = color
    }
}
