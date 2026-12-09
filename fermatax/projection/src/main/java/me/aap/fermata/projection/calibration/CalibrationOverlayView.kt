// Based on AARE (GPL-3), app/src/main/java/net/prototux/aare/ui/car/CalibrationOverlay.kt;
// xFermata: a plain Android View instead of Compose, and the texts are drawn here (no phone card).
package me.aap.fermata.projection.calibration

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import me.aap.fermata.projection.ProjectionLayout
import kotlin.math.max
import kotlin.math.min

/**
 * The touch calibration on the car screen, over the whole video frame (margins included). Nothing
 * here is touchable on purpose: the car's taps go to the [CalibrationController] as raw values,
 * this only shows where to tap. Sizes are in dp of the car display (the view's context is its).
 */
@SuppressLint("ViewConstructor")
class CalibrationOverlayView(context: Context, private val layout: ProjectionLayout) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val note = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = NOTE }

    var state: CalState = CalState.Idle
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    init {
        // The car screen draws its own colours: force dark would recolour them.
        if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(BACKGROUND)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        // The part of the frame the car shows, in view pixels.
        val left = layout.marginLeft * w / layout.width
        val top = layout.marginTop * h / layout.height
        val right = w - layout.marginRight * w / layout.width
        val bottom = h - layout.marginBottom * h / layout.height
        val short = min(right - left, bottom - top)
        val radius = (28 * dp).coerceIn(short * 0.04f, short * 0.07f)
        title.textSize = (30 * dp).coerceIn(short * 0.045f, short * 0.08f)
        body.textSize = title.textSize * 0.82f
        note.textSize = title.textSize * 0.7f
        val textWidth = ((right - left) * 0.6f).toInt().coerceAtLeast(1)
        val cx = (left + right) / 2
        val cy = (top + bottom) / 2

        when (val s = state) {
            is CalState.Target -> {
                target(canvas, (s.point.first * w).toFloat(), (s.point.second * h).toFloat(), radius, MARK)
                val lines = listOf(
                    text("Touch calibration: target ${s.index + 1} of 4", title, textWidth),
                    text(if (s.retry) "That tap did not match the others. Tap the centre of the target again."
                        else "Tap the centre of the target.", body, textWidth),
                    text(closing(s.secondsLeft), note, textWidth),
                )
                block(canvas, lines, cx, cy - blockHeight(lines) / 2)
            }
            is CalState.Verify -> {
                val tx = (s.point.first * w).toFloat()
                val ty = (s.point.second * h).toFloat()
                target(canvas, tx, ty, radius, OK)
                val lines = listOf(
                    text("Touch calibration: check", title, textWidth),
                    text("Tap the centre of the green target. The calibration is saved only if the tap lands on it.", body, textWidth),
                    text(closing(s.secondsLeft), note, textWidth),
                )
                // Above the centre target, not on it; below when there is no room above.
                val gap = radius * 2.2f + 16 * dp
                val above = ty - gap - blockHeight(lines)
                block(canvas, lines, cx, if (above >= top + 8 * dp) above else ty + gap)
            }
            is CalState.Result -> {
                val saved = s.outcome == CalState.Outcome.SAVED
                val lines = listOf(
                    text(if (saved) "Touch calibration saved" else "Touch calibration not saved", title, textWidth),
                    text(when (s.outcome) {
                        CalState.Outcome.SAVED -> "Touches are mapped with it from now on."
                        CalState.Outcome.MISSED -> "The check tap missed the target. The previous touch mapping is kept."
                        CalState.Outcome.TIMEOUT -> "No tap in time. The previous touch mapping is kept."
                        CalState.Outcome.NO_SPREAD -> "The car does not report where the screen is touched."
                        else -> "The previous touch mapping is kept."
                    }, body, textWidth),
                )
                block(canvas, lines, cx, cy - blockHeight(lines) / 2)
            }
            CalState.Idle -> Unit
        }
    }

    private fun closing(seconds: Int) = "Closes without saving in $seconds s"

    private fun text(s: String, p: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(s, 0, s.length, p, width).setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.15f).build()

    private fun blockHeight(lines: List<StaticLayout>) = lines.sumOf { it.height } + (lines.size - 1) * (8 * dp)

    /** [lines] under each other, centred on [cx], from [top] down. */
    private fun block(canvas: Canvas, lines: List<StaticLayout>, cx: Float, top: Float) {
        var y = max(top, 0f)
        for (l in lines) {
            canvas.save()
            canvas.translate(cx - l.width / 2f, y)
            l.draw(canvas)
            canvas.restore()
            y += l.height + 8 * dp
        }
    }

    /** A filled disc in a ring, with a crosshair through its centre: tap the cross. */
    private fun target(c: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        c.drawCircle(x, y, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        paint.strokeWidth = max(radius * 0.08f, 2f)
        c.drawCircle(x, y, radius * 1.6f, paint)
        val arm = radius * 2.2f
        c.drawLine(x - arm, y, x - radius * 1.1f, y, paint)
        c.drawLine(x + radius * 1.1f, y, x + arm, y, paint)
        c.drawLine(x, y - arm, x, y - radius * 1.1f, paint)
        c.drawLine(x, y + radius * 1.1f, x, y + arm, paint)
        // The exact point, dark on the disc.
        paint.color = Color.BLACK
        c.drawLine(x - radius * 0.55f, y, x + radius * 0.55f, y, paint)
        c.drawLine(x, y - radius * 0.55f, x, y + radius * 0.55f, paint)
    }

    private companion object {
        val BACKGROUND = Color.rgb(8, 10, 16)
        val MARK = Color.rgb(0xFF, 0xC1, 0x07)
        val OK = Color.rgb(0x4C, 0xAF, 0x50)
        val NOTE = Color.rgb(0x9A, 0xA4, 0xB2)
    }
}
