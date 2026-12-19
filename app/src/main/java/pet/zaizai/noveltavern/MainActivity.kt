package pet.zaizai.noveltavern

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.core.content.edit

class MainActivity : ComponentActivity() {
    private var permitted by mutableStateOf(false)
    private var installed by mutableStateOf(false)
    private var pendingStart = false
    private var pendingRead = false
    private val overlayPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        updateState()
        if (pendingStart && permitted) requestNotificationsThenStart()
        else if (pendingStart) toast("尚未开启悬浮窗权限，酒馆没有启动")
        pendingStart = false
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { startOverlay(pendingRead) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingStart = savedInstanceState?.getBoolean("pendingStart") ?: false
        pendingRead = savedInstanceState?.getBoolean("pendingRead") ?: false
        updateState()
        setContent { MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFFA24D35), surface = Color(0xFFF8F4EC))) { Home() } }
    }
    override fun onResume() { super.onResume(); updateState() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("pendingStart", pendingStart); outState.putBoolean("pendingRead", pendingRead)
        super.onSaveInstanceState(outState)
    }
    private fun updateState() {
        permitted = Settings.canDrawOverlays(this)
        installed = packageManager.getLaunchIntentForPackage(FANQIE_PACKAGE) != null
    }
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun begin(read: Boolean) {
        pendingRead = read
        if (read && !installed) { toast("请先安装番茄小说官方 App；酒馆悬浮窗可以先单独试用"); return }
        if (!Settings.canDrawOverlays(this)) {
            pendingStart = true
            overlayPermission.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri()))
        } else requestNotificationsThenStart()
    }
    private fun requestNotificationsThenStart() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("notificationAsked", false)) {
            prefs.edit { putBoolean("notificationAsked", true) }
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else startOverlay(pendingRead)
    }
    private fun startOverlay(read: Boolean) {
        if (!Settings.canDrawOverlays(this)) { toast("请先允许显示在其他应用上层"); return }
        try {
            startForegroundService(Intent(this, TavernOverlayService::class.java).setAction(if (read) TavernOverlayService.COLLAPSE else TavernOverlayService.SHOW))
            if (read) packageManager.getLaunchIntentForPackage(FANQIE_PACKAGE)?.let(::startActivity)
        } catch (_: RuntimeException) { toast("悬浮窗启动失败，请回到此页重试") }
    }
    @Composable private fun Home() {
        val initial = remember { OverlayConfig.read(this) }
        var url by remember { mutableStateOf(initial.url) }
        var awake by remember { mutableStateOf(initial.awake) }
        var compatibility by remember { mutableStateOf(initial.compatibility) }
        var confirmReload by remember { mutableStateOf(false) }
        fun save(): Boolean {
            val clean = url.trim()
            if (!OverlayConfig.validUrl(clean)) { toast("请填写完整 HTTPS 地址，不要在网址中包含账号密码"); return false }
            OverlayConfig(clean, initial.height, awake, compatibility).save(this)
            if (TavernOverlayService.active != null) startService(Intent(this, TavernOverlayService::class.java).setAction(TavernOverlayService.APPLY))
            return true
        }
        Column(Modifier.fillMaxSize().background(Color(0xFFF8F4EC)).windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("悬浮酒馆", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text("在番茄官方 App 读书，让酒馆留在屏幕上。", fontSize = 15.sp, color = Color(0xFF777167))
            HorizontalDivider()
            Text("1  开启悬浮权限", fontWeight = FontWeight.Bold)
            Text(if (permitted) "已允许显示在其他应用上层" else "首次启动会打开系统设置，请允许“伴读酒馆”显示在其他应用上层。", fontSize = 13.sp)
            Text("2  打开酒馆并开始生成", fontWeight = FontWeight.Bold)
            Text("在展开的网页正常登录、发起生成，再点“收起”。边缘小按钮可拖到左侧或右侧，点一下恢复网页。", fontSize = 13.sp)
            Button(onClick = { if (save()) begin(false) }, modifier = Modifier.fillMaxWidth()) { Text("开启／展开悬浮酒馆") }
            Text("3  回到番茄读书", fontWeight = FontWeight.Bold)
            Text(if (installed) "已安装番茄官方 App；账号、收藏和章节均在官方 App 内使用。" else "尚未检测到番茄官方 App，请先通过官方渠道安装。", fontSize = 13.sp)
            OutlinedButton(onClick = { if (save()) begin(true) }, enabled = installed, modifier = Modifier.fillMaxWidth()) { Text("收起酒馆，打开番茄") }
            if (!installed) TextButton(onClick = { startActivity(Intent(Intent.ACTION_VIEW, "https://fanqienovel.com/".toUri())) }) { Text("前往番茄官网") }
            HorizontalDivider()
            OutlinedTextField(url, { url = it }, label = { Text("酒馆地址 · HTTPS") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("悬浮期间保持亮屏", Modifier.padding(top = 12.dp)); Switch(awake, { awake = it })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("兼容显示模式", Modifier.padding(top = 12.dp)); Switch(compatibility, { compatibility = it })
            }
            Text("如果悬浮窗在输入时闪烁，可开启此项。展开酒馆时使用普通页面和系统键盘，点“收起”回到边缘按钮。保存后关闭酒馆，再重新开启才生效。", fontSize = 12.sp, lineHeight = 20.sp, color = Color(0xFF777167))
            OutlinedButton(onClick = { if (save()) toast("设置已保存；兼容显示模式需关闭酒馆再重新开启") }, modifier = Modifier.fillMaxWidth()) { Text("保存设置") }
            Row {
                TextButton(onClick = { confirmReload = true }) { Text("重新连接") }
                TextButton(onClick = { stopService(Intent(this@MainActivity, TavernOverlayService::class.java)); toast("悬浮酒馆已关闭") }) { Text("关闭悬浮酒馆") }
            }
            OutlinedButton(onClick = {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(
                    ClipData.newPlainText("伴读酒馆窗口诊断", OverlayDiagnostics.read(this@MainActivity)))
                toast("窗口诊断已复制，可粘贴发送；不含聊天内容")
            }, modifier = Modifier.fillMaxWidth()) { Text("复制窗口诊断") }
            Text("收起时保留同一个网页，但小按钮模式下实际生成是否持续需真机验证。锁屏、断网或系统终止网页进程仍可能中断生成。", fontSize = 12.sp, lineHeight = 20.sp, color = Color(0xFF777167))
            Text("伴读酒馆 0.5.4 · 官方阅读 App + 边缘按钮", fontSize = 11.sp, color = Color(0xFF777167))
        }
        if (confirmReload) AlertDialog(onDismissRequest = { confirmReload = false }, title = { Text("重新连接酒馆？") },
            text = { Text("会重新加载网页，当前生成可能中断。已有登录会保留。") },
            confirmButton = { TextButton(onClick = {
                confirmReload = false
                if (save() && TavernOverlayService.active != null) startService(Intent(this, TavernOverlayService::class.java).setAction(TavernOverlayService.RELOAD))
                else if (TavernOverlayService.active == null) toast("请先开启悬浮酒馆")
            }) { Text("重新连接") } }, dismissButton = { TextButton(onClick = { confirmReload = false }) { Text("取消") } })
    }
    internal fun debugStartOverlay() { startOverlay(false) }
}
