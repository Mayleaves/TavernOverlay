package pet.zaizai.noveltavern

import android.app.AlertDialog
import android.app.Activity
import android.content.Context
import android.view.WindowManager
import android.webkit.JsPromptResult
import android.webkit.WebView
import org.json.JSONObject

/** WebView's own select dialog uses an application window, which cannot be shown by an overlay WindowContext. */
internal class OverlaySelectBridge(
    private val dialogContext: () -> Context,
    private val webView: () -> WebView,
    private val allowedOrigin: (String) -> Boolean,
) {
    private var dialog: AlertDialog? = null

    fun install() {
        webView().evaluateJavascript(SCRIPT, null)
    }

    fun onJsPrompt(url: String, message: String, result: JsPromptResult): Boolean {
        if (!message.startsWith(PREFIX)) return false
        result.confirm("")
        if (!allowedOrigin(url)) return true
        val context = dialogContext()
        runCatching {
            val payload = JSONObject(message.substring(PREFIX.length))
            val id = payload.getInt("id")
            val options = payload.getJSONArray("options")
            if (id < 1 || options.length() !in 1..MAX_OPTIONS) return true
            val labels = Array(options.length()) { options.getJSONObject(it).getString("label") }
            val disabled = BooleanArray(options.length()) { options.getJSONObject(it).optBoolean("disabled") }
            val selected = payload.optInt("selected", -1)
            dialog?.dismiss()
            val popup = AlertDialog.Builder(context)
                .setSingleChoiceItems(labels, selected.coerceIn(-1, labels.lastIndex)) { current, index ->
                    if (!disabled[index]) {
                        webView().evaluateJavascript("window.__tavernOverlaySelect.choose($id,$index)", null)
                        current.dismiss()
                    }
                }
                .setNegativeButton("取消", null)
                .create()
            if (context !is Activity) popup.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            popup.setOnDismissListener { if (dialog === popup) dialog = null }
            dialog = popup
            popup.show()
        }.onFailure {
            OverlayDiagnostics.record(context, "select.popup.failed ${it.javaClass.simpleName}")
        }
        return true
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }

    companion object {
        private const val PREFIX = "TAVERN_OVERLAY_SELECT:"
        private const val MAX_OPTIONS = 2000
        private val SCRIPT = """
            (() => {
              if (window.__tavernOverlaySelect) return;
              let nextId = 0;
              const nodes = new Map();
              window.__tavernOverlaySelect = {
                choose(id, index) {
                  const select = nodes.get(id);
                  nodes.delete(id);
                  if (!select || !select.isConnected || index < 0 || index >= select.options.length) return;
                  const option = select.options[index];
                  if (option.disabled || option.parentElement?.disabled) return;
                  select.selectedIndex = index;
                  select.dispatchEvent(new Event('input', {bubbles: true}));
                  select.dispatchEvent(new Event('change', {bubbles: true}));
                }
              };
              const openSelect = event => {
                const select = event.target?.closest?.('select');
                if (!select || select.multiple || select.disabled || select.options.length === 0) return;
                event.preventDefault();
                event.stopImmediatePropagation();
                const id = ++nextId;
                nodes.set(id, select);
                const options = Array.from(select.options, option => ({
                  label: option.label, disabled: option.disabled || !!option.parentElement?.disabled
                }));
                prompt('TAVERN_OVERLAY_SELECT:' + JSON.stringify({id, selected: select.selectedIndex, options}), '');
              };
              document.addEventListener('pointerdown', openSelect, true);
              document.addEventListener('click', event => {
                if (event.target?.closest?.('select')) {
                  event.preventDefault();
                  event.stopImmediatePropagation();
                }
              }, true);
              document.addEventListener('keydown', event => {
                if (event.key === 'Enter' || event.key === ' ') openSelect(event);
              }, true);
            })();
        """.trimIndent()
    }
}
