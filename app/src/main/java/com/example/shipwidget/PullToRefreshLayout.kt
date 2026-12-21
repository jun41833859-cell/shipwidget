package com.example.shipwidget

import android.content.Context
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.max

/**
 * 轻量级下拉刷新容器。
 *
 * 手指在数据显示区域顶部继续向下拖动时，数据区域跟随下移；
 * 未达到阈值显示「继续下拉刷新」，达到阈值显示「松开即开始刷新」；
 * 松手后立即回调刷新监听器。
 *
 * 不依赖 SwipeRefreshLayout，因此可以精确控制提示文字和下移距离。
 */
class PullToRefreshLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val indicator: TextView = TextView(context).apply {
        text = "下拉刷新"
        textSize = 13f
        setTextColor(0xFF5A6A8F.toInt())
        gravity = android.view.Gravity.CENTER
        alpha = 0f
        isClickable = false
    }

    private var content: View? = null
    private var downY = 0f
    private var dragging = false
    private var thresholdReached = false
    private var refreshing = false
    private var touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val triggerDistance = dp(72f)
    private val maxPullDistance = dp(112f)

    private var listener: (() -> Unit)? = null

    /** true 时刷新中保持上方分离区域展开并显示「正在刷新数据」，finishRefresh 后收起。 */
    var holdRefreshSeparation = false

    init {
        addView(indicator, LayoutParams(LayoutParams.MATCH_PARENT, dpInt(44f)).apply {
            gravity = android.view.Gravity.TOP
        })
    }

    fun setOnRefreshListener(block: () -> Unit) {
        listener = block
    }

    fun finishRefresh() {
        if (!refreshing) return
        refreshing = false
        animateContentTo(0f)
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        // XML 中唯一的业务子 View 是 ScrollView；indicator 是代码添加的第一个子 View。
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child !== indicator) {
                content = child
                break
            }
        }
        content?.bringToFront()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (refreshing) return true

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = ev.rawY
                dragging = false
                thresholdReached = false
            }

            MotionEvent.ACTION_MOVE -> {
                val dy = ev.rawY - downY
                if (dy <= touchSlop) return false

                val child = content ?: return false
                val canScrollUp = child.canScrollVertically(-1)

                if (!canScrollUp && dy > 0f) {
                    dragging = true
                    return true
                }
            }
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (refreshing) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val distance = (event.rawY - downY).coerceAtLeast(0f)
                val pull = damp(distance)
                if (dragging || pull > 0f) {
                    setPullDistance(pull)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    val distance = content?.translationY ?: 0f
                    dragging = false
                    thresholdReached = false

                    if (distance >= triggerDistance) {
                        refreshing = true
                        if (holdRefreshSeparation) {
                            indicator.text = "正在刷新数据"
                            indicator.alpha = 1f
                            animateContentTo(dp(44f))
                        } else {
                            indicator.text = "正在刷新…"
                            animateContentTo(0f)
                        }
                        listener?.invoke()
                    } else {
                        animateContentTo(0f)
                    }
                    return true
                }
            }
        }
        return true
    }

    private fun setPullDistance(distance: Float) {
        val clamped = distance.coerceIn(0f, maxPullDistance)
        content?.translationY = clamped

        indicator.alpha = (clamped / triggerDistance).coerceIn(0f, 1f)
        // 仅在从阈值以下进入阈值以上时触发一次系统触感反馈。
        val reached = clamped >= triggerDistance
        if (reached && !thresholdReached) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        thresholdReached = reached

        indicator.text = if (reached) {
            "松开即开始刷新"
        } else {
            "继续下拉刷新"
        }
    }

    private fun animateContentTo(target: Float) {
        val child = content ?: return
        child.animate()
            .translationY(target)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (target == 0f && !refreshing) {
                    indicator.alpha = 0f
                    indicator.text = "下拉刷新"
                }
            }
            .start()
    }

    private fun damp(distance: Float): Float {
        // 越往下阻力越大，避免一次拖动把整个列表拉得过低。
        return max(0f, distance * 0.55f)
    }

    private fun dp(value: Float): Float =
        value * resources.displayMetrics.density

    private fun dpInt(value: Float): Int =
        (dp(value) + 0.5f).toInt()
}
