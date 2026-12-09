// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** Niro's colours: graphite, and the red of its full stop as the one accent. */
object Brand {
    const val BRICK = 0xFFE8472B.toInt()
    const val BRICK_DEEP = 0xFFB5341D.toInt()
    const val SKY = 0xFF1F1F23.toInt()
}

/**
 * The Niro wallpaper: a graphite sky with a brick horizon (a large disc rising from the bottom,
 * with a darker rim). Flat colours, no gradient; the same picture as the website and the Mac's.
 */
class WallpaperDrawable : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val radius = maxOf(w, h) * 1.2f
        val rim = maxOf(w, h) * 0.05f
        val cx = b.left + w * 0.68f
        val cy = b.top + h * 0.70f + radius // the horizon's top at 70% down
        canvas.drawColor(Brand.SKY)
        paint.color = Brand.BRICK_DEEP
        canvas.drawCircle(cx, cy, radius, paint)
        paint.color = Brand.BRICK
        canvas.drawCircle(cx, cy, radius - rim, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}
