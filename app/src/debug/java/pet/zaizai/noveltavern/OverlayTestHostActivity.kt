package pet.zaizai.noveltavern

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout

class OverlayTestHostActivity : Activity() {
    var taps = 0
    lateinit var target: Button
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        target = Button(this).apply { text = "底层点击测试"; setOnClickListener { taps++ } }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(0xFFF8F4EC.toInt())
            addView(target, FrameLayout.LayoutParams(300, 160, Gravity.CENTER))
        })
    }
}
