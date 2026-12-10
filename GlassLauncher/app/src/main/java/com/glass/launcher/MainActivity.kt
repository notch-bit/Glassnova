package com.glass.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Single-activity launcher.
 *
 * Glass look:
 *  - Dock / search pill: translucent gradient + bright rim (drawables, zero cost).
 *  - App drawer: real behind-window blur via Window.setBackgroundBlurRadius on Android 12+
 *    (falls back to a darker tint when blur is unavailable or disabled, e.g. battery saver).
 */
class MainActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var home: View
    private lateinit var dock: LinearLayout
    private lateinit var searchPill: View
    private lateinit var drawer: View
    private lateinit var grid: GridView
    private lateinit var searchBox: EditText
    private lateinit var adapter: AppAdapter

    private val tint = ColorDrawable(Color.rgb(8, 10, 18))
    private var allApps: List<AppEntry> = emptyList()
    private var progress = 0f
    private var drawerOpen = false
    private var useBlur = false
    private var animator: ValueAnimator? = null

    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("launcher", MODE_PRIVATE) }
    private val reload = Runnable { loadApps() }

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            handler.removeCallbacks(reload)
            handler.postDelayed(reload, 300) // coalesce bursts of package events
        }
    }

    private val detector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vy) < abs(vx) || abs(vy) < 1200f) return false
                if (!drawerOpen && vy < 0) { openDrawer(false); return true }
                if (drawerOpen && vy > 0 && gridAtTop()) { closeDrawer(); return true }
                return false
            }
        })
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Edge-to-edge, transparent system bars
        window.setBackgroundDrawable(tint)
        tint.alpha = 0
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }

        setContentView(R.layout.activity_main)
        root = findViewById(R.id.root)
        home = findViewById(R.id.home)
        dock = findViewById(R.id.dock)
        searchPill = findViewById(R.id.search_pill)
        drawer = findViewById(R.id.drawer)
        grid = findViewById(R.id.grid)
        searchBox = findViewById(R.id.search_box)

        root.setOnApplyWindowInsetsListener { v, w ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = w.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
                )
                v.setPadding(i.left, i.top, i.right, i.bottom)
            } else {
                v.setPadding(w.systemWindowInsetLeft, w.systemWindowInsetTop, w.systemWindowInsetRight, w.systemWindowInsetBottom)
            }
            w
        }

        adapter = AppAdapter(this)
        grid.adapter = adapter
        grid.numColumns = (resources.displayMetrics.widthPixels / dp(88)).coerceIn(4, 8)
        grid.setOnItemClickListener { _, v, pos, _ -> launch(adapter.getItem(pos), v) }
        grid.setOnItemLongClickListener { _, v, pos, _ -> showMenu(v, adapter.getItem(pos)); true }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { adapter.filter(s?.toString().orEmpty()) }
        })
        searchBox.setOnEditorActionListener { _, _, _ ->
            if (adapter.count > 0) launch(adapter.getItem(0), null)
            true
        }

        searchPill.setOnClickListener { openDrawer(true) }
        root.setOnLongClickListener {
            try {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Wallpaper"))
            } catch (_: Exception) {
                toast("No wallpaper picker found")
            }
            true
        }

        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        registerReceiver(pkgReceiver, f)

        loadApps()
    }

    // ---------------------------------------------------------------- apps

    private fun loadApps() {
        if (io.isShutdown) return
        io.execute {
            val pm = packageManager
            val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val list = pm.queryIntentActivities(q, 0)
                .filter { it.activityInfo.packageName != packageName }
                .map {
                    val ai = it.activityInfo
                    AppEntry(
                        it.loadLabel(pm).toString(),
                        ai.packageName,
                        android.content.ComponentName(ai.packageName, ai.name),
                        it.loadIcon(pm)
                    )
                }
                .sortedBy { it.key }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                allApps = list
                adapter.submit(list)
                rebuildDock()
            }
        }
    }

    private fun launch(app: AppEntry, from: View?) {
        val i = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            val opts = from?.let {
                ActivityOptions.makeScaleUpAnimation(it, 0, 0, it.width, it.height).toBundle()
            }
            startActivity(i, opts)
        } catch (_: Exception) {
            toast("Can't open ${app.label}")
        }
    }

    private fun showMenu(anchor: View, app: AppEntry) {
        val menu = PopupMenu(this, anchor)
        val inDock = dockPkgs().contains(app.pkg)
        menu.menu.add(0, 1, 0, if (inDock) "Remove from dock" else "Add to dock")
        menu.menu.add(0, 2, 1, "App info")
        menu.menu.add(0, 3, 2, "Uninstall")
        menu.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> toggleDock(app.pkg)
                2 -> safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.pkg, null)))
                3 -> safeStart(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", app.pkg, null)))
            }
            true
        }
        menu.show()
    }

    private fun safeStart(i: Intent) {
        try { startActivity(i) } catch (_: Exception) { toast("Not available") }
    }

    // ---------------------------------------------------------------- dock

    private fun defaultDock(): List<String> {
        val pm = packageManager
        val intents = listOf(
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:")),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        )
        return intents
            .mapNotNull { pm.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }
            .filter { p -> allApps.any { it.pkg == p } }
            .distinct()
    }

    private fun dockPkgs(): List<String> =
        prefs.getString("dock", null)?.split(",")?.filter { it.isNotEmpty() } ?: defaultDock()

    private fun toggleDock(pkg: String) {
        val list = dockPkgs().toMutableList()
        if (list.contains(pkg)) list.remove(pkg)
        else if (list.size >= 5) { toast("Dock is full"); return }
        else list.add(pkg)
        prefs.edit().putString("dock", list.joinToString(",")).apply()
        rebuildDock()
    }

    private fun rebuildDock() {
        dock.removeAllViews()
        val apps = dockPkgs().mapNotNull { p -> allApps.firstOrNull { it.pkg == p } }.take(5)
        dock.visibility = if (apps.isEmpty()) View.GONE else View.VISIBLE
        for (app in apps) {
            val iv = ImageView(this)
            iv.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            iv.setPadding(dp(6), dp(6), dp(6), dp(6))
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
            // separate instance: a Drawable shared with the grid would fight over its bounds
            iv.setImageDrawable(app.icon.constantState?.newDrawable()?.mutate() ?: app.icon)
            iv.contentDescription = app.label
            iv.setOnClickListener { launch(app, iv) }
            iv.setOnLongClickListener { showMenu(iv, app); true }
            dock.addView(iv)
        }
    }

    // -------------------------------------------------------------- drawer

    private fun openDrawer(focusSearch: Boolean) {
        animateDrawer(true)
        if (focusSearch) {
            searchBox.requestFocus()
            searchBox.post {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(searchBox, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun closeDrawer() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(searchBox.windowToken, 0)
        searchBox.clearFocus()
        animateDrawer(false)
    }

    private fun animateDrawer(open: Boolean) {
        drawerOpen = open
        useBlur = Build.VERSION.SDK_INT >= 31 && windowManager.isCrossWindowBlurEnabled
        animator?.cancel()
        val a = ValueAnimator.ofFloat(progress, if (open) 1f else 0f)
        a.duration = 260
        a.interpolator = DecelerateInterpolator(1.5f)
        a.addUpdateListener { setProgress(it.animatedValue as Float) }
        if (!open) {
            a.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!drawerOpen) {
                        searchBox.setText("")
                        grid.setSelection(0)
                    }
                }
            })
        }
        animator = a
        a.start()
    }

    /** p: 0 = home, 1 = drawer fully open. Drives slide, fade, tint and blur together. */
    private fun setProgress(p: Float) {
        progress = p
        drawer.visibility = if (p <= 0f) View.GONE else View.VISIBLE
        drawer.alpha = p
        drawer.translationY = (1f - p) * dp(120)
        home.alpha = 1f - p
        tint.alpha = (p * (if (useBlur) 110 else 215)).toInt()
        if (Build.VERSION.SDK_INT >= 31) {
            window.setBackgroundBlurRadius(if (useBlur) (p * dp(36)).toInt() else 0)
        }
    }

    private fun gridAtTop(): Boolean {
        if (grid.childCount == 0) return true
        return grid.firstVisiblePosition == 0 && grid.getChildAt(0).top >= grid.paddingTop
    }

    // ----------------------------------------------------------- lifecycle

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        detector.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Home button pressed while we're already the launcher
        if (intent.hasCategory(Intent.CATEGORY_HOME) && drawerOpen) closeDrawer()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerOpen) closeDrawer()
        // A launcher never finishes on Back
    }

    override fun onDestroy() {
        handler.removeCallbacks(reload)
        animator?.cancel()
        try { unregisterReceiver(pkgReceiver) } catch (_: Exception) {}
        io.shutdown()
        super.onDestroy()
    }

    // -------------------------------------------------------------- helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
