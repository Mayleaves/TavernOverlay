package pet.zaizai.noveltavern

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Window lifecycle only. Never records page text, URLs, credentials, or touch coordinates. */
internal object OverlayDiagnostics {
    private const val NAME = "overlay-events.txt"
    private const val MAX_BYTES = 32_768

    @Synchronized fun record(context: Context, event: String) {
        runCatching {
            val file = File(context.filesDir, NAME)
            val timestamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val line = "$timestamp uptime=${SystemClock.elapsedRealtime()} $event\n"
            if (file.length() > MAX_BYTES) file.writeText(file.readText().takeLast(MAX_BYTES / 2))
            file.appendText(line)
        }
    }

    @Synchronized fun read(context: Context): String = runCatching {
        val body = File(context.filesDir, NAME).takeIf(File::exists)?.readText().orEmpty()
        "伴读酒馆窗口诊断（不含网页内容）\n" + if (body.isBlank()) "暂无记录" else body
    }.getOrElse { "诊断信息读取失败：${it.javaClass.simpleName}" }
}
