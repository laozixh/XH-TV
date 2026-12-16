package com.acplus.tv.owner

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.acplus.tv.R

/**
 * Flat switch that mirrors the TV protection screen: a 42x24dp pill with a 20dp knob.
 *
 * The surrounding row owns the click and the accessibility text, so this view is decorative:
 * it never takes focus or touches, and only redraws when the checked or enabled state changes.
 */
class UninstallSwitchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val trackOn = ContextCompat.getColor(context, R.color.up_switch_track_on)
    private val trackOff = ContextCompat.getColor(context, R.color.up_switch_track_off)
    private val knobColor = ContextCompat.getColor(context, R.color.up_switch_knob)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var isChecked: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        isClickable = false
        isFocusable = false
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val trackHeight = 24f * density
        val trackTop = (height - trackHeight) / 2f
        val radius = trackHeight / 2f
        val inset = 2f * density
        val knobRadius = radius - inset
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val knobX = if (isChecked != rtl) width - inset - knobRadius else inset + knobRadius

        paint.alpha = if (isEnabled) 255 else 102
        paint.color = if (isChecked) trackOn else trackOff
        canvas.drawRoundRect(0f, trackTop, width.toFloat(), trackTop + trackHeight, radius, radius, paint)
        paint.color = knobColor
        canvas.drawCircle(knobX, trackTop + radius, knobRadius, paint)
    }
}