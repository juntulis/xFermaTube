package me.aap.fermata.projection

import android.content.Context

/**
 * The car's own GPS (its roof antenna, dead reckoning in tunnels), as Android Auto takes it from the
 * head unit. Asked from the car only while the user's setting is on; the session hands every position
 * to [sink] and keeps none. A position is never logged: only that one came, and how accurate it was.
 */
object ProjectionLocation {
    fun interface Sink {
        /** Reader thread. Missing values are NaN. Degrees, metres, metres a second. */
        fun onFix(latitude: Double, longitude: Double, accuracyM: Float, altitudeM: Double, speedMs: Float, bearingDeg: Float)
    }

    private const val PREFS = "xf_car_gps"
    private const val KEY_ON = "on"

    /** Set by the app while it can pass the car's positions on to the phone. */
    @Volatile @JvmField var sink: Sink? = null

    /** The connected car offers its position (false without a session). */
    @Volatile @JvmField var offered = false

    @JvmStatic fun wanted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)

    @JvmStatic fun setWanted(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
    }
}
