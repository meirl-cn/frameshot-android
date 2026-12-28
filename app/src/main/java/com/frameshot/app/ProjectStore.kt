package com.frameshot.app

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class SavedPreset(
    val id: String,
    val name: String,
    val state: EditorState,
    val favorite: Boolean = false,
)

private const val SCHEMA_VERSION = 1

private val Context.projectDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "frameshot_project_store",
)

private object StoreKeys {
    val Settings = stringPreferencesKey("settings")
    val Artworks = stringPreferencesKey("artworks")
    val Presets = stringPreferencesKey("presets")
    val LastEdit = stringPreferencesKey("last_edit")
}

/**
 * Local, atomic persistence for preferences, artwork history, custom presets and the last edit.
 * All instances share one application-scoped DataStore; complex values use compact versioned JSON.
 */
class ProjectStore(context: Context) {
    private val dataStore: DataStore<Preferences> =
        (context.applicationContext ?: context).projectDataStore

    private val safeData: Flow<Preferences> = dataStore.data.catch { error ->
        if (error is IOException) {
            emit(emptyPreferences())
        } else {
            throw error
        }
    }

    val settings: Flow<UserSettings> = safeData
        .map { preferences -> decodeSettings(preferences[StoreKeys.Settings]) }
        .distinctUntilChanged()

    val artworks: Flow<List<Artwork>> = safeData
        .map { preferences -> decodeArtworks(preferences[StoreKeys.Artworks]) }
        .distinctUntilChanged()

    val presets: Flow<List<SavedPreset>> = safeData
        .map { preferences -> decodePresets(preferences[StoreKeys.Presets]) }
        .distinctUntilChanged()

    val lastEdit: Flow<EditorState?> = safeData
        .map { preferences -> decodeLastEdit(preferences[StoreKeys.LastEdit]) }
        .distinctUntilChanged()

    suspend fun saveSettings(settings: UserSettings) {
        val encoded = encodeSettings(settings)
        dataStore.edit { preferences ->
            preferences[StoreKeys.Settings] = encoded
        }
    }

    suspend fun addArtworks(artworks: List<Artwork>) {
        if (artworks.isEmpty()) return
        dataStore.edit { preferences ->
            val existing = decodeArtworks(preferences[StoreKeys.Artworks])
            val incomingUris = artworks.mapTo(HashSet()) { it.uri }
            val merged = buildList {
                addAll(artworks.distinctBy { it.uri })
                addAll(existing.filterNot { it.uri in incomingUris })
            }
            preferences[StoreKeys.Artworks] = encodeArtworks(merged)
        }
    }

    suspend fun removeArtwork(uri: Uri) {
        pruneArtworks(setOf(uri))
    }

    internal suspend fun pruneArtworks(missingUris: Set<Uri>): Int {
        if (missingUris.isEmpty()) return 0
        val targets = missingUris.toHashSet()
        var removed = 0
        dataStore.edit { preferences ->
            val existing = decodeArtworks(preferences[StoreKeys.Artworks])
            val kept = existing.filterNot { it.uri in targets }
            removed = existing.size - kept.size
            if (removed > 0) preferences[StoreKeys.Artworks] = encodeArtworks(kept)
        }
        return removed
    }

    suspend fun savePreset(preset: SavedPreset) {
        dataStore.edit { preferences ->
            val current = decodePresets(preferences[StoreKeys.Presets])
            val existingIndex = current.indexOfFirst { it.id == preset.id }
            val updated = if (existingIndex >= 0) {
                current.toMutableList().also { it[existingIndex] = preset }
            } else {
                current + preset
            }
            preferences[StoreKeys.Presets] = encodePresets(updated)
        }
    }

    suspend fun deletePreset(id: String) {
        dataStore.edit { preferences ->
            val current = decodePresets(preferences[StoreKeys.Presets])
            val updated = current.filterNot { it.id == id }
            if (updated.size != current.size) {
                preferences[StoreKeys.Presets] = encodePresets(updated)
            }
        }
    }

    suspend fun saveLastEdit(state: EditorState) {
        val encoded = encodeState(state).apply { put("v", SCHEMA_VERSION) }.toString()
        dataStore.edit { preferences ->
            preferences[StoreKeys.LastEdit] = encoded
        }
    }
}

private fun encodeSettings(settings: UserSettings): String = JSONObject().apply {
    put("v", SCHEMA_VERSION)
    put("theme", settings.theme.name)
    put("dynamicColor", settings.dynamicColor)
    put(
        "previewGlass",
        JSONObject().apply {
            put("appearance", settings.previewGlass.appearance.name)
            put("glassDensity", settings.previewGlass.glassDensity)
            put("frostStrength", settings.previewGlass.frostStrength)
            put("highlightStrength", settings.previewGlass.highlightStrength)
            put("refractionStrength", settings.previewGlass.refractionStrength)
            put("shadowStrength", settings.previewGlass.shadowStrength)
            put("cornerRadiusDp", settings.previewGlass.cornerRadiusDp)
        },
    )
}.toString()

private fun decodeSettings(raw: String?): UserSettings {
    val fallback = UserSettings()
    if (raw.isNullOrBlank()) return fallback
    return runCatching {
        val json = JSONObject(raw)
        val glass = json.optJSONObject("previewGlass")
        val glassDefaults = fallback.previewGlass
        UserSettings(
            theme = parseEnum(json.optString("theme"), fallback.theme),
            dynamicColor = json.optBoolean("dynamicColor", fallback.dynamicColor),
            previewGlass = PreviewGlassSettings(
                appearance = parseEnum(
                    glass?.optString("appearance"),
                    glassDefaults.appearance,
                ),
                glassDensity = glass?.optDouble("glassDensity", glassDefaults.glassDensity.toDouble())
                    ?.toFloat() ?: glassDefaults.glassDensity,
                frostStrength = glass?.optDouble(
                    "frostStrength",
                    glassDefaults.frostStrength.toDouble(),
                )?.toFloat() ?: glassDefaults.frostStrength,
                highlightStrength = glass?.optDouble(
                    "highlightStrength",
                    glassDefaults.highlightStrength.toDouble(),
                )?.toFloat() ?: glassDefaults.highlightStrength,
                refractionStrength = glass?.optDouble(
                    "refractionStrength",
                    glassDefaults.refractionStrength.toDouble(),
                )?.toFloat() ?: glassDefaults.refractionStrength,
                shadowStrength = glass?.optDouble(
                    "shadowStrength",
                    glassDefaults.shadowStrength.toDouble(),
                )?.toFloat() ?: glassDefaults.shadowStrength,
                cornerRadiusDp = glass?.optDouble(
                    "cornerRadiusDp",
                    glassDefaults.cornerRadiusDp.toDouble(),
                )?.toFloat() ?: glassDefaults.cornerRadiusDp,
            ).normalized(),
        )
    }.getOrDefault(fallback)
}

private fun encodeArtworks(artworks: List<Artwork>): String = JSONObject().apply {
    put("v", SCHEMA_VERSION)
    put(
        "items",
        JSONArray().apply {
            for (artwork in artworks) {
                put(
                    JSONObject().apply {
                        put("u", artwork.uri.toString())
                        put("t", artwork.title)
                        put("w", artwork.width)
                        put("h", artwork.height)
                    },
                )
            }
        },
    )
}.toString()

private fun decodeArtworks(raw: String?): List<Artwork> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = parseItems(raw) ?: return@runCatching emptyList()
        val decoded = ArrayList<Artwork>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val uriText = item.optString("u")
            if (uriText.isBlank()) continue
            decoded += Artwork(
                uri = Uri.parse(uriText),
                title = item.optString("t", ""),
                width = item.optInt("w", 0),
                height = item.optInt("h", 0),
            )
        }
        decoded.distinctBy { it.uri }
    }.getOrDefault(emptyList())
}

private fun encodePresets(presets: List<SavedPreset>): String = JSONObject().apply {
    put("v", SCHEMA_VERSION)
    put(
        "items",
        JSONArray().apply {
            for (preset in presets) {
                put(
                    JSONObject().apply {
                        put("id", preset.id)
                        put("n", preset.name)
                        put("f", preset.favorite)
                        put("s", encodeState(preset.state))
                    },
                )
            }
        },
    )
}.toString()

private fun decodePresets(raw: String?): List<SavedPreset> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = parseItems(raw) ?: return@runCatching emptyList()
        val decoded = ArrayList<SavedPreset>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val id = item.optString("id")
            if (id.isBlank()) continue
            val stateObject = item.optJSONObject("s") ?: continue
            decoded += SavedPreset(
                id = id,
                name = item.optString("n", ""),
                state = decodeState(stateObject),
                favorite = item.optBoolean("f", false),
            )
        }
        decoded.distinctBy { it.id }
    }.getOrDefault(emptyList())
}

private fun encodeState(state: EditorState): JSONObject = JSONObject().apply {
    put("t", state.template.name)
    put("realisticFrame", state.realisticFrame)
    put("fc", state.frameColor)
    putFloat("bz", state.bezel)
    putFloat("cr", state.screenCorner)
    putFloat("bc", state.bodyCorner)
    put("ct", state.cutout.name)
    put("mt", state.material.name)
    put("bt", state.showButtons)
    putFloat("rf", state.reflection)
    put("ft", state.fit.name)
    put("bg", state.background.name)
    put("cl", state.color)
    put("g1", state.gradientStart)
    put("g2", state.gradientEnd)
    putFloat("ga", state.gradientAngle)
    putNullableString("bu", state.backgroundUri)
    putFloat("bl", state.blur)
    putFloat("bri", state.brightness)
    putFloat("sat", state.saturation)
    putFloat("gr", state.grain)
    put("rt", state.ratio.name)
    put("cw", state.canvasWidth)
    put("ch", state.canvasHeight)
    putFloat("pd", state.padding)
    putFloat("sx", state.scale)
    putFloat("ox", state.offsetX)
    putFloat("oy", state.offsetY)
    putFloat("ro", state.rotation)
    putFloat("tx", normalizedTiltDegrees(state.tiltX))
    putFloat("ty", normalizedTiltDegrees(state.tiltY))
    put("shc", state.shadowColor)
    putFloat("sho", state.shadowOpacity)
    putFloat("shb", state.shadowBlur)
    putFloat("shx", state.shadowX)
    putFloat("shy", state.shadowY)
    putNullableString("cf", state.customFrameUri)
    putFloat("sl", state.screenLeft)
    putFloat("st", state.screenTop)
    putFloat("sr", state.screenRight)
    putFloat("sb", state.screenBottom)
}

private fun decodeState(json: JSONObject): EditorState {
    val defaults = EditorState()
    val template = parseEnum(json.optString("t"), defaults.template)
    return EditorState(
        template = template,
        realisticFrame = json.optBoolean("realisticFrame", defaults.realisticFrame),
        frameColor = json.optInt("fc", defaults.frameColor),
        bezel = json.optFloat("bz", defaults.bezel),
        screenCorner = json.optFloat("cr", defaults.screenCorner),
        bodyCorner = json.optFloat("bc", defaults.bodyCorner),
        cutout = parseEnum(json.optString("ct"), template.defaultCutout),
        material = parseEnum(json.optString("mt"), defaults.material),
        showButtons = json.optBoolean("bt", defaults.showButtons),
        reflection = json.optFloat("rf", defaults.reflection),
        fit = parseEnum(json.optString("ft"), defaults.fit),
        background = parseEnum(json.optString("bg"), defaults.background),
        color = json.optInt("cl", defaults.color),
        gradientStart = json.optInt("g1", defaults.gradientStart),
        gradientEnd = json.optInt("g2", defaults.gradientEnd),
        gradientAngle = json.optFloat("ga", defaults.gradientAngle),
        backgroundUri = json.optNullableString("bu"),
        blur = json.optFloat("bl", defaults.blur),
        brightness = json.optFloat("bri", defaults.brightness),
        saturation = json.optFloat("sat", defaults.saturation),
        grain = json.optFloat("gr", defaults.grain),
        ratio = parseEnum(json.optString("rt"), defaults.ratio),
        canvasWidth = json.optInt("cw", defaults.canvasWidth),
        canvasHeight = json.optInt("ch", defaults.canvasHeight),
        padding = json.optFloat("pd", defaults.padding),
        scale = json.optFloat("sx", defaults.scale),
        offsetX = json.optFloat("ox", defaults.offsetX),
        offsetY = json.optFloat("oy", defaults.offsetY),
        rotation = json.optFloat("ro", defaults.rotation),
        tiltX = normalizedTiltDegrees(json.optFloat("tx", defaults.tiltX)),
        tiltY = normalizedTiltDegrees(json.optFloat("ty", defaults.tiltY)),
        shadowColor = json.optInt("shc", defaults.shadowColor),
        shadowOpacity = json.optFloat("sho", defaults.shadowOpacity),
        shadowBlur = json.optFloat("shb", defaults.shadowBlur),
        shadowX = json.optFloat("shx", defaults.shadowX),
        shadowY = json.optFloat("shy", defaults.shadowY),
        customFrameUri = json.optNullableString("cf"),
        screenLeft = json.optFloat("sl", defaults.screenLeft),
        screenTop = json.optFloat("st", defaults.screenTop),
        screenRight = json.optFloat("sr", defaults.screenRight),
        screenBottom = json.optFloat("sb", defaults.screenBottom),
    )
}

private fun decodeLastEdit(raw: String?): EditorState? {
    if (raw.isNullOrBlank()) return null
    return runCatching { decodeState(JSONObject(raw)) }.getOrNull()
}

private fun parseItems(raw: String): JSONArray? {
    val trimmed = raw.trimStart()
    return if (trimmed.startsWith("[")) {
        JSONArray(trimmed)
    } else {
        JSONObject(trimmed).optJSONArray("items")
    }
}

private inline fun <reified T : Enum<T>> parseEnum(raw: String?, fallback: T): T {
    if (raw.isNullOrEmpty()) return fallback
    return enumValues<T>().firstOrNull { it.name == raw } ?: fallback
}

private fun JSONObject.putFloat(key: String, value: Float) {
    if (value.isFinite()) put(key, value.toDouble()) else put(key, JSONObject.NULL)
}

private fun JSONObject.optFloat(key: String, fallback: Float): Float {
    if (!has(key) || isNull(key)) return fallback
    val value = optDouble(key, Double.NaN)
    return if (value.isFinite()) value.toFloat() else fallback
}

private fun JSONObject.putNullableString(key: String, value: String?) {
    if (value == null) put(key, JSONObject.NULL) else put(key, value)
}

private fun JSONObject.optNullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key, "")
}
