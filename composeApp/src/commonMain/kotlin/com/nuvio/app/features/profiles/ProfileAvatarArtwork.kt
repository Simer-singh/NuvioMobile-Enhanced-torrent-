package com.nuvio.app.features.profiles

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Theaters
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import com.nuvio.app.core.ui.NuvioAsyncImage

private data class BuiltInAvatarPreset(
    val id: String,
    val displayName: String,
    val colorHex: String,
    val icon: ImageVector,
)

private val BuiltInAvatarPresets: List<BuiltInAvatarPreset> = listOf(
    BuiltInAvatarPreset("local_color_1", "Cinema", PROFILE_COLORS[0], Icons.Rounded.Movie),
    BuiltInAvatarPreset("local_color_2", "Theater", PROFILE_COLORS[1], Icons.Rounded.Theaters),
    BuiltInAvatarPreset("local_color_3", "Screen", PROFILE_COLORS[2], Icons.Rounded.Tv),
    BuiltInAvatarPreset("local_color_4", "Star", PROFILE_COLORS[3], Icons.Rounded.Star),
    BuiltInAvatarPreset("local_color_5", "Spark", PROFILE_COLORS[4], Icons.Rounded.AutoAwesome),
    BuiltInAvatarPreset("local_color_6", "Explorer", PROFILE_COLORS[5], Icons.Rounded.TravelExplore),
    BuiltInAvatarPreset("local_color_7", "Live", PROFILE_COLORS[6], Icons.Rounded.LiveTv),
    BuiltInAvatarPreset("local_color_8", "Globe", PROFILE_COLORS[7], Icons.Rounded.Public),
    BuiltInAvatarPreset("local_color_9", "Music", PROFILE_COLORS[8], Icons.Rounded.Album),
    BuiltInAvatarPreset("local_color_10", "Heart", PROFILE_COLORS[9], Icons.Rounded.Favorite),
    BuiltInAvatarPreset("local_color_11", "Library", PROFILE_COLORS[10], Icons.Rounded.VideoLibrary),
    BuiltInAvatarPreset("local_color_12", "Sports", PROFILE_COLORS[11], Icons.Rounded.SportsSoccer),
    BuiltInAvatarPreset("local_color_13", "Collector", PROFILE_COLORS[12], Icons.Rounded.CollectionsBookmark),
    BuiltInAvatarPreset("local_color_14", "Sunny", PROFILE_COLORS[13], Icons.Rounded.LightMode),
    BuiltInAvatarPreset("local_color_15", "Player", PROFILE_COLORS[14], Icons.Rounded.PlayArrow),
    BuiltInAvatarPreset("local_color_16", "Classic", PROFILE_COLORS[15], Icons.Rounded.Person),
)

private val BuiltInAvatarIconById: Map<String, ImageVector> =
    BuiltInAvatarPresets.associate { it.id to it.icon }

internal val DefaultFallbackAvatarCatalog: List<AvatarCatalogItem> =
    BuiltInAvatarPresets.mapIndexed { index, preset ->
        AvatarCatalogItem(
            id = preset.id,
            displayName = preset.displayName,
            storagePath = "",
            category = "built_in",
            sortOrder = index,
            isActive = true,
            bgColor = preset.colorHex,
        )
    }

internal fun fallbackAvatarIcon(avatarId: String?): ImageVector? =
    avatarId?.let(BuiltInAvatarIconById::get)

internal fun avatarForegroundTint(background: Color): Color =
    if (background.luminance() > 0.55f) Color(0xFF141414) else Color.White

@Composable
internal fun ProfileAvatarGraphic(
    imageUrl: String?,
    contentDescription: String,
    avatarId: String?,
    fallbackName: String,
    backgroundColor: Color,
    iconSize: Dp,
    initialFontSize: TextUnit? = null,
    initialTint: Color = avatarForegroundTint(backgroundColor),
    iconTint: Color = avatarForegroundTint(backgroundColor),
    imageModifier: Modifier = Modifier.fillMaxSize(),
    animateIfPossible: Boolean = true,
) {
    var loadFailed by remember(imageUrl) { mutableStateOf(false) }
    val builtInIcon = fallbackAvatarIcon(avatarId)

    when {
        !imageUrl.isNullOrBlank() && !loadFailed -> {
            NuvioAsyncImage(
                imageUrl = imageUrl,
                contentDescription = contentDescription,
                modifier = imageModifier,
                contentScale = ContentScale.Crop,
                animateIfPossible = animateIfPossible,
                onError = { loadFailed = true },
            )
        }
        builtInIcon != null -> {
            Icon(
                imageVector = builtInIcon,
                contentDescription = contentDescription.takeIf { it.isNotBlank() },
                tint = iconTint,
                modifier = Modifier.size(iconSize),
            )
        }
        fallbackName.isNotBlank() -> {
            Text(
                text = fallbackName.trim().take(1).uppercase(),
                style = if (initialFontSize != null) {
                    MaterialTheme.typography.headlineMedium.copy(fontSize = initialFontSize)
                } else {
                    MaterialTheme.typography.headlineLarge
                },
                color = initialTint,
                fontWeight = FontWeight.Bold,
            )
        }
        else -> {
            Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = contentDescription.takeIf { it.isNotBlank() },
                tint = iconTint,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}
