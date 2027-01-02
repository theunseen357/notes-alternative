package com.notesalternative.app.ui

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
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
import com.notesalternative.app.R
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
     * Registers app-wide lifecycle hooks so Boox bottom gestures are disabled while Notes Alternative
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
                val shouldBlockBottom = activity !is LibraryActivity
                enforceOnyxGesturePolicy(blockBottom = shouldBlockBottom)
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
        val decorView = window.decorView
        decorView.setTag(R.id.tag_keep_status_bar, false)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }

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
     * Keeps BOTH the tablet's top status/notification bar (clock, battery, Wi-Fi, notifications)
     * AND the bottom navigation bar (Back / Home / Recents / Boox bottom gestures) cleanly visible
     * on white E-Ink chrome. Used on the main Library home screen while editors stay fullscreen.
     */
    @JvmStatic
    fun applySystemBarsVisible(activity: Activity) {
        val window = activity.window ?: return
        val decorView = window.decorView
        decorView.setTag(R.id.tag_keep_status_bar, true)

        @Suppress("DEPRECATION")
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.WHITE
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.WHITE
        WindowCompat.setDecorFitsSystemWindows(window, true)

        val controller = WindowInsetsControllerCompat(window, decorView)
        controller.isAppearanceLightStatusBars = true
        controller.isAppearanceLightNavigationBars = true
        controller.show(WindowInsetsCompat.Type.systemBars())

        @Suppress("DEPRECATION")
        decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            )

        enforceOnyxGesturePolicy(blockBottom = false)
    }

    /**
     * Shows a modal [Dialog] without allowing Android SystemUI to reveal system bars in fullscreen
     * editors, while preserving both top status bar and bottom navigation bar when hosted by the
     * main Library screen.
     */
    @JvmStatic
    fun showDialogImmersive(dialog: Dialog) {
        val hostActivity = unwrapActivity(dialog.context) ?: dialog.ownerActivity
        val keepSystemBars = hostActivity?.window?.decorView?.getTag(R.id.tag_keep_status_bar) == true
        val win = dialog.window
        if (keepSystemBars) {
            dialog.show()
            if (win != null) {
                applyImmersiveToWindow(win, keepSystemBars = true)
            }
            return
        }
        win?.setFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        )
        dialog.show()
        if (win != null) {
            applyImmersiveToWindow(win, keepSystemBars = false)
            win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
    }

    private fun unwrapActivity(context: Context?): Activity? {
        var ctx = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return ctx as? Activity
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

    private fun applyImmersiveToWindow(window: Window, keepSystemBars: Boolean) {
        val decorView = window.decorView
        val controller = WindowInsetsControllerCompat(window, decorView)
        if (keepSystemBars) {
            @Suppress("DEPRECATION")
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            controller.isAppearanceLightStatusBars = true
            controller.isAppearanceLightNavigationBars = true
            controller.show(WindowInsetsCompat.Type.systemBars())
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                )
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                )
        }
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
            BroadcastHelper.sendStateBarEnabledBroadcast(true)
        }
    }
}
