package com.maloy.muzza.ui.utils

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection

fun <T> switchFilter(
    current: T,
    filterOrder: List<T>,
    direction: Int,
    onFilterChange: (T) -> Unit
) {
    val currentIndex = filterOrder.indexOf(current)
    if (currentIndex == -1) return
    val newIndex = (currentIndex + direction).coerceIn(0, filterOrder.size - 1)
    if (newIndex != currentIndex) {
        onFilterChange(filterOrder[newIndex])
    }
}

/**
 * Detects a horizontal swipe and reports its direction: -1 for a swipe to the right (previous
 * filter) and 1 for a swipe to the left (next filter).
 *
 * Gestures that start inside the system gesture insets are ignored so that the edge swipes used
 * for (predictive) back navigation never also switch the filter.
 */
@Composable
fun Modifier.filterSwipe(onSwipe: (direction: Int) -> Unit): Modifier {
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    val gestureInsets = WindowInsets.systemGestures
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    var downX by remember { mutableFloatStateOf(0f) }
    return this
        .pointerInput(Unit) {
            awaitEachGesture {
                downX = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial
                ).position.x
            }
        }
        .pointerInput(Unit) {
            var totalDrag = 0f
            var startsInGestureArea = false
            detectHorizontalDragGestures(
                onDragStart = {
                    totalDrag = 0f
                    val left = gestureInsets.getLeft(density, layoutDirection)
                    val right = gestureInsets.getRight(density, layoutDirection)
                    startsInGestureArea = downX <= left || downX >= size.width - right
                },
                onDragCancel = { totalDrag = 0f },
                onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount },
                onDragEnd = {
                    val threshold = 100f
                    if (!startsInGestureArea) {
                        when {
                            totalDrag > threshold -> currentOnSwipe(-1)
                            totalDrag < -threshold -> currentOnSwipe(1)
                        }
                    }
                    totalDrag = 0f
                }
            )
        }
}
