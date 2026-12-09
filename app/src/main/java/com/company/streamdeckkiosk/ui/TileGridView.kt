package com.company.streamdeckkiosk.ui

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup
import kotlin.math.min

/**
 * 행 × 열(1~3 × 1~3)로 타일을 정사각형에 가깝게 배치하는 아주 단순한 레이아웃.
 *
 * RecyclerView 없이 최대 9칸만 다루므로, 화면 크기·회전에 따라 칸 크기를
 * 즉시 다시 계산하는 편이 단순하고 예측 가능하다.
 */
class TileGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewGroup(context, attrs, defStyleAttr) {

    var columns: Int = 3
        set(value) {
            val clamped = value.coerceIn(1, MAX_COLUMNS)
            if (field != clamped) {
                field = clamped
                requestLayout()
            }
        }

    var gap: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availableWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
            .coerceAtLeast(0)
        val availableHeight = (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom)
            .coerceAtLeast(0)

        val cols = columns.coerceAtLeast(1)
        val rows = if (childCount == 0) 0 else (childCount + cols - 1) / cols

        val cellByWidth = (availableWidth - gap * (cols - 1)) / cols
        val cellByHeight = if (rows > 0) (availableHeight - gap * (rows - 1)) / rows else cellByWidth
        val cell = (if (rows > 0 && availableHeight > 0) min(cellByWidth, cellByHeight) else cellByWidth)
            .coerceAtLeast(0)

        val childSpec = MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY)
        for (index in 0 until childCount) {
            getChildAt(index).measure(childSpec, childSpec)
        }

        val desiredWidth = cell * cols + gap * (cols - 1) + paddingLeft + paddingRight
        val desiredHeight = if (rows == 0) {
            paddingTop + paddingBottom
        } else {
            cell * rows + gap * (rows - 1) + paddingTop + paddingBottom
        }

        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (childCount == 0) return

        val cols = columns.coerceAtLeast(1)
        val cell = getChildAt(0).measuredWidth
        val rows = (childCount + cols - 1) / cols
        val contentWidth = cell * cols + gap * (cols - 1)
        val contentHeight = cell * rows + gap * (rows - 1)

        val startX = paddingLeft + ((width - paddingLeft - paddingRight) - contentWidth) / 2
        val startY = paddingTop + ((height - paddingTop - paddingBottom) - contentHeight) / 2

        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val row = index / cols
            val col = index % cols
            val childLeft = startX + col * (cell + gap)
            val childTop = startY + row * (cell + gap)
            child.layout(childLeft, childTop, childLeft + cell, childTop + cell)
        }
    }

    companion object {
        private const val MAX_COLUMNS = 3
    }
}
