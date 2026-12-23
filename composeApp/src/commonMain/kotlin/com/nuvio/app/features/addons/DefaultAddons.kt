package com.nuvio.app.features.addons

/**
 * Official starter addons seeded once on a fresh install when a profile has no installed addons.
 * Users can disable, reorder, or remove them at any time; once seeded for a profile, they are
 * never re-added automatically.
 *
 * Strictly contains metadata/catalog and subtitle providers—no pirated or scraped stream sources.
 */
internal val DefaultStarterAddonUrls: List<String> = listOf(
    "https://v3-cinemeta.strem.io/manifest.json",
    "https://opensubtitles-v3.strem.io/manifest.json",
)
