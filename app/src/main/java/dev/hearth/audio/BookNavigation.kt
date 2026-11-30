package dev.hearth.audio

import androidx.compose.animation.*
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

internal data class BookPage(val screen: String, val bookId: String? = null) {
    fun showsPlayerFor(id: String) = screen == "Player" && bookId == id
}

internal enum class CoverSource { Library, MiniPlayer }

internal data class CoverFlight(val bookId: String, val source: CoverSource)

private const val TravelMillis = 360
private val LocalCoverModifier = staticCompositionLocalOf<@Composable (CoverFlight) -> Modifier> { { Modifier } }

@Composable
internal fun coverTransition(bookId: String, source: CoverSource) = LocalCoverModifier.current(CoverFlight(bookId, source))

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun BookNavigation(page: BookPage, flight: CoverFlight?, miniPlayerHeight: Int, content: @Composable (BookPage, Modifier, Modifier) -> Unit) {
    val density = LocalDensity.current
    val barHeight = miniPlayerHeight.takeIf { it > 0 } ?: (with(density) { 80.dp.roundToPx() } + WindowInsets.navigationBars.getBottom(density))
    SharedTransitionLayout {
        val navigation = updateTransition(page, label = "Book navigation")
        val settled = navigation.currentState == navigation.targetState
        navigation.AnimatedContent(transitionSpec = {
            when {
                flight == null -> EnterTransition.None togetherWith ExitTransition.None
                flight.source == CoverSource.Library ->
                    fadeIn(tween(TravelMillis)) togetherWith fadeOut(tween(TravelMillis))
                targetState.showsPlayerFor(flight.bookId) ->
                    (slideInVertically(tween(TravelMillis)) { it - barHeight } + fadeIn(tween(90))) togetherWith
                        ExitTransition.KeepUntilTransitionsFinished
                else -> EnterTransition.None togetherWith
                    (slideOutVertically(tween(TravelMillis)) { it - barHeight } + fadeOut(tween(90, TravelMillis - 90)))
            }.apply {
                targetContentZIndex = when {
                    flight == null -> 0f
                    targetState.showsPlayerFor(flight.bookId) -> 1f
                    else -> -1f
                }
            }
        }) { visiblePage ->
            // A shared cover escapes the scrolling viewport. Keep the bars that obscure it above it.
            val movingLibraryCover = !settled && flight?.source == CoverSource.Library
            val barOverlay = if (movingLibraryCover) {
                Modifier.renderInSharedTransitionScopeOverlay(zIndexInOverlay = 1f, renderInOverlay = { true })
            } else Modifier
            val libraryHeader = if (movingLibraryCover && visiblePage.screen == "Library") {
                barOverlay.animateEnterExit(enter = fadeIn(tween(TravelMillis)), exit = fadeOut(tween(TravelMillis)))
            } else Modifier
            val visibility = this
            CompositionLocalProvider(LocalCoverModifier provides { cover ->
                // Register idle covers so even the first tap has measured starting bounds.
                if (settled || cover == flight) {
                    Modifier.sharedElement(rememberSharedContentState(cover), visibility,
                        boundsTransform = { _, _ -> tween(TravelMillis) })
                } else Modifier
            }) { content(visiblePage, libraryHeader, barOverlay) }
        }
    }
}
