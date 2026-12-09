package me.aap.fermata.projection

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * The root of the car screen: black over the whole video frame, with [content] kept inside the
 * part the car really shows (the frame less its margins and the head unit's content insets).
 */
@SuppressLint("ViewConstructor")
class ProjectionFrame(context: Context, layout: ProjectionLayout, content: View) : FrameLayout(context) {
    init {
        setBackgroundColor(Color.BLACK)
        setPadding(layout.padLeft, layout.padTop, layout.padRight, layout.padBottom)
        addView(content, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
}
