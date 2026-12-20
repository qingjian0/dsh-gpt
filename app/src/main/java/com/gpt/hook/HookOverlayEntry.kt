package com.gpt.hook

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/** Shared intent contract between the injected ChatGPT process and the DSH control app. */
internal object HookEntryContract {
    const val EXTRA_OPEN_HOOK = "com.gpt.hook.extra.OPEN_HOOK"
}

/**
 * Adds an in-window floating entry to ChatGPT. It is attached to the current Activity's
 * decor view, so it does not request the Android draw-over-other-apps permission.
 */
internal object HookOverlayEntry {
    private const val TARGET_PACKAGE = "com.openai.chatgpt"
    private const val MODULE_PACKAGE = "com.gpt.hook"
    private const val VIEW_TAG = "dsh_gpt_hook_floating_entry"
    private const val PREFS = "dsh_hook_overlay"

    fun attach(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || activity.packageName != TARGET_PACKAGE) return
        val decor = activity.window?.decorView as? ViewGroup ?: return
        if (decor.findViewWithTag<View>(VIEW_TAG) != null) return

        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density + 0.5f).toInt()
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val button = FrameLayout(activity).apply {
            tag = VIEW_TAG
            isClickable = true
            isFocusable = true
            contentDescription = "打开 DSH-GPT Hook 控制台"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(28, 28, 30))
                setStroke(dp(1), Color.argb(42, 255, 255, 255))
            }
            elevation = dp(9).toFloat()
            setOnClickListener {
                try {
                    val intent = Intent().setClassName(MODULE_PACKAGE, "$MODULE_PACKAGE.MainActivity")
                        .putExtra(HookEntryContract.EXTRA_OPEN_HOOK, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    activity.startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(activity, "请先安装 DSH-GPT 控制台", Toast.LENGTH_SHORT).show()
                }
            }
            addView(TextView(activity).apply {
                text = "D"
                setTextColor(Color.WHITE)
                textSize = 18f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        val size = dp(52)
        decor.addView(button, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START))
        button.post {
            if (button.parent !== decor || decor.width <= 0 || decor.height <= 0) return@post
            val maxX = (decor.width - button.width).coerceAtLeast(0).toFloat()
            val maxY = (decor.height - button.height).coerceAtLeast(0).toFloat()
            val savedX = prefs.getFloat("x", Float.NaN)
            val savedY = prefs.getFloat("y", Float.NaN)
            button.x = if (savedX.isFinite()) savedX.coerceIn(0f, maxX) else (maxX - dp(16)).coerceAtLeast(0f)
            button.y = if (savedY.isFinite()) savedY.coerceIn(0f, maxY) else (decor.height * 0.42f).coerceIn(0f, maxY)
        }

        val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        var dragged = false
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = view.x
                    startY = view.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) dragged = true
                    if (dragged) {
                        val maxX = (decor.width - view.width).coerceAtLeast(0).toFloat()
                        val maxY = (decor.height - view.height).coerceAtLeast(0).toFloat()
                        view.x = (startX + dx).coerceIn(0f, maxX)
                        view.y = (startY + dy).coerceIn(0f, maxY)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) view.performClick()
                    prefs.edit().putFloat("x", view.x).putFloat("y", view.y).apply()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }
}
