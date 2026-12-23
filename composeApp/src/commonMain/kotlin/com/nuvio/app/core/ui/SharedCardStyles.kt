package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.settings.ThemeSettingsRepository

internal val LocalPosterCardStyleState = staticCompositionLocalOf<State<PosterCardStyleUiState>?> { null }
internal val LocalCardDepthStyleState = staticCompositionLocalOf<State<CardDepthStyleUiState>?> { null }
internal val LocalShowCatalogAccentState = staticCompositionLocalOf<State<Boolean>?> { null }

@Composable
internal fun SharedCardStylesProvider(content: @Composable () -> Unit) {
    val posterCardStyle = remember {
        PosterCardStyleRepository.ensureLoaded()
        PosterCardStyleRepository.uiState
    }.collectAsStateWithLifecycle()
    val cardDepthStyle = remember {
        CardDepthStyleRepository.ensureLoaded()
        CardDepthStyleRepository.uiState
    }.collectAsStateWithLifecycle()
    val showCatalogAccent = ThemeSettingsRepository.showCatalogAccentEnabled.collectAsStateWithLifecycle()
    CompositionLocalProvider(
        LocalPosterCardStyleState provides posterCardStyle,
        LocalCardDepthStyleState provides cardDepthStyle,
        LocalShowCatalogAccentState provides showCatalogAccent,
        content = content,
    )
}

@Composable
internal fun rememberShowCatalogAccentEnabled(): Boolean {
    val shared = LocalShowCatalogAccentState.current
    if (shared != null) return shared.value
    return ThemeSettingsRepository.showCatalogAccentEnabled.collectAsStateWithLifecycle().value
}
