package com.nuvio.app.features.profiles

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AvatarAccessTest {
    @Test
    fun supporterAvatarsAreOnlyPublishedWithAccess() {
        val standard = AvatarCatalogItem(id = "standard", storagePath = "standard.png")
        val supporter = AvatarCatalogItem(
            id = "supporter-gold",
            storagePath = "gold.png",
            localImageUrl = "file:///cache/supporter-gold.png",
            memberOnly = true,
        )

        assertEquals(
            listOf(standard),
            availableAvatarCatalog(listOf(standard), listOf(supporter), hasMemberAccess = false),
        )
        assertEquals(
            listOf(standard, supporter),
            availableAvatarCatalog(listOf(standard), listOf(supporter), hasMemberAccess = true),
        )
    }

    @Test
    fun supporterAvatarUsesAuthenticatedLocalAsset() {
        val supporter = AvatarCatalogItem(
            id = "supporter-gold",
            storagePath = "private/gold.png",
            localImageUrl = "file:///cache/supporter-gold.png",
            memberOnly = true,
        )

        assertEquals("file:///cache/supporter-gold.png", avatarImageUrl(supporter))
        assertNull(avatarImageUrl(supporter.copy(localImageUrl = null)))
    }

    @Test
    fun avatarStorageUrlHandlesAbsoluteAndBlankBackend() {
        assertEquals("https://cdn.example.com/a.png", avatarStorageUrl("https://cdn.example.com/a.png"))
        assertNull(avatarStorageUrl(""))
        assertNull(avatarStorageUrl("   "))
        val backendUrl = com.nuvio.app.core.network.ServerConfigurationRepository.active.value.backendUrl.trim().trimEnd('/')
        if (backendUrl.isEmpty()) {
            assertNull(avatarStorageUrl("characters/hero.png"))
        } else {
            assertEquals(
                "$backendUrl/storage/v1/object/public/avatars/characters/hero.png",
                avatarStorageUrl("/characters/hero.png"),
            )
        }
    }

    @Test
    fun fallbackAvatarCatalogProvidesUniqueSelectableIconsAndColors() {
        assertEquals(PROFILE_COLORS.size, DefaultFallbackAvatarCatalog.size)
        assertEquals(
            DefaultFallbackAvatarCatalog.size,
            DefaultFallbackAvatarCatalog.map { it.id }.distinct().size,
        )
        assertEquals(
            DefaultFallbackAvatarCatalog.size,
            DefaultFallbackAvatarCatalog.map { it.displayName }.distinct().size,
        )
        DefaultFallbackAvatarCatalog.forEach { item ->
            assertEquals(true, item.isActive)
            assertEquals(false, item.bgColor.isNullOrBlank())
            assertEquals(false, item.displayName.startsWith("Color "))
            assertEquals(true, fallbackAvatarIcon(item.id) != null)
        }
    }
}
