package pet.zaizai.noveltavern

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.*
import android.provider.Settings
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.*
import java.io.ByteArrayInputStream
import java.net.URI
import java.lang.ref.WeakReference
import androidx.core.content.edit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One service owns the web view. Expanding and moving the page never navigate it. */
class TavernOverlayService : Service() {
    private lateinit var windowContext: Context
    private lateinit var webContext: MutableContextWrapper
    private lateinit var manager: WindowManager
    private lateinit var root: FrameLayout
    private lateinit var page: FrameLayout
    private lateinit var bar: LinearLayout
    private lateinit var params: WindowManager.LayoutParams
    internal lateinit var web: WebView
        private set
    private lateinit var handle: TextView
    private lateinit var sizeButton: TextView
    private lateinit var selectBridge: OverlaySelectBridge
    private var webDialog: AlertDialog? = null
    private var config = OverlayConfig(DEFAULT_TAVERN, 64, true)
    private var windowCompatibilityMode = false
    private var pageHost: TavernPageActivity? = null
    private var pageRequested = false
    private var attached = false
    internal var expanded = false
        private set
    private var savedX = 0
    private var savedY = 0
    private var rendererGone = false
    private var loadedUrl = ""
    private var status = "连接中"
    private var pageFailed = false
    private var lastGeometrySignature = ""

    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        config = OverlayConfig.read(this)
        OverlayDiagnostics.record(this, "service.create pid=${Process.myPid()} sdk=${Build.VERSION.SDK_INT} device=${Build.MANUFACTURER}/${Build.MODEL} compatibility=${config.compatibility}")
        windowContext = if (Build.VERSION.SDK_INT >= 30) {
            val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else this
        manager = windowContext.getSystemService(WindowManager::class.java)
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "悬浮酒馆", NotificationManager.IMPORTANCE_LOW).apply {
            description = "酒馆网页悬浮期间显示，可随时关闭"; setShowBadge(false)
        })
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val home = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher).setContentTitle("酒馆悬浮窗已开启")
            .setContentText("网页保持可见；点此打开设置，或关闭悬浮窗").setContentIntent(home)
            .setOngoing(true).addAction(Notification.Action.Builder(null, "关闭悬浮窗", stop).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(104, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(104, notification)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        OverlayDiagnostics.record(this, "service.start action=${intent?.action?.substringAfterLast('.') ?: "none"} overlayAllowed=${Settings.canDrawOverlays(this)}")
        if (intent?.action == STOP || !Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        try {
            if (!attached) createOverlay()
            when (intent?.action) {
                SHOW -> setExpanded(true)
                COLLAPSE -> setExpanded(false)
                APPLY -> {
                    config = OverlayConfig.read(this)
                    pageHost?.keepScreenOn(config.awake)
                    updateGeometry()
                }
                RELOAD -> {
                    config = OverlayConfig.read(this)
                    if (rendererGone) replaceStoppedWebView()
                    loadedUrl = config.url; web.loadUrl(loadedUrl); setExpanded(true)
                }
            }
        } catch (_: RuntimeException) {
            OverlayDiagnostics.record(this, "overlay.create.failed")
            Toast.makeText(this, "悬浮窗无法显示，请检查权限后重新开启", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun createOverlay() {
        val testCompatibility = if (isDebug()) debugOverlayCompatibility else null
        windowCompatibilityMode = testCompatibility ?: config.compatibility
        webContext = MutableContextWrapper(windowContext)
        CookieManager.getInstance().setAcceptCookie(true)
        root = object : FrameLayout(windowContext) {
            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                OverlayDiagnostics.record(this@TavernOverlayService, "window.visibility=$visibility")
            }
        }.apply {
            setBackgroundColor(Color.rgb(248, 244, 236))
            elevation = if (windowCompatibilityMode) 0f else dp(8).toFloat()
            clipToOutline = !windowCompatibilityMode
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            contentDescription = "酒馆悬浮窗"
        }
        bar = LinearLayout(windowContext).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(4), 0) }
        fun control(text: String, description: String = text, action: () -> Unit) = TextView(windowContext).apply {
            this.text = text; textSize = 11f; gravity = Gravity.CENTER; setTextColor(Color.rgb(162, 77, 53))
            contentDescription = description; setPadding(dp(12), 0, dp(12), 0); setOnClickListener { action() }
            bar.addView(this, LinearLayout.LayoutParams(-2, -1))
        }
        handle = TextView(windowContext).apply {
            textSize = 11f; gravity = Gravity.CENTER_VERTICAL; setTextColor(Color.rgb(119, 113, 103)); contentDescription = "拖动酒馆"
        }
        bar.addView(handle, LinearLayout.LayoutParams(0, -1, 1f)); enableDrag(handle)
        sizeButton = control("展开") { setExpanded(!expanded) }
        selectBridge = OverlaySelectBridge({ pageHost ?: windowContext }, { web }, { url -> sameOrigin(url, loadedUrl) })
        page = FrameLayout(windowContext)
        web = makeWebView()
        page.addView(web, FrameLayout.LayoutParams(-1, -1))
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        root.addView(bar, FrameLayout.LayoutParams(-1, dp(44), Gravity.TOP))
        root.viewTreeObserver.addOnWindowFocusChangeListener { focus ->
            OverlayDiagnostics.record(this, "window.focus=$focus expanded=$expanded")
        }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { OverlayDiagnostics.record(this@TavernOverlayService, "window.attached") }
            override fun onViewDetachedFromWindow(v: View) { OverlayDiagnostics.record(this@TavernOverlayService, "window.detached") }
        })
        params = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            if (windowCompatibilityMode) PixelFormat.OPAQUE else PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            title = "TavernOverlay"
        }
        val saved = getSharedPreferences("overlay-position", MODE_PRIVATE)
        savedX = saved.getInt("bubbleX", -1); savedY = saved.getInt("bubbleY", dp(80))
        if (Build.VERSION.SDK_INT >= 30 && !windowCompatibilityMode) root.setOnApplyWindowInsetsListener { view, insets ->
            val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
            val bars = insets.getInsets(WindowInsets.Type.systemBars()).bottom
            val bottom = if (expanded) max(0, ime - bars) else 0
            if (view.paddingBottom != bottom) view.setPadding(0, 0, 0, bottom)
            insets
        }
        updateGeometry(); manager.addView(root, params); attached = true; serviceRef = WeakReference(this)
        loadedUrl = if (testCompatibility != null) TEST_URL else config.url
        web.loadUrl(loadedUrl)
    }
    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun makeWebView(): WebView = WebView(webContext).apply {
        settings.javaScriptEnabled = true; settings.domStorageEnabled = true
        settings.allowFileAccess = false; settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setBackgroundColor(Color.rgb(248, 244, 236))
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                showWebDialog(message, false, result); return true
            }
            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                showWebDialog(message, true, result); return true
            }
            override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean {
                return selectBridge.onJsPrompt(url, message, result)
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                if (!sameOrigin(request.url.toString(), loadedUrl)) {
                    Toast.makeText(this@TavernOverlayService, "该链接将离开酒馆站点，请在浏览器中打开", Toast.LENGTH_LONG).show(); return true
                }
                return false
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (isDebug() && request.url.toString() == TEST_URL) return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(TEST_HTML.toByteArray()))
                return null
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                OverlayDiagnostics.record(this@TavernOverlayService, "web.pageStarted")
                pageFailed = false; status = "加载中"; updateHandle()
            }
            override fun onPageFinished(view: WebView, url: String?) {
                OverlayDiagnostics.record(this@TavernOverlayService, "web.pageFinished failed=$pageFailed")
                if (!pageFailed && url != null && sameOrigin(url, loadedUrl)) selectBridge.install()
                if (!pageFailed) status = "网页已加载"; updateHandle(); CookieManager.getInstance().flush()
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) { OverlayDiagnostics.record(this@TavernOverlayService, "web.mainFrameError"); pageFailed = true; status = "连接失败"; updateHandle() }
            }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) { OverlayDiagnostics.record(this@TavernOverlayService, "web.httpError status=${response.statusCode}"); pageFailed = true; status = "网页返回 ${response.statusCode}"; updateHandle() }
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                OverlayDiagnostics.record(this@TavernOverlayService, "web.rendererGone crashed=${detail.didCrash()}")
                selectBridge.dismiss()
                rendererGone = true; page.removeView(view); view.destroy(); status = "网页进程已停止"; updateHandle()
                page.addView(TextView(webContext).apply {
                    text = "网页已停止，本次生成可能中断。请在设置中手动重新连接；不会自动重发。"; textSize = 13f
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                }, FrameLayout.LayoutParams(-1, -1))
                return true
            }
        }
        setOnTouchListener { _, event ->
            if (!expanded && pageHost == null) {
                if (event.action == MotionEvent.ACTION_UP) setExpanded(true)
                true
            } else false
        }
        setOnKeyListener { _, key, event ->
            if (pageHost == null && key == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                if (canGoBack()) goBack() else setExpanded(false)
                true
            } else false
        }
    }
    private fun showWebDialog(message: String, confirm: Boolean, result: JsResult) {
        val host = pageHost
        val builder = AlertDialog.Builder(host ?: windowContext).setMessage(message).setPositiveButton("确定") { _, _ -> result.confirm() }
            .setOnCancelListener { result.cancel() }
        if (confirm) builder.setNegativeButton("取消") { _, _ -> result.cancel() }
        val dialog = builder.create()
        webDialog = dialog
        dialog.setOnDismissListener { webDialog = null }
        if (host == null) dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }
    private fun replaceStoppedWebView() {
        page.removeAllViews()
        web = makeWebView()
        page.addView(web, FrameLayout.LayoutParams(-1, -1))
        rendererGone = false
    }

    internal fun attachPage(host: TavernPageActivity, container: FrameLayout): Boolean {
        if (!attached || !pageRequested || pageHost != null) return false
        pageRequested = false
        pageHost = host
        root.removeView(page)
        root.visibility = View.INVISIBLE
        webContext.baseContext = host
        container.addView(page, FrameLayout.LayoutParams(-1, -1))
        host.keepScreenOn(config.awake)
        OverlayDiagnostics.record(this, "page.host=activity")
        return true
    }

    internal fun detachPage(host: TavernPageActivity) {
        if (pageHost !== host) return
        webDialog?.dismiss()
        selectBridge.dismiss()
        (page.parent as FrameLayout).removeView(page)
        webContext.baseContext = windowContext
        pageHost = null
        val (width, height) = dimensions()
        root.addView(page, 0, FrameLayout.LayoutParams(width, height))
        root.visibility = View.VISIBLE
        OverlayDiagnostics.record(this, "page.host=overlay")
    }

    internal fun setExpanded(value: Boolean) {
        if (windowCompatibilityMode) {
            if (value && pageHost == null) {
                pageRequested = true
                startActivity(Intent(this, TavernPageActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } else if (!value) {
                pageRequested = false
                pageHost?.finish()
            }
            return
        }
        OverlayDiagnostics.record(this, "overlay.expanded=$value previous=$expanded")
        if (!value && ::web.isInitialized && !rendererGone) {
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(web.windowToken, 0); web.clearFocus()
        }
        expanded = value; updateGeometry()
        if (value && !rendererGone) web.requestFocus()
    }
    private fun dimensions(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = manager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return (metrics.bounds.width() - insets.left - insets.right) to (metrics.bounds.height() - insets.top - insets.bottom)
        }
        @Suppress("DEPRECATION") val metrics = android.util.DisplayMetrics().also { manager.defaultDisplay.getMetrics(it) }
        return metrics.widthPixels to metrics.heightPixels
    }
    private fun updateGeometry() {
        val (width, height) = dimensions()
        params.width = if (expanded) max(dp(240), width - dp(16)).coerceAtMost(width) else min(width, dp(52))
        params.height = if (expanded) height - dp(16) else min(height, dp(52))
        params.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (!expanded) WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE else 0) or
            (if (config.awake) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0)
        params.x = if (expanded) dp(8) else if (savedX < 0) max(0, width - params.width) else savedX.coerceIn(0, max(0, width - params.width))
        params.y = if (expanded) dp(8) else savedY.coerceIn(0, max(0, height - params.height))
        val geometrySignature = "${params.width}x${params.height} flags=${params.flags}"
        if (geometrySignature != lastGeometrySignature) {
            lastGeometrySignature = geometrySignature
            OverlayDiagnostics.record(this, "window.geometry $geometrySignature")
        }
        if (!expanded) { savedX = params.x; savedY = params.y }
        sizeButton.text = if (expanded) "收起" else "展开"
        sizeButton.contentDescription = sizeButton.text
        sizeButton.visibility = if (expanded) View.VISIBLE else View.GONE
        handle.gravity = if (expanded) Gravity.CENTER_VERTICAL else Gravity.CENTER
        handle.textSize = if (expanded) 11f else 18f
        bar.setPadding(if (expanded) dp(8) else 0, 0, if (expanded) dp(4) else 0, 0)
        bar.background = GradientDrawable().apply {
            setColor(if (expanded) Color.rgb(248, 244, 236) else Color.rgb(255, 232, 211))
            cornerRadius = if (expanded || windowCompatibilityMode) 0f else dp(14).toFloat()
        }
        root.background = GradientDrawable().apply {
            setColor(Color.rgb(248, 244, 236))
            cornerRadius = if (expanded || windowCompatibilityMode) 0f else dp(14).toFloat()
        }
        (bar.layoutParams as FrameLayout.LayoutParams).height = if (expanded) dp(44) else params.height
        bar.requestLayout()
        if (page.parent === root) {
            val pageParams = page.layoutParams as FrameLayout.LayoutParams
            // The small window clips the page. Keep its viewport readable when it returns to the Activity.
            pageParams.width = if (windowCompatibilityMode) width else -1
            pageParams.height = if (windowCompatibilityMode) height else -1
            pageParams.topMargin = if (expanded) dp(44) else 0
            page.requestLayout()
        }
        updateHandle()
        if (attached) manager.updateViewLayout(root, params)
        root.requestApplyInsets()
    }
    private fun updateHandle() {
        if (::handle.isInitialized) {
            handle.text = if (expanded) "⠿ 酒馆 · $status" else if (rendererGone) "!" else "酒"
            handle.contentDescription = if (expanded) "拖动酒馆" else "打开酒馆，$status；拖动可移动按钮"
        }
    }
    @SuppressLint("ClickableViewAccessibility")
    private fun enableDrag(view: View) {
        var downX = 0f; var downY = 0f; var originX = 0; var originY = 0; var moved = false
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; originX = savedX; originY = savedY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    if (!expanded && (abs(event.rawX - downX) > dp(5) || abs(event.rawY - downY) > dp(5))) {
                        moved = true; savedX = originX + (event.rawX - downX).toInt(); savedY = originY + (event.rawY - downY).toInt(); updateGeometry()
                    }; true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) { v.performClick(); setExpanded(!expanded) }
                    else {
                        val (width, _) = dimensions()
                        savedX = if (params.x < (width - params.width) / 2) 0 else max(0, width - params.width)
                        updateGeometry()
                        getSharedPreferences("overlay-position", MODE_PRIVATE).edit { putInt("bubbleX", params.x); putInt("bubbleY", params.y) }
                    }
                    true
                }
                else -> true
            }
        }
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        OverlayDiagnostics.record(this, "service.configurationChanged orientation=${newConfig.orientation}")
        if (attached) updateGeometry()
    }
    override fun onDestroy() {
        OverlayDiagnostics.record(this, "service.destroy")
        serviceRef.clear()
        webDialog?.dismiss()
        if (::selectBridge.isInitialized) selectBridge.dismiss()
        pageHost?.let { host ->
            detachPage(host)
            host.finish()
        }
        if (attached) { manager.removeView(root); attached = false }
        if (::web.isInitialized && !rendererGone) { CookieManager.getInstance().flush(); web.destroy() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    internal fun debugAttached() = attached && root.isAttachedToWindow
    internal fun debugPageHosted() = pageHost != null
    internal fun debugBubbleCenter(): Pair<Float, Float> {
        val position = IntArray(2)
        root.getLocationOnScreen(position)
        return (position[0] + root.width / 2f) to (position[1] + root.height / 2f)
    }
    internal fun debugFlags() = params.flags
    internal fun debugWindowSize() = params.width to params.height
    private fun isDebug() = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
    private fun sameOrigin(a: String, b: String) = runCatching {
        if (isDebug() && a == TEST_URL) true else {
            val x = URI(a); val y = URI(b)
            x.scheme == "https" && x.host.equals(y.host, true) && (if (x.port < 0) 443 else x.port) == (if (y.port < 0) 443 else y.port)
        }
    }.getOrDefault(false)
    companion object {
        @Volatile private var serviceRef = WeakReference<TavernOverlayService>(null)
        internal val active: TavernOverlayService? get() = serviceRef.get()
        internal var debugOverlayCompatibility: Boolean? = null
        const val SHOW = "pet.zaizai.noveltavern.SHOW"
        const val COLLAPSE = "pet.zaizai.noveltavern.COLLAPSE"
        const val APPLY = "pet.zaizai.noveltavern.APPLY"
        const val RELOAD = "pet.zaizai.noveltavern.RELOAD"
        const val STOP = "pet.zaizai.noveltavern.STOP"
        private const val CHANNEL = "tavern-overlay"
        private const val TEST_HTML = """<!doctype html><html><meta name="viewport" content="width=device-width,initial-scale=1"><body style="margin:8px;background:#e9dfce;color:#302d27;font:16px sans-serif"><input id="keyboard" type="password" placeholder="键盘测试" style="display:block;width:50%;max-width:160px"><b id="counter">等待计时</b><script>window.ticks=0;setInterval(()=>{window.ticks++;document.querySelector('#counter').textContent='运行 '+window.ticks+' 秒 · '+document.visibilityState;},1000)</script></body></html>"""
    }
}
