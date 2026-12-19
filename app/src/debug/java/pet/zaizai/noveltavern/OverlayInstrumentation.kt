package pet.zaizai.noveltavern

import android.app.Activity
import android.app.Instrumentation
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Uses local test text. No account, cookies, chat text, or platform reading data is exported. */
class OverlayInstrumentation : Instrumentation() {
    private var keyboardCompatibility = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        keyboardCompatibility = arguments?.getString("mode") == "keyboard-compat"
        start()
    }
    private fun waitFor(timeout: Long, message: String = "等待测试状态超时", condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) { if (condition()) return; Thread.sleep(200) }
        error(message)
    }
    private fun js(service: TavernOverlayService, expression: String): String {
        val latch = CountDownLatch(1); var value = ""
        runOnMainSync { service.web.evaluateJavascript(expression) { value = it; latch.countDown() } }
        check(latch.await(8, TimeUnit.SECONDS)) { "网页未响应" }; return value
    }
    private fun tap(x: Float, y: Float) {
        val time = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            check(uiAutomation.injectInputEvent(event, true)); event.recycle()
        }
    }

    private fun tapPasswordField(service: TavernOverlayService) {
        val rawPoint = js(service, "JSON.stringify((()=>{const r=document.querySelector('#keyboard').getBoundingClientRect();return{x:r.x+r.width/2,y:r.y+r.height/2,width:innerWidth}})())")
        val point = JSONObject(JSONArray("[$rawPoint]").getString(0))
        var x = 0f; var y = 0f
        runOnMainSync {
            val position = IntArray(2); service.web.getLocationOnScreen(position)
            val scale = service.web.width / point.getDouble("width")
            x = (position[0] + point.getDouble("x") * scale).toFloat()
            y = (position[1] + point.getDouble("y") * scale).toFloat()
        }
        tap(x, y)
    }

    private fun verifyCompatibility(service: TavernOverlayService, report: JSONObject) {
        waitFor(5000) { service.debugPageHosted() }
        val pageOrigin = js(service, "performance.timeOrigin")
        repeat(2) { cycle ->
            waitFor(5000, "兼容页面未获得窗口焦点或尚未完成布局") {
                var ready = false
                runOnMainSync { ready = service.web.hasWindowFocus() && service.web.width > service.debugWindowSize().first }
                ready
            }
            uiAutomation.waitForIdle(400, 5000)
            tapPasswordField(service)
            waitFor(3000, "密码框未获得网页焦点") {
                js(service, "document.activeElement?.id") == "\"keyboard\""
            }
            waitFor(5000, "密码框已获得焦点，系统键盘未显示") {
                var keyboardVisible = false
                runOnMainSync {
                    keyboardVisible = ViewCompat.getRootWindowInsets(service.web)?.isVisible(WindowInsetsCompat.Type.ime()) == true
                }
                keyboardVisible
            }
            runOnMainSync { service.setExpanded(false) }
            waitFor(5000) { !service.debugPageHosted() }
            check(js(service, "performance.timeOrigin") == pageOrigin)
            runOnMainSync {
                check(service.debugAttached() && service.web.isShown)
                check(service.debugFlags() and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            }
            if (cycle == 0) {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                targetContext.startActivity(home)
                waitFor(5000, "桌面未进入前台") {
                    uiAutomation.rootInActiveWindow?.packageName?.let { it != targetContext.packageName } == true
                }
                uiAutomation.waitForIdle(400, 5000)
                var center = 0f to 0f
                runOnMainSync { center = service.debugBubbleCenter() }
                tap(center.first, center.second)
                waitFor(5000, "从其他应用点击边缘按钮后，兼容页面未打开") { service.debugPageHosted() }
            }
        }
        report.put("passwordImeVisible", true).put("samePageTimeOrigin", true).put("roundTrips", 2)
    }
    @SuppressLint("AuthLeak") // Deliberately invalid fixture, not a credential.
    override fun onStart() {
        val result = Bundle(); val report = JSONObject()
        try {
            check(Settings.canDrawOverlays(targetContext)) { "需由用户在系统设置中开启悬浮窗权限" }
            check(OverlayConfig.validUrl(DEFAULT_TAVERN) && !OverlayConfig.validUrl("http://example.com/") && !OverlayConfig.validUrl("https://name:pass@example.com/"))
            TavernOverlayService.debugOverlayCompatibility = keyboardCompatibility
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            runOnMainSync { activity.debugStartOverlay() }
            waitFor(15000) { TavernOverlayService.active != null }
            val service = TavernOverlayService.active!!
            if (keyboardCompatibility) {
                try {
                    waitFor(10000) { js(service, "window.ticks||0").toIntOrNull()?.let { it >= 1 } == true }
                    verifyCompatibility(service, report)
                    report.put("result", "PASS")
                } finally {
                    targetContext.stopService(Intent(targetContext, TavernOverlayService::class.java))
                }
                File(targetContext.getExternalFilesDir(null), "overlay-test-result.json").writeText(report.toString(2))
                result.putString("stream", report.toString(2)); finish(Activity.RESULT_OK, result)
                return
            }
            waitFor(15000) { js(service, "window.ticks||0").toIntOrNull()?.let { it >= 1 } == true }
            val original = service.web
            val origin = js(service, "performance.timeOrigin")
            runOnMainSync {
                service.setExpanded(true)
                check(service.debugFlags() and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0)
            }
            Thread.sleep(500)
            var x = 0f; var y = 0f
            tapPasswordField(service); Thread.sleep(1000)
            check(js(service, "document.activeElement?.id") == "\"keyboard\"") { "展开网页输入框无法获得焦点" }
            var ime = false
            runOnMainSync { if (android.os.Build.VERSION.SDK_INT >= 30) ime = service.web.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
            report.put("inputFocus", true).put("keyboardVisible", ime)
            runOnMainSync { service.setExpanded(false); activity.finish() }
            runOnMainSync {
                val (width, height) = service.debugWindowSize()
                val limit = (52 * targetContext.resources.displayMetrics.density).toInt() + 1
                check(width <= limit && height <= limit && service.web.isShown) { "收起后不是可见的小按钮" }
                report.put("bubbleWidthPx", width).put("bubbleHeightPx", height)
            }
            val host = startActivitySync(Intent(targetContext, OverlayTestHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as OverlayTestHostActivity
            Thread.sleep(600)
            runOnMainSync {
                check(service.debugFlags() and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
                val position = IntArray(2); host.target.getLocationOnScreen(position)
                x = position[0] + host.target.width / 2f; y = position[1] + host.target.height / 2f
            }
            tap(x, y); Thread.sleep(200)
            runOnMainSync { check(host.taps == 1) { "窄条外的阅读区域无法点击" }; check(service.debugAttached()) }
            report.put("outsideWindowTouch", true).put("activityDestroyedWithoutLosingOverlay", true)
            targetContext.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val before = js(service, "window.ticks").toInt()
            repeat(60) { second ->
                Thread.sleep(1000)
                if ((second + 1) % 15 == 0) sendStatus(0, Bundle().apply { putString("stream", "外部应用在前台，悬浮网页计时 ${second + 1}s\n") })
            }
            val after = js(service, "window.ticks").toInt()
            check(after >= before + 58) { "外部应用前台时网页计时中断" }
            check(js(service, "document.visibilityState") == "\"visible\"")
            repeat(4) { runOnMainSync { service.setExpanded(true); service.setExpanded(false) } }
            runOnMainSync { check(service.web === original && service.debugAttached() && service.web.isShown) }
            check(js(service, "performance.timeOrigin") == origin)
            report.put("sameWebView", true).put("samePageTimeOrigin", true).put("visibility", "visible")
                .put("externalAppTimerBefore", before).put("externalAppTimerAfter", after).put("expandCollapseCycles", 4)
            val oldWeb = service.web
            targetContext.stopService(Intent(targetContext, TavernOverlayService::class.java))
            waitFor(5000) { TavernOverlayService.active == null }
            runOnMainSync { check(!oldWeb.isAttachedToWindow) }
            report.put("closeRemovesWindow", true).put("result", "PASS")
            File(targetContext.getExternalFilesDir(null), "overlay-test-result.json").writeText(report.toString(2))
            result.putString("stream", report.toString(2)); finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            report.put("result", "FAIL").put("error", e.javaClass.simpleName).put("message", e.message)
            File(targetContext.getExternalFilesDir(null), "overlay-test-result.json").writeText(report.toString(2))
            result.putString("stream", report.toString(2)); finish(Activity.RESULT_CANCELED, result)
        } finally {
            TavernOverlayService.debugOverlayCompatibility = null
        }
    }
}
