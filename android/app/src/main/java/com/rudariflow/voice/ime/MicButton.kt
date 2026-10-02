package com.rudariflow.voice.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.rudariflow.voice.R
import kotlin.math.min

/**
 * The big round button: idle (accent, mic), listening (red, stop square, a
 * ring that follows the input level), transcribing (dimmed, spinning arc),
 * error (like idle, tap retries).
 */
class MicButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val accent = context.getColor(R.color.rf_accent)
    private val red = context.getColor(R.color.rf_red)
    private val dim = context.getColor(R.color.rf_surface_active)
    private val ringColor = context.getColor(R.color.rf_red_ring)
    private val spinnerColor = context.getColor(R.color.rf_accent)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = spinnerColor
    }
    private val arcBounds = RectF()

    private val micIcon: Drawable = context.getDrawable(R.drawable.ic_mic)!!.mutate()
    private val stopIcon: Drawable = context.getDrawable(R.drawable.ic_stop)!!.mutate()

    var state: PanelState = PanelState.IDLE
        set(value) {
            if (field == value) return
            field = value
            if (value != PanelState.LISTENING) {
                target = 0f
                shown = 0f
            }
            invalidate()
        }

    private var target = 0f
    private var shown = 0f

    /** Input level 0..1 while listening. */
    fun setLevel(level: Float) {
        target = level.coerceIn(0f, 1f)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(width, height) / 2f
        // The button itself leaves room for the ring around it.
        val r = maxR * 0.72f
        val enabled = isEnabled

        if (state == PanelState.LISTENING) {
            // Quick rise, slower fall, like a VU meter.
            shown += (target - shown) * (if (target > shown) 0.5f else 0.15f)
            ring.color = ringColor
            canvas.drawCircle(cx, cy, r + (maxR - r) * shown, ring)
            if (kotlin.math.abs(target - shown) > 0.005f) postInvalidateOnAnimation()
        }

        fill.color = when {
            !enabled -> dim
            state == PanelState.LISTENING -> red
            state == PanelState.TRANSCRIBING -> dim
            else -> accent
        }
        canvas.drawCircle(cx, cy, r, fill)

        if (state == PanelState.TRANSCRIBING) {
            arc.strokeWidth = maxR * 0.06f
            val ar = r + (maxR - r) * 0.45f
            arcBounds.set(cx - ar, cy - ar, cx + ar, cy + ar)
            val angle = (SystemClock.uptimeMillis() % 1200L) / 1200f * 360f
            canvas.drawArc(arcBounds, angle, 100f, false, arc)
            postInvalidateOnAnimation()
        }

        val icon = if (state == PanelState.LISTENING) stopIcon else micIcon
        val half = (r * 0.42f).toInt()
        icon.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        icon.alpha = if (!enabled || state == PanelState.TRANSCRIBING) 110 else 255
        icon.draw(canvas)
    }
}
