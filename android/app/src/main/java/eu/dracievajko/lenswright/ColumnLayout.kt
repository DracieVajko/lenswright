package eu.dracievajko.lenswright

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout

/**
 * A full-width column whose content never grows wider than `column_max`: on
 * tablets and in landscape the rest becomes equal side margins.
 */
class ColumnLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val sideStart = paddingStart
    private val sideEnd = paddingEnd
    private val maxContent = resources.getDimensionPixelSize(R.dimen.column_max)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val extra = (MeasureSpec.getSize(widthMeasureSpec) - maxContent).coerceAtLeast(0) / 2
        if (paddingStart != sideStart + extra) {
            setPaddingRelative(sideStart + extra, paddingTop, sideEnd + extra, paddingBottom)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
