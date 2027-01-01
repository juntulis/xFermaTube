package me.aap.fermata.projection.video

import me.aap.fermata.projection.ProjectionLayout

/**
 * A car screen without a car: the link it was shown over is gone and another one is on its way (the cable
 * plugged in during a Wi-Fi session, pulled again, a dropped Wi-Fi). The next session of the same car goes on
 * with it, so the app's screen, its pages and the phone apps on it stay as they were.
 */
class KeptScreen(val display: ProjectionDisplay, private val headUnit: String, private val layout: ProjectionLayout) {

    /** Why the car of the next session can't go on with this screen, for the log; null when it can. */
    fun mismatch(headUnit: String, width: Int, height: Int, densityDpi: Int, layout: ProjectionLayout): String? = mismatch(
        this.headUnit == headUnit, display.width, display.height, display.densityDpi, this.layout,
        width, height, densityDpi, layout)

    internal companion object {
        /** The frame rate is not compared: it is the encoder's, the screen has none. */
        fun mismatch(
            sameCar: Boolean, width: Int, height: Int, densityDpi: Int, layout: ProjectionLayout,
            newWidth: Int, newHeight: Int, newDensityDpi: Int, newLayout: ProjectionLayout,
        ): String? = when {
            !sameCar -> "another car"
            width != newWidth || height != newHeight -> "${width}x$height, now ${newWidth}x$newHeight"
            densityDpi != newDensityDpi -> "$densityDpi dpi, now $newDensityDpi"
            layout != newLayout -> "other margins"
            else -> null
        }
    }
}
