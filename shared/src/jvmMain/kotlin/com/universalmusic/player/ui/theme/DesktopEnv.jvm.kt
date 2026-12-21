package com.universalmusic.player.ui.theme

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

actual fun watchDesktopLook(scope: CoroutineScope): StateFlow<DesktopLook> {
    val env = StateFileWatcher(desktopEnvPath(), scope, parse = ::parseDesktopEnv).state
    // "" stands for no wallpaper: the watcher keeps its last value when parse returns null.
    val wallpaper = StateFileWatcher(wallpaperPathFile(), scope) { text -> text?.trim().orEmpty() }.state
    val frostManifest = frostStylePath()
    val nyxManifest = nyxStylePath()
    val stillwaterManifest = stillwaterStylePath()
    return combine(env, wallpaper) { skin, wall ->
        desktopLook(skin, wall?.ifEmpty { null }, frostManifest, nyxManifest, stillwaterManifest)
    }.flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.Eagerly, DesktopLook(env.value))
}

internal fun parseDesktopEnv(text: String?): Skin =
    if (text?.trim() == "folio") Skin.FOLIO else Skin.CAELESTIA

/** A shell style can be installed before the player has a matching skin. */
internal enum class WallpaperStyle(val skin: Skin?) {
    NYX(Skin.NYX),
    FROST(Skin.FROST),
    STILLWATER(null),
}

internal fun wallpaperStyle(
    wallpaper: String?,
    frostManifest: Path,
    nyxManifest: Path?,
    stillwaterManifest: Path?,
): WallpaperStyle? = when {
    wallpaper == null -> null
    nyxManifest != null && styleClaims(nyxManifest, wallpaper) -> WallpaperStyle.NYX
    styleClaims(frostManifest, wallpaper) -> WallpaperStyle.FROST
    stillwaterManifest != null && styleClaims(stillwaterManifest, wallpaper) -> WallpaperStyle.STILLWATER
    else -> null
}

internal fun desktopLook(
    env: Skin?,
    wallpaper: String?,
    frostManifest: Path,
    nyxManifest: Path? = null,
    stillwaterManifest: Path? = null,
): DesktopLook {
    val style = wallpaperStyle(wallpaper, frostManifest, nyxManifest, stillwaterManifest)
    return DesktopLook(style?.skin ?: env, wallpaper)
}

internal fun styleClaims(manifest: Path, wallpaper: String): Boolean = try {
    val root = Json.parseToJsonElement(Files.readString(manifest)) as? JsonObject
    (root?.get("wallpapers") as? JsonArray)?.any { (it as? JsonPrimitive)?.content == wallpaper } == true
} catch (_: Exception) {
    // A missing or half-written manifest means the style is not active.
    false
}

internal fun desktopEnvPath(): Path = caelestiaStatePath("KAINOS_DESKTOP_ENV_FILE", "desktop-env")

internal fun wallpaperPathFile(): Path = caelestiaStatePath("KAINOS_WALLPAPER_PATH_FILE", "wallpaper/path.txt")

internal fun frostStylePath(
    environment: (String) -> String? = System::getenv,
    home: String = System.getProperty("user.home"),
): Path = styleManifestPath("KAINOS_FROST_STYLE_FILE", "frost", environment, home)

internal fun nyxStylePath(
    environment: (String) -> String? = System::getenv,
    home: String = System.getProperty("user.home"),
): Path = styleManifestPath("KAINOS_NYX_STYLE_FILE", "nyx", environment, home)

internal fun stillwaterStylePath(
    environment: (String) -> String? = System::getenv,
    home: String = System.getProperty("user.home"),
): Path = styleManifestPath("KAINOS_STILLWATER_STYLE_FILE", "stillwater", environment, home)

private fun styleManifestPath(
    overrideVariable: String,
    styleId: String,
    environment: (String) -> String?,
    home: String,
): Path = environment(overrideVariable)?.takeIf { it.isNotBlank() }?.let(Path::of)
    ?: (environment("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of) ?: Path.of(home, ".config"))
        .resolve("quickshell/caelestia/modules/styles/$styleId/style.json")

internal fun caelestiaStatePath(
    overrideVariable: String,
    filename: String,
    environment: (String) -> String? = System::getenv,
    home: String = System.getProperty("user.home"),
): Path = environment(overrideVariable)?.takeIf { it.isNotBlank() }?.let(Path::of)
    ?: (environment("XDG_STATE_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of)
        ?: Path.of(home, ".local", "state")).resolve("caelestia").resolve(filename)
