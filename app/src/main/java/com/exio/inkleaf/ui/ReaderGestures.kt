package com.exio.inkleaf.ui

import android.view.ViewConfiguration
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import com.exio.inkleaf.data.ReaderPageDirection
import kotlin.math.abs

private const val MIN_ZOOM_SCALE = 1f
private const val ZOOMED_THRESHOLD = 1.01f
private const val DEFAULT_ZOOM_SCALE = 2f
private const val MAX_ZOOM_SCALE = 3f

@Stable
internal class ReaderZoomState {
    var scale by mutableFloatStateOf(MIN_ZOOM_SCALE)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    // Composition only needs the threshold. The graphics layer reads the continuous values.
    val isZoomed by computedStateOf { scale > ZOOMED_THRESHOLD }
    // A failed page still accepts navigation taps, but has no artwork to transform.
    var pageFailed by mutableStateOf(false)
    var isMultiTouchGesture by mutableStateOf(false)
        private set
    val blocksPaging: Boolean
        get() = isZoomed || isMultiTouchGesture

    fun reset() {
        scale = MIN_ZOOM_SCALE
        offset = Offset.Zero
    }

    fun toggle(size: IntSize, anchor: Offset) {
        if (isZoomed) reset() else transform(size, anchor, DEFAULT_ZOOM_SCALE, Offset.Zero)
    }

    fun beginPinch() {
        isMultiTouchGesture = true
    }

    fun endPinch() {
        isMultiTouchGesture = false
        if (!isZoomed) reset()
    }

    fun transform(size: IntSize, centroid: Offset, zoomChange: Float, panChange: Offset) {
        val nextScale = (scale * zoomChange).coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)
        // A slow pinch can grow by less than 1% per event. Snap only when it ends.
        if (!isMultiTouchGesture && nextScale <= ZOOMED_THRESHOLD) return reset()

        // Use the actual ratio so a pinch past the limit can't move a stationary anchor.
        val ratio = nextScale / scale
        val center = Offset(size.width / 2f, size.height / 2f)
        val requested = offset * ratio + (centroid - center) * (1f - ratio) + panChange
        val limit = center * (nextScale - 1f)
        scale = nextScale
        offset = Offset(
            requested.x.coerceIn(-limit.x, limit.x),
            requested.y.coerceIn(-limit.y, limit.y),
        )
    }
}

// Handle direct manipulation in one stream so adding a finger to an active pan doesn't
// restart touch slop. Run before transformable and Pager on Main, even between frames.
internal fun Modifier.readerPanZoom(zoom: ReaderZoomState?): Modifier {
    if (zoom == null) return this
    return pointerInput(zoom) {
        awaitEachGesture {
            awaitFirstDown()
            try {
                trackPanZoom(zoom)
            } finally {
                if (zoom.isMultiTouchGesture) zoom.endPinch()
            }
        }
    }
}

private suspend fun AwaitPointerEventScope.trackPanZoom(zoom: ReaderZoomState) {
    val slop = viewConfiguration.touchSlop
    var pendingZoom = 1f
    var pendingPan = Offset.Zero
    var pastSlop = false
    // The tap handler consumes the first down. Check Final only on subsequent moves.
    var event = if (currentEvent.changes.size > 1) currentEvent else awaitPointerEvent()
    while (event.changes.any { it.pressed }) {
        if (event.changes.any { it.isConsumed }) return
        if (!zoom.isMultiTouchGesture && event.changes.count { it.pressed } > 1) {
            zoom.beginPinch()
        }
        if (zoom.blocksPaging) {
            val factor = event.calculateZoom()
            val pan = event.calculatePan()
            if (!pastSlop) {
                pendingZoom *= factor
                pendingPan += pan
                val motion = abs(1f - pendingZoom) * event.calculateCentroidSize(useCurrent = false)
                pastSlop = motion > slop || (zoom.isZoomed && pendingPan.getDistance() > slop)
            }
            if (pastSlop && (factor != 1f || pan != Offset.Zero)) {
                zoom.transform(size, event.calculateCentroid(useCurrent = false), factor, pan)
            }
        }
        if (zoom.isMultiTouchGesture || pastSlop) {
            // A remaining finger must not start a page drag, even after returning to 1x.
            event.changes.forEach { it.consume() }
        } else if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) {
            // Pager already took the single-finger drag. Leave it in charge through release.
            return
        }
        event = awaitPointerEvent()
    }
}

private enum class TapZone { LEFT, CENTER, RIGHT }

private fun IntSize.tapZone(position: Offset): TapZone {
    val third = width / 3f
    return when {
        position.x < third -> TapZone.LEFT
        position.x > third * 2 -> TapZone.RIGHT
        else -> TapZone.CENTER
    }
}

/** Observe the pager after its children on Main. Never take a move from scrolling or zooming. */
private suspend fun AwaitPointerEventScope.awaitReaderTapUp(
    down: PointerInputChange,
): PointerInputChange? {
    if (down.isConsumed || currentEvent.changes.size != 1) return null
    down.consume()
    val slop = viewConfiguration.touchSlop
    while (true) {
        val change = awaitPointerEvent().changes.singleOrNull() ?: return null
        if (change.id != down.id || change.isConsumed) return null
        if (change.isOutOfBounds(size, extendedTouchPadding) ||
            (change.position - down.position).getDistanceSquared() > slop * slop
        ) return null
        if (change.changedToUp()) {
            val duration = change.uptimeMillis - down.uptimeMillis
            if (duration >= viewConfiguration.longPressTimeoutMillis) return null
            change.consume()
            return change
        }
        if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return null
    }
}

@Composable
internal fun Modifier.readerTaps(
    pagerState: PagerState,
    chapterWindow: ReaderChapterWindow<*>?,
    zoom: ReaderZoomState?,
    pageDirection: ReaderPageDirection,
    onTurnPage: (ReaderTransitionDirection) -> Unit,
    onToggleControls: () -> Unit,
): Modifier {
    val turnPage by rememberUpdatedState(onTurnPage)
    val toggleControls by rememberUpdatedState(onToggleControls)
    val doubleTapSlop = ViewConfiguration.get(LocalContext.current).scaledDoubleTapSlop.toFloat()
    val page = pagerState.currentPage
    // A page's zoom instance already identifies its revision. Preload status changes must
    // not interrupt its taps. A boundary can gain a new destination under a held finger.
    val boundaryWindow = if (zoom == null) chapterWindow else null
    return pointerInput(pagerState, page, boundaryWindow, zoom, pageDirection, doubleTapSlop) {
        awaitEachGesture {
            var down = awaitFirstDown(requireUnconsumed = false)
            val viewport = size
            val zoomed = zoom?.isZoomed == true
            fun canTap() = size == viewport && !pagerState.isScrollInProgress &&
                pagerState.currentPage == page && (zoom?.isZoomed == true) == zoomed

            var firstUp: PointerInputChange? = null
            while (canTap()) {
                val up = awaitReaderTapUp(down) ?: return@awaitEachGesture
                if (!canTap()) return@awaitEachGesture
                val zone = viewport.tapZone(up.position)
                if (!zoomed && zone != viewport.tapZone(down.position)) return@awaitEachGesture
                if (!zoomed && zone != TapZone.CENTER) {
                    // An edge tap has exactly one meaning at 1x. Don't arm a double-tap timer.
                    turnPage(readerTapTurnDirection(pageDirection, isLeftZone = zone == TapZone.LEFT))
                    return@awaitEachGesture
                }
                if (zoom == null) {
                    // Boundaries and failed pages have no image to zoom.
                    toggleControls()
                    return@awaitEachGesture
                }

                val previous = firstUp
                val timeout = viewConfiguration.doubleTapTimeoutMillis
                if (
                    previous != null &&
                        down.uptimeMillis - previous.uptimeMillis in viewConfiguration.doubleTapMinTimeMillis..timeout &&
                        (down.position - previous.position).getDistanceSquared() <= doubleTapSlop * doubleTapSlop
                ) {
                    zoom.toggle(viewport, up.position)
                    return@awaitEachGesture
                }

                // A new press supersedes a pending single tap, even when it becomes a drag/pinch.
                firstUp = up
                val next = withTimeoutOrNull(timeout) { awaitFirstDown(requireUnconsumed = false) }
                if (next == null) {
                    if (zone == TapZone.CENTER && canTap()) toggleControls()
                    return@awaitEachGesture
                }
                down = next
            }
        }
    }
}
