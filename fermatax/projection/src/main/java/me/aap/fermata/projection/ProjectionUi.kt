package me.aap.fermata.projection

import android.content.Context
import android.view.Display
import android.view.KeyEvent
import android.view.View

/**
 * The app's own car screen on the projection's virtual display (instead of the test pattern).
 *
 * The display is private and untrusted, so Android does not let an ordinary app start activities
 * there; the UI is hosted in a window of the app (e.g. a Presentation) instead.
 *
 * The app names its implementation in the ProjectionService manifest entry:
 * `<meta-data android:name="me.aap.fermata.projection.UI" android:value="<class>"/>`; the class
 * needs a public no-argument constructor. One instance per projection; main thread only.
 */
interface ProjectionUi {
    /**
     * Shows the UI on [display]. [onExit] runs when the UI closed itself (the user left it);
     * the projection then shows its own screen.
     */
    fun start(context: Context, display: Display, info: ProjectionInfo, onExit: Runnable)

    /** The window root that gets the car's touches and keys, while the UI is shown. */
    fun decorView(): View?

    /** The projection ended: close the UI. */
    fun stop()

    /**
     * The link to the car is changing (cable and Wi-Fi) or dropped, and the UI is kept for the next one: until
     * [onLinkBack] nobody sees or hears it, so what plays is paused. [stop] follows when no car comes back.
     */
    fun onLinkLost() = Unit

    /** After [onLinkLost]: the same car shows the UI again, over a new session; [info] is that session's. */
    fun onLinkBack(info: ProjectionInfo) = Unit

    /**
     * A car key (main thread), before the window gets it: true when the UI handled it. Long presses
     * carry [KeyEvent.FLAG_LONG_PRESS]. Not handled keys go to [decorView]'s dispatchKeyEvent.
     */
    fun onCarKey(event: KeyEvent): Boolean = false

    /** The car's rotary controller turned [steps] notches (positive: clockwise); true when handled. */
    fun onCarRotary(steps: Int): Boolean = false
}
