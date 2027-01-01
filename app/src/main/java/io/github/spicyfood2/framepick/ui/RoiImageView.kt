package io.github.spicyfood2.framepick.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.ContextCompat
import io.github.spicyfood2.framepick.R
import io.github.spicyfood2.framepick.analysis.SharpnessAnalyzer
import kotlin.math.max
import kotlin.math.min

/**
 * Preview ImageView that maps taps onto the drawn bitmap bounds and renders
 * the shared Region-of-Interest (ROI) focus box cleanly on both candidates.
 */
class RoiImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AppCompatImageView(context, attrs, defStyleAttr) {

    var onRoiSelected: ((SharpnessAnalyzer.RoiSelection) -> Unit)? = null

    private var activeRoi: SharpnessAnalyzer.RoiSelection? = null
    private val imageBounds = RectF()
    private val roiDrawRect = RectF()

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 2.5f
        color = ContextCompat.getColor(context, R.color.accent_amber)
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.accent_amber)
        alpha = 42
    }

    fun setRoi(roi: SharpnessAnalyzer.RoiSelection?) {
        if (activeRoi == roi) return
        activeRoi = roi
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || drawable == null) return super.onTouchEvent(event)
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> true
            MotionEvent.ACTION_UP -> {
                if (computeDrawableBounds(imageBounds)) {
                    val normX = ((event.x - imageBounds.left) / imageBounds.width()).coerceIn(0f, 1f)
                    val normY = ((event.y - imageBounds.top) / imageBounds.height()).coerceIn(0f, 1f)
                    performClick()
                    onRoiSelected?.invoke(SharpnessAnalyzer.RoiSelection(normX, normY))
                }
                true
            }
            else -> super.onTouchEvent(event)
        }
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val roi = activeRoi ?: return
        if (!computeDrawableBounds(imageBounds)) return

        val minSide = min(imageBounds.width(), imageBounds.height())
        val boxSide = minSide * roi.fraction
        val cx = imageBounds.left + roi.centerX.coerceIn(0f, 1f) * imageBounds.width()
        val cy = imageBounds.top + roi.centerY.coerceIn(0f, 1f) * imageBounds.height()
        val maxLeft = max(imageBounds.left, imageBounds.right - boxSide)
        val maxTop = max(imageBounds.top, imageBounds.bottom - boxSide)
        val left = (cx - boxSide / 2f).coerceIn(imageBounds.left, maxLeft)
        val top = (cy - boxSide / 2f).coerceIn(imageBounds.top, maxTop)

        roiDrawRect.set(left, top, left + boxSide, top + boxSide)
        canvas.drawRect(roiDrawRect, fillPaint)
        canvas.drawRect(roiDrawRect, strokePaint)
    }

    private fun computeDrawableBounds(out: RectF): Boolean {
        val d = drawable ?: return false
        if (d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return false
        out.set(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        imageMatrix.mapRect(out)
        out.offset(paddingLeft.toFloat(), paddingTop.toFloat())
        return out.width() > 0f && out.height() > 0f
    }
}
