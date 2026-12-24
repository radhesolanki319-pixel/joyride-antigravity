package inc.`fun`.joyride.antigravity

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/**
 * Chhoti si status patti screen ke upar — loop chal raha ho
 * toh pata chale kya ho raha hai, aur tap karne par ruk
 * jaye. Ijazat na ho toh chup-chaap kuch nahi hota.
 */
object Overlay {

    private var view: TextView? = null
    private var manager: WindowManager? = null

    fun canShow(context: Context): Boolean = try {
        Settings.canDrawOverlays(context)
    } catch (ignored: Throwable) {
        false
    }

    fun show(context: Context, text: String, onTap: () -> Unit) {
        try {
            if (!canShow(context)) return
            val appContext = context.applicationContext
            val existing = view
            if (existing != null) {
                existing.text = text
                existing.setOnClickListener { onTap() }
                return
            }
            val windowManager = appContext
                .getSystemService(Context.WINDOW_SERVICE) as WindowManager
            manager = windowManager
            val pill = TextView(appContext).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = 13f
                setPadding(36, 20, 36, 20)
                background = GradientDrawable().apply {
                    cornerRadius = 60f
                    setColor(Color.argb(225, 18, 59, 122))
                }
                setOnClickListener { onTap() }
            }
            val type = if (Build.VERSION.SDK_INT >= 26) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = 48
            }
            windowManager.addView(pill, params)
            view = pill
        } catch (ignored: Throwable) {
        }
    }

    fun update(text: String) {
        try {
            view?.post { view?.text = text }
        } catch (ignored: Throwable) {
        }
    }

    fun hide() {
        try {
            val pill = view
            if (pill != null) manager?.removeView(pill)
        } catch (ignored: Throwable) {
        }
        view = null
        manager = null
    }
}
