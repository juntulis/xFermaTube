// Based on AARE (GPL-3), app/src/main/java/net/prototux/aare/video/ProjectionDisplay.kt;
// xFermata: plain Android Views instead of Compose, and the app's own car UI on the display.
package me.aap.fermata.projection.video

import android.app.Presentation
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import me.aap.fermata.projection.ProjLog as Log
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import me.aap.fermata.projection.ProjectionInfo
import me.aap.fermata.projection.ProjectionUi

/**
 * The car screen, rendered on the phone.
 *
 * A private virtual display (no MediaProjection needed: it only shows our own windows) draws into
 * the encoder's input surface. The app's [ui] is shown there (the real car UI); without one, or
 * after it closed itself, a [Presentation] hosts the view made by [content] (the test pattern).
 * Touches from the head unit are dispatched straight into that window.
 *
 * An overlay ([showOverlay]: the touch calibration) is a second window on the display, above both.
 */
class ProjectionDisplay(
    private val context: Context,
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    surface: Surface,
    private var ui: ProjectionUi?,
    /** The video's frame rate, for the log: the display itself asks for no rate (see init). */
    fps: Int = 0,
    private val content: (Context) -> View,
) {
    private val main = Handler(Looper.getMainLooper())
    private val display: VirtualDisplay
    private var presentation: CarPresentation? = null
    private var released = false
    /** What is shown above the car UI, while it is; main thread, like the windows below. */
    private var overlayContent: ((Context) -> View)? = null
    private var overlayWindow: OverlayPresentation? = null
    /** The overlay inside the car window, when it got no window of its own. */
    private var overlayView: View? = null

    init {
        val dm = context.getSystemService(DisplayManager::class.java)
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        // No refresh rate of its own (2026-12-11), as on Android 13 and older and as a plain projection has it.
        // A display that asks for a rate (Android 14+) is drawn by the system only on those of its frames that
        // fit the rate, and what misses such a frame is never shown. With the phone screen on the app's frame
        // clock is in step with them. With it off the app gets a made-up clock that is not: about half of the
        // frames were lost (car log 2026-12-11, phone locked: the page drew 29 frames a second, the encoder
        // got 14 to 16; with another app drawing all the time beside it, exactly 30.0).
        // Known from before the rate was asked: the picture then follows the phone's clock (29 fps with the
        // screen on, about 20 with it off was measured once); not measured again since.
        // Station experiments: `adb shell setprop debug.xf.vdhz 30` before the session asks for that rate
        // again; "" gives this default back.
        val askHz = debugProp("debug.xf.vdhz").toIntOrNull() ?: 0
        display = if (Build.VERSION.SDK_INT >= 34 && askHz > 0) {
            dm.createVirtualDisplay(
                VirtualDisplayConfig.Builder("xFermata car", width, height, densityDpi)
                    .setSurface(surface).setFlags(flags).setRequestedRefreshRate(askHz.toFloat()).build(),
                null, null) ?: throw IllegalStateException("virtual display refused")
        } else {
            dm.createVirtualDisplay("xFermata car", width, height, densityDpi, surface, flags)
        }
        Log.i(TAG, "car display: " + (if (askHz > 0) "asked $askHz Hz" else "no rate asked") +
            ", video $fps fps, the display says ${display.display.refreshRate.toInt()} Hz")
    }

    /** The virtual display's id. */
    val displayId: Int get() = display.display.displayId

    /** Must be called on the main thread; [start] shows the app's UI on the display. */
    fun show(start: (ProjectionUi, Display, Runnable) -> Unit) {
        val u = ui
        if (u != null) {
            try {
                start(u, display.display, Runnable { main.post(::uiExited) })
                Log.i(TAG, "car UI on display #$displayId")
                return
            } catch (e: Throwable) {
                Log.e(TAG, "car UI failed on display #$displayId; showing the test pattern", e)
                runCatching { u.stop() }
                ui = null
            }
        }
        showPresentation()
    }

    private fun uiExited() {
        if (released || ui == null) return
        Log.i(TAG, "car UI closed itself")
        ui = null
        showPresentation()
        // The new window is above an overlay shown before it.
        overlayContent?.let { c ->
            removeOverlay()
            if (!addOverlay(c)) overlayContent = null
        }
    }

    private fun showPresentation() {
        if (presentation != null) return
        val p = CarPresentation(context, display.display, content)
        p.show()
        presentation = p
    }

    /** Takes the frames while no car does ([park]). */
    private var parking: ImageReader? = null

    /** The app's own car UI is on the display (not the test pattern). */
    val hasUi: Boolean get() = !released && ui != null

    /**
     * Main thread. The session's encoder is about to go, the screen stays for the next session ([goOn]). Its
     * frames go nowhere meanwhile, but to a surface: without one Android turns the display off and its windows
     * (and a phone app shown on them) stop. False when that can't be done: the screen is of no use then.
     */
    fun park(): Boolean {
        if (released) return false
        if (parking == null) {
            try {
                val r = if (Build.VERSION.SDK_INT >= 29) {
                    ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
                } else {
                    ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
                }
                r.setOnImageAvailableListener({ runCatching { it.acquireLatestImage()?.close() } }, main)
                parking = r
                display.surface = r.surface
            } catch (e: Exception) {
                Log.w(TAG, "the car screen can't wait for the next link", e)
                parking?.close()
                parking = null
                return false
            }
        }
        cancelTouch()
        hideOverlay()
        ui?.let { u -> runCatching { u.onLinkLost() }.onFailure { Log.w(TAG, "car UI: link lost", it) } }
        return true
    }

    /** Main thread. The next session's encoder takes the parked screen's frames. */
    fun goOn(surface: Surface) {
        display.surface = surface
        parking?.close()
        parking = null
        invalidate()
    }

    /** Main thread. After [goOn], once the car also hears the phone: the UI goes on where it stopped. */
    fun linkBack(info: ProjectionInfo) {
        if (released) return
        ui?.let { u -> runCatching { u.onLinkBack(info) }.onFailure { Log.w(TAG, "car UI: link back", it) } }
    }

    private fun target(): View? = ui?.decorView() ?: presentation?.window?.decorView

    /** Forces a redraw of the car window so a new buffer is produced for the encoder. */
    fun invalidate() {
        main.post {
            target()?.invalidate()
            // The car window is hidden under the overlay: its redraw alone may make no new frame.
            overlayWindow?.window?.decorView?.invalidate()
        }
    }

    /**
     * Shows the view made by [content] over the whole car screen, above the car UI; false when it
     * can't be shown. Main thread. The car's touches are dispatched by hand ([dispatchTouch]) and
     * the overlay gets none: whoever shows it decides where they go meanwhile.
     */
    fun showOverlay(content: (Context) -> View): Boolean {
        if (released) return false
        removeOverlay()
        overlayContent = content
        return addOverlay(content).also { if (!it) overlayContent = null }
    }

    /** Main thread. */
    fun hideOverlay() {
        overlayContent = null
        removeOverlay()
    }

    private fun addOverlay(content: (Context) -> View): Boolean {
        // A window of its own, added after the car UI's: the same window type, so it is above that
        // window and every surface in it (video, the split's other app). Like the car UI, it is a
        // Presentation: nothing else of ours is let onto a private display.
        val p = OverlayPresentation(context, display.display, content)
        try {
            p.show()
            overlayWindow = p
            return true
        } catch (e: Throwable) {
            Log.w(TAG, "no overlay window on display #$displayId; drawing it in the car window", e)
            runCatching { p.dismiss() }
        }
        // The last child of the car window's root is drawn over everything else in it.
        val root = target() as? ViewGroup ?: return false
        return try {
            val v = content(root.context)
            root.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            overlayView = v
            true
        } catch (e: Throwable) {
            Log.e(TAG, "can't show the overlay", e)
            false
        }
    }

    private fun removeOverlay() {
        overlayWindow?.let { runCatching { it.dismiss() } }
        overlayWindow = null
        overlayView?.let { v -> runCatching { (v.parent as? ViewGroup)?.removeView(v) } }
        overlayView = null
    }

    /** Ends a gesture the car UI may be in: its touches are about to go elsewhere (an overlay). */
    fun cancelTouch() {
        main.post {
            val now = SystemClock.uptimeMillis()
            val e = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            target()?.dispatchTouchEvent(e)
            e.recycle()
        }
    }

    fun dispatchTouch(event: MotionEvent) {
        main.post {
            target()?.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    /** A car key: the car UI first ([ProjectionUi.onCarKey]), then its window. */
    fun dispatchKey(event: KeyEvent) {
        main.post {
            if (released) return@post
            val u = ui
            if (u != null && runCatching { u.onCarKey(event) }.getOrElse {
                    Log.w(TAG, "car key failed", it); false
                }) return@post
            target()?.dispatchKeyEvent(event)
        }
    }

    /** The car's rotary controller: the car UI moves its focus; without a UI it is a D-pad step. */
    fun dispatchRotary(steps: Int) {
        if (steps == 0) return
        main.post {
            if (released) return@post
            val u = ui
            if (u != null && runCatching { u.onCarRotary(steps) }.getOrElse {
                    Log.w(TAG, "car rotary failed", it); false
                }) return@post
            val v = target() ?: return@post
            val code = if (steps > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
            val now = SystemClock.uptimeMillis()
            repeat(Math.abs(steps).coerceAtMost(8)) {
                v.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
                v.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
            }
        }
    }

    fun release() {
        main.post(::releaseNow)
    }

    /**
     * Main thread, at once: when another screen follows, this one's UI must have ended before the next one's
     * starts (what it turns off then would be the new one's).
     */
    fun releaseNow() {
        if (released) return
        released = true
        overlayContent = null
        removeOverlay()
        // Close the UI first, while its display still exists.
        ui?.let { u -> runCatching { u.stop() }.onFailure { Log.e(TAG, "car UI stop failed", it) } }
        ui = null
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
        display.release()
        parking?.close()
        parking = null
    }

    private class CarPresentation(
        outer: Context,
        display: Display,
        private val content: (Context) -> View,
    ) : Presentation(outer, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            val view = content(context)
            setContentView(view)
            // The car screen draws its own colours: the system's force dark recoloured them
            // (dark backgrounds came out white on the head unit).
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                window?.decorView?.isForceDarkAllowed = false
                view.isForceDarkAllowed = false
            }
        }

        // Never let Back dismiss the car screen: the session decides when it goes.
        @Deprecated("Deprecated in Java")
        override fun onBackPressed() = Unit
    }

    /** Drawn above the car window; takes no touches and no focus. */
    private class OverlayPresentation(
        outer: Context,
        display: Display,
        private val content: (Context) -> View,
    ) : Presentation(outer, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.apply {
                addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                // At once: an animation would only be more frames for the encoder.
                setWindowAnimations(0)
            }
            setCancelable(false)
            setContentView(content(context))
            if (android.os.Build.VERSION.SDK_INT >= 29) window?.decorView?.isForceDarkAllowed = false
        }

        @Deprecated("Deprecated in Java")
        override fun onBackPressed() = Unit
    }

    private companion object {
        const val TAG = "XfProjectionDisplay"
    }
}
