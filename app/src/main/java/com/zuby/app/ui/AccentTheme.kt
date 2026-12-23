package com.zuby.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import com.zuby.app.data.AppSettings

/**
 * Accent color presets persisted in [AppSettings.accent] and applied across
 * main screen buttons, toggles, timeline dots, overlay, and Settings accents.
 */
object AccentTheme {
    data class Accent(
        val id: String,
        val label: String,
        val hex: String,
        val dimHex: String,
        val onAccentHex: String,
    ) {
        val color: Int get() = Color.parseColor(hex)
        val dim: Int get() = Color.parseColor(dimHex)
        val onAccent: Int get() = Color.parseColor(onAccentHex)
        val haloInner: Int get() = withAlpha(color, 0x1F)
        val haloOuter: Int get() = withAlpha(color, 0x12)
    }

    val presets: List<Accent> = listOf(
        Accent("lime", "Lime Green (Default)", "#B6F24A", "#1F3A12", "#0B0C1A"),
        Accent("cyan", "Cyan", "#22D3EE", "#0E3238", "#0B0C1A"),
        Accent("purple", "Purple", "#A855F7", "#2E1642", "#F8FAFC"),
        Accent("blue", "Blue", "#3B82F6", "#142747", "#F8FAFC"),
        Accent("red", "Red", "#EF4444", "#3F1515", "#F8FAFC"),
        Accent("amber", "Amber / Orange", "#F59E0B", "#3D280A", "#0B0C1A"),
    )

    fun byId(id: String?): Accent = presets.firstOrNull { it.id == id } ?: presets.first()

    fun current(context: Context): Accent = byId(AppSettings(context).accent)

    fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    fun oval(fill: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
    }

    fun rippleOval(fill: Int): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(Color.parseColor("#33000000")),
        oval(fill),
        null,
    )

    fun rippleRounded(context: Context, fill: Int, radiusDp: Int): RippleDrawable {
        val radius = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            radiusDp.toFloat(),
            context.resources.displayMetrics,
        )
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fill)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#33000000")),
            content,
            null,
        )
    }
}
