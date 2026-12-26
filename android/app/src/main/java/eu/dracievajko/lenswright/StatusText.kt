package eu.dracievajko.lenswright

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatTextView

/** Result or status text that takes no room while it is empty. */
class StatusText(context: Context, attrs: AttributeSet? = null) : AppCompatTextView(context, attrs) {
    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        visibility = if (text.isNullOrEmpty()) GONE else VISIBLE
    }
}

/** Buttons next to each other, or below each other when the user reads with a large font. */
class ButtonRow(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    override fun onFinishInflate() {
        super.onFinishInflate()
        isBaselineAligned = false
        if (resources.configuration.fontScale < 1.3f) return
        orientation = VERTICAL
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                if (i > 0) topMargin = context.dp(8)
            }
        }
    }
}
