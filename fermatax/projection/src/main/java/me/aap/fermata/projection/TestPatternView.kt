package me.aap.fermata.projection

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * The first thing the car shows in Projection mode (P1 desk test): colour bars, a frame grid, the
 * stream's size, a running clock (so the encoder always has fresh frames and a frozen picture is
 * obvious) and a dot under every finger (to check the touch mapping).
 */
@SuppressLint("ViewConstructor")
class TestPatternView(context: Context, private val info: ProjectionInfo) : View(context) {
    private val bars = intArrayOf(Color.WHITE, Color.YELLOW, Color.CYAN, Color.GREEN, Color.MAGENTA, Color.RED, Color.BLUE)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val touches = HashMap<Int, Pair<Float, Float>>()
    private val start = SystemClock.elapsedRealtime()
    private var taps = 0

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(Color.rgb(16, 16, 24))

        // Colour bars over the top third.
        val bw = w / bars.size
        paint.style = Paint.Style.FILL
        for (i in bars.indices) {
            paint.color = bars[i]
            canvas.drawRect(i * bw, 0f, (i + 1) * bw, h / 3, paint)
        }

        // A 10% grid and the outline of the area we got (to see the car's margins).
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = Color.DKGRAY
        for (i in 1 until 10) {
            canvas.drawLine(w * i / 10, h / 3, w * i / 10, h, paint)
            canvas.drawLine(0f, h * i / 10, w, h * i / 10, paint)
        }
        paint.strokeWidth = 4f
        paint.color = Color.GREEN
        canvas.drawRect(2f, 2f, w - 2f, h - 2f, paint)

        // Text.
        val t = (SystemClock.elapsedRealtime() - start) / 100
        text.textSize = h / 16
        var y = h / 3 + text.textSize * 1.5f
        fun line(s: String) { canvas.drawText(s, w / 20, y, text); y += text.textSize * 1.3f }
        line("xFermaTube Projection")
        line("${info.headUnitName.ifBlank { "Head unit" }}: ${info.width}x${info.height}@${info.fps} ${info.densityDpi}dpi")
        line("view ${width}x$height, display #${info.displayId}${info.layout.describe()}")
        line("time ${t / 10}.${t % 10} s, taps $taps")

        // Touch dots.
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(200, 255, 80, 80)
        for ((x, yy) in touches.values) canvas.drawCircle(x, yy, h / 20, paint)

        postInvalidateDelayed(100)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE -> {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) taps++
                touches.clear()
                for (i in 0 until e.pointerCount) touches[e.getPointerId(i)] = e.getX(i) to e.getY(i)
            }
            MotionEvent.ACTION_POINTER_UP -> touches.remove(e.getPointerId(e.actionIndex))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touches.clear()
        }
        invalidate()
        return true
    }
}
