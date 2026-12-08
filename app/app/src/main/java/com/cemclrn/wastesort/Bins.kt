package com.cemclrn.wastesort

import android.graphics.Color

/** One RA 9003 bin: display name and color. */
data class Bin(val name: String, val color: Int)

/**
 * Lookup table from model label to RA 9003 bin.
 * This is a plain table, not a second model (see CLAUDE.md).
 */
object Bins {
    private val BIODEGRADABLE = Bin("Biodegradable", Color.parseColor("#2E7D32"))
    private val RECYCLABLE = Bin("Recyclable", Color.parseColor("#1565C0"))
    private val RESIDUAL = Bin("Residual", Color.parseColor("#424242"))
    private val SPECIAL = Bin("Special / Hazardous", Color.parseColor("#C62828"))
    val UNKNOWN = Bin("Not sure", Color.parseColor("#9E9E9E"))

    private val MAP = mapOf(
        "biological" to BIODEGRADABLE,
        "paper" to RECYCLABLE,
        "cardboard" to RECYCLABLE,
        "plastic" to RECYCLABLE,
        "glass" to RECYCLABLE,
        "metal" to RECYCLABLE,
        "trash" to RESIDUAL,
        "battery" to SPECIAL,
    )

    fun forLabel(label: String): Bin = MAP[label] ?: UNKNOWN
}
