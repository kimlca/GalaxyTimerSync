package de.timersync.phone

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Shared look of the phone screens: dark cards, section titles and edge-to-edge setup. */
object PhoneUi {
    val BACKGROUND = Color.rgb(13, 19, 30)
    val SURFACE = Color.rgb(25, 34, 49)
    val MUTED = Color.rgb(157, 172, 193)
    val BRIGHT = Color.rgb(241, 246, 255)
    val ACCENT = Color.rgb(42, 190, 239)
    val GREEN = Color.rgb(83, 210, 151)
    val WARNING = Color.rgb(255, 183, 91)

    fun Activity.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    fun Activity.rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    fun Activity.matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(8) }

    fun Activity.sectionTitle(value: String) = TextView(this).apply {
        text = value
        textSize = 11f
        letterSpacing = 0.12f
        setTextColor(MUTED)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(20), 0, dp(8))
    }

    fun Activity.actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    fun Activity.card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = rounded(SURFACE, 18)
    }

    /** Screen header: small app name above a large title. */
    fun Activity.addHeader(root: LinearLayout, title: String) {
        root.addView(TextView(this).apply {
            text = "GALAXY TIMER SYNC"
            textSize = 12f
            letterSpacing = 0.18f
            setTextColor(ACCENT)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = title
            textSize = 30f
            setTextColor(BRIGHT)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(4), 0, dp(14))
        })
    }

    /**
     * Creates the vertical root of a screen, wraps it in a ScrollView and sets it as
     * content. Android 15+ draws edge-to-edge, so system-bar insets are applied as
     * padding and the first card never sits underneath the status bar.
     */
    fun Activity.setupScreen(): LinearLayout {
        @Suppress("DEPRECATION")
        window.statusBarColor = BACKGROUND
        @Suppress("DEPRECATION")
        window.navigationBarColor = BACKGROUND
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
            setBackgroundColor(BACKGROUND)
            setOnApplyWindowInsetsListener { view, insets ->
                val left: Int
                val top: Int
                val right: Int
                val bottom: Int
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars())
                    left = bars.left; top = bars.top; right = bars.right; bottom = bars.bottom
                } else {
                    @Suppress("DEPRECATION")
                    run {
                        left = insets.systemWindowInsetLeft
                        top = insets.systemWindowInsetTop
                        right = insets.systemWindowInsetRight
                        bottom = insets.systemWindowInsetBottom
                    }
                }
                view.setPadding(dp(20) + left, dp(24) + top, dp(20) + right, dp(24) + bottom)
                insets
            }
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(BACKGROUND)
            addView(root, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        setContentView(scroll)
        // Only after setContentView: before it the window has no decor view and
        // PhoneWindow.getInsetsController() can throw.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
        return root
    }
}
