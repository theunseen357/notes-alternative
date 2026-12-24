package com.inkcraft.onyx.ui

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.inkcraft.onyx.R
import com.onyx.android.sdk.utils.BroadcastHelper

/**
 * Applies true immersive sticky fullscreen across Boox Go 10.3 (Android 12) and Android 8-15,
 * while disabling bottom-edge swipe-up (navigation bar / Boox bottom gestures) and keeping
 * top-edge swipe-down (status bar / Boox Control Center) enabled.
 */
object FullscreenHelper {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var resumedActivityCount = 0
    private var lifecycleRegistered = false

    private val restoreBottomGestureRunnable = Runnable {
        if (resumedActivityCount <= 0) {
            enforceOnyxGesturePolicy(blockBottom = false)
        }
    }

    /**
     * Registers app-wide lifecycle hooks so Boox bottom gestures are disabled while InkCraft
     * is in the foreground and cleanly restored whenever the user leaves the app.
     */
    @JvmStatic
    fun registerAppLifecycleGuard(application: Application) {
        if (lifecycleRegistered) return
        lifecycleRegistered = true
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                mainHandler.removeCallbacks(restoreBottomGestureRunnable)
                resumedActivityCount++
                enforceOnyxGesturePolicy(blockBottom = true)
            }

            override fun onActivityPaused(activity: Activity) {
                resumedActivityCount = (resumedActivityCount - 1).coerceAtLeast(0)
                if (resumedActivityCount == 0) {
                    mainHandler.removeCallbacks(restoreBottomGestureRunnable)
                    mainHandler.postDelayed(restoreBottomGestureRunnable, 250L)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    @JvmStatic
    fun applyFullscreen(activity: Activity) {
        val window = activity.window ?: return
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }

        val decorView = window.decorView
        val controller = WindowInsetsControllerCompat(window, decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())

        @Suppress("DEPRECATION")
        decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )

        installBottomSwipeSuppression(activity, decorView)
        enforceOnyxGesturePolicy(blockBottom = true)
    }

    /**
     * Shows a modal [Dialog] without allowing Android SystemUI to reveal the bottom navigation bar.
     */
    @JvmStatic
    fun showDialogImmersive(dialog: Dialog) {
        val win = dialog.window
        if (win != null) {
            win.setFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            )
            applyImmersiveToWindow(win)
        }
        dialog.show()
        if (win != null) {
            applyImmersiveToWindow(win)
            win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
    }

    /**
     * Applies sticky immersive fullscreen flags to a PopupWindow's root view so showing
     * a non-focusable popup never triggers SystemUI to reveal the bottom navigation bar.
     */
    @JvmStatic
    fun applyImmersiveToPopupRoot(rootView: View?) {
        rootView ?: return
        @Suppress("DEPRECATION")
        rootView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }

    private fun applyImmersiveToWindow(window: Window) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val decorView = window.decorView
        val controller = WindowInsetsControllerCompat(window, decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        @Suppress("DEPRECATION")
        decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }

    private fun installBottomSwipeSuppression(activity: Activity, decorView: View) {
        if (decorView.getTag(R.id.tag_fullscreen_guard) == true) {
            updateBottomExclusionRect(decorView)
            return
        }
        decorView.setTag(R.id.tag_fullscreen_guard, true)

        // 1. Exclude the bottom strip from system swipe-up gestures while keeping the top strip open.
        decorView.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            updateBottomExclusionRect(v)
        }
        updateBottomExclusionRect(decorView)

        // 2. If Android ever tries to reveal the bottom navigation bar from a bottom swipe,
        // immediately re-hide ONLY navigationBars() while leaving top statusBars() swipe untouched.
        ViewCompat.setOnApplyWindowInsetsListener(decorView) { v, insets ->
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            val navVisible = insets.isVisible(WindowInsetsCompat.Type.navigationBars())
            if (!imeVisible && navVisible) {
                v.post {
                    activity.window?.let { w ->
                        WindowInsetsControllerCompat(w, v)
                            .hide(WindowInsetsCompat.Type.navigationBars())
                    }
                }
            }
            ViewCompat.onApplyWindowInsets(v, insets)
        }
    }

    private fun updateBottomExclusionRect(decorView: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val w = decorView.width
        val h = decorView.height
        if (w <= 0 || h <= 0) return
        val bottomStripPx = (56f * decorView.resources.displayMetrics.density).toInt().coerceAtLeast(48)
        val topY = (h - bottomStripPx).coerceAtLeast(0)
        runCatching {
            decorView.systemGestureExclusionRects = listOf(Rect(0, topY, w, h))
        }
    }

    /**
     * Uses Onyx Boox's official BroadcastHelper to disable bottom swipe-up gestures
     * while keeping top swipe-down status/control panel enabled.
     */
    private fun enforceOnyxGesturePolicy(blockBottom: Boolean) {
        runCatching {
            BroadcastHelper.sendBottomGestureEnabledBroadcast(!blockBottom)
            if (blockBottom) {
                BroadcastHelper.sendStateBarEnabledBroadcast(true)
            }
        }
    }
}
