package me.aap.fermata.projection

import android.content.Context

/**
 * The projection's own settings, kept here so that the service reads them without knowing the app
 * (the car's settings sheet writes them). They are read when a car connects.
 */
object ProjectionPrefs {
    private const val PREFS = "xf_projection"
    private const val FPS = "fps"
    const val FPS_60 = 60
    const val FPS_30 = 30

    private fun prefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The most frames a second the car screen is sent with, on a cable and on Wi-Fi: 60 (the default;
     * used when the car offers it) or 30 (less to encode and send, a cooler phone).
     */
    @JvmStatic
    fun fps(context: Context): Int = if (prefs(context).getInt(FPS, FPS_60) == FPS_30) FPS_30 else FPS_60

    @JvmStatic
    fun setFps(context: Context, fps: Int) {
        prefs(context).edit().putInt(FPS, if (fps == FPS_30) FPS_30 else FPS_60).apply()
    }
}
