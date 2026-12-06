package com.example.features.walkthrough

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.delay

/**
 * Where the guided tour's highlights are. Each part of a screen the tour talks about is marked
 * with [tourAnchor]; its position is live while it is on screen and forgotten as soon as it
 * leaves, so a highlight can never point at a screen that is no longer shown.
 */
object TourAnchors {
    private val bounds = mutableStateMapOf<String, Rect>()

    /** The on-screen bounds of [id], or null while it isn't laid out or is scrolled out of view. */
    fun boundsOf(id: String?): Rect? = id?.let { bounds[it] }?.takeIf { it.width >= 1f && it.height >= 1f }

    internal fun update(id: String, rect: Rect) { bounds[id] = rect }
    internal fun remove(id: String) { bounds.remove(id) }
}

/** Marks this element as the tour stop anchor [id]; it is scrolled into view when its stop comes up. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tourAnchor(id: String): Modifier = composed {
    val requester = remember { BringIntoViewRequester() }
    val isCurrent = GuidedTourManager.current?.anchor == id
    LaunchedEffect(isCurrent) {
        if (isCurrent) {
            delay(120)
            runCatching { requester.bringIntoView() }
        }
    }
    DisposableEffect(id) { onDispose { TourAnchors.remove(id) } }
    this
        .bringIntoViewRequester(requester)
        .onGloballyPositioned { TourAnchors.update(id, it.boundsInRoot()) }
}

/**
 * Scrolls a lazy list until the current stop's anchor is composed (items far down a lazy list
 * don't exist until they're scrolled to), when that anchor is one of this list's [anchors].
 */
@Composable
fun TourScrollToAnchor(listState: LazyListState, anchors: Set<String>) {
    val stop = GuidedTourManager.current
    LaunchedEffect(stop?.id) {
        if (stop == null || stop.anchor !in anchors) return@LaunchedEffect
        delay(200)
        if (TourAnchors.boundsOf(stop.anchor) != null) return@LaunchedEffect
        listState.scrollToItem(0)
        var steps = 0
        while (TourAnchors.boundsOf(stop.anchor) == null && listState.canScrollForward && steps < 40) {
            val viewport = listState.layoutInfo.viewportSize.height.coerceAtLeast(400)
            listState.scrollBy(viewport * 0.6f)
            delay(60)
            steps++
        }
    }
}

/**
 * Registers this element as the first-run spotlight target for [step], and forgets it when the
 * element leaves the screen, so a tip never highlights a spot from a screen that's gone.
 */
fun Modifier.spotlightTarget(step: SpotlightStep): Modifier = composed {
    DisposableEffect(step) { onDispose { SpotlightTourManager.targetBoundsMap.remove(step) } }
    this.onGloballyPositioned { SpotlightTourManager.targetBoundsMap[step] = it.boundsInRoot() }
}
