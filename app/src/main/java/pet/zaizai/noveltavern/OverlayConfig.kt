package pet.zaizai.noveltavern

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import java.net.URI

const val DEFAULT_TAVERN = "https://tavern.example.com/"
internal const val TEST_URL = "https://appassets.androidplatform.net/overlay-test"
internal const val FANQIE_PACKAGE = "com.dragon.read"

data class OverlayConfig(val url: String, val height: Int, val awake: Boolean, val compatibility: Boolean = false) {
    companion object {
        fun read(context: Context): OverlayConfig {
            val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            return OverlayConfig(p.getString("tavernUrl", DEFAULT_TAVERN) ?: DEFAULT_TAVERN,
                p.getInt("stripDp", 64).coerceIn(48, 120), p.getBoolean("keepAwake", true),
                p.getBoolean("compatibilityMode", Build.MANUFACTURER.equals("xiaomi", ignoreCase = true) ||
                    Build.MANUFACTURER.equals("redmi", ignoreCase = true)))
        }
        fun validUrl(value: String): Boolean = runCatching {
            URI(value).let { it.scheme == "https" && !it.host.isNullOrBlank() && it.userInfo == null && it.fragment == null }
        }.getOrDefault(false)
    }
    fun save(context: Context) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit {
            putString("tavernUrl", url); putInt("stripDp", height); putBoolean("keepAwake", awake)
            putBoolean("compatibilityMode", compatibility)
        }
    }
}
