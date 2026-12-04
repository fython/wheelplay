// SPDX-License-Identifier: AGPL-3.0-only
package moe.feng.wheelplay.settings

import androidx.annotation.StringRes
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.network.TeslaHttpConfig
import com.shilapi.xcertplay.web.RememberedBrowsers
import com.shilapi.xcertplay.web.WebListenSettings
import moe.feng.wheelplay.CarPlayResolutionSlot
import moe.feng.wheelplay.CarPlaySafeMargins
import com.shilapi.xcertplay.projection.ProjectionSourceIds

internal enum class SettingsCategory(
    @param:StringRes val title: Int,
    @param:StringRes val summary: Int,
) {
    SOURCE(R.string.settings_input_source, R.string.settings_input_source_summary),
    CONNECTION(R.string.settings_connection, R.string.settings_connection_summary),
    CARPLAY_DISPLAY(R.string.settings_carplay_display, R.string.settings_carplay_display_summary),
    DISPLAY(R.string.settings_display, R.string.settings_display_summary),
    AUDIO(R.string.settings_audio, R.string.settings_audio_summary),
    VEHICLE(R.string.settings_vehicle, R.string.settings_vehicle_summary),
    BROWSER(R.string.settings_browser, R.string.settings_browser_summary),
    WEB(R.string.settings_web, R.string.settings_web_summary),
    TESLA(R.string.settings_tesla, R.string.settings_tesla_summary),
    AUTHENTICATION(R.string.settings_authentication, R.string.settings_authentication_summary),
    APPLICATION(R.string.settings_application, R.string.settings_application_summary),
    HELP(R.string.settings_help, R.string.settings_help_summary);

    val carPlayOnly: Boolean
        get() = this in carPlayCategories

    companion object {
        val carPlayCategories = listOf(CONNECTION, CARPLAY_DISPLAY, VEHICLE, AUTHENTICATION)
        val indexCategories = listOf(SOURCE, DISPLAY, AUDIO, BROWSER, WEB, TESLA, APPLICATION, HELP)
    }
}

/** A selectable input source, independent of whichever source is currently running. */
internal data class SettingsInputSource(val id: String, val name: String, val summary: String)

internal enum class ChoiceSetting {
    APPEARANCE,
    DISPLAY_SIZE,
    RESOLUTION,
    FPS,
    STREAM,
    IMAGE_FORMAT,
    RECOVERY,
    AUDIO_BUFFER,
    AUDIO_OUTPUT,
    MICROPHONE,
    LOCATION,
    OFFLINE,
    WIRELESS,
    TESLA_MODE,
    CERTIFICATE,
}

internal enum class ToggleSetting {
    AUTO_CONNECT,
    AUTO_START,
    ADAPTIVE_SIZE,
    HEVC,
    RIGHT_HAND,
    NAVIGATION,
    HTTPS,
    TESLA,
}

internal enum class TextSetting {
    IMAGE_QUALITY,
    OEM_NAME,
    SSID,
    PASSWORD,
    HTTP_PORT,
    HTTPS_PORT,
    HOSTNAME,
    MDNS_HOSTNAME,
    TESLA_ADDRESS,
    HTTP_MAPPING,
    HTTPS_MAPPING,
}

internal enum class SettingsCommand {
    REFRESH_INPUT_SOURCES,
    SELECT_PHONE,
    HOTSPOT_SETTINGS,
    REQUEST_ROOT,
    RETRY_ROOT,
    ENABLE_VPN,
    SELECT_ICON,
    IMPORT_APK,
    IMPORT_FILES,
    SELECT_PEM,
    SELECT_PKCS12,
    SELECT_SIGNING_CA,
    APP_PERMISSIONS,
    BLUETOOTH_SETTINGS,
    WIRELESS_HELP,
    EXPORT_REPORT,
    UPSTREAM_PROJECT,
    SOURCE,
    DOWNLOAD,
}

/** Immutable preferences and live service status. Credentials never enter SavedStateHandle. */
internal data class SettingsState(
    val category: SettingsCategory? = null,
    val sourceId: String? = null,
    val selectedSourceId: String = ProjectionSourceIds.CARPLAY,
    val sources: List<SettingsInputSource> = emptyList(),
    val activeSourceId: String? = null,
    val activeSourceName: String? = null,
    val sourceFallback: String? = null,
    val choices: Map<ChoiceSetting, Int> = emptyMap(),
    val toggles: Map<ToggleSetting, Boolean> = emptyMap(),
    val imageQuality: Int = com.shilapi.xcertplay.web.ImageEncodingOptions.DEFAULT_QUALITY,
    val phoneName: String = "",
    val manufacturer: String = "",
    val iconPath: String? = null,
    val iconVersion: Long = 0,
    val margins: CarPlaySafeMargins? = null,
    val legacySafeArea: Boolean = false,
    val legacyMargins: CarPlaySafeMargins? = null,
    val safeAreaSlot: CarPlayResolutionSlot = CarPlayResolutionSlot.DEFAULT,
    val ssid: String = "",
    val password: String = "",
    val httpPort: Int = 8080,
    val httpsPort: Int = 8443,
    val hostname: String = "",
    val mdnsHostname: String = WebListenSettings.DEFAULT_MDNS_HOSTNAME,
    val certificateType: WebListenSettings.CertificateType =
        WebListenSettings.CertificateType.DEFAULT,
    val customCertificate: Boolean = false,
    val signingCa: Boolean = false,
    val bundledCaAvailable: Boolean = false,
    val bundledCertificate: Boolean = false,
    val navigationAvailable: Boolean = false,
    val tesla: TeslaHttpConfig = TeslaHttpConfig(),
    val browsers: List<RememberedBrowsers.Device> = emptyList(),
    val runtime: SettingsRuntime = SettingsRuntime(),
) {
    val selectedSource: SettingsInputSource? get() = sources.find { it.id == selectedSourceId }
    val routeSource: SettingsInputSource? get() = sources.find { it.id == sourceId }
    val routeKey: String get() = routeKey(category, sourceId)

    fun selected(setting: ChoiceSetting) = choices.getValue(setting)

    fun checked(setting: ToggleSetting) = toggles.getValue(setting)

    companion object {
        fun routeKey(category: SettingsCategory?, sourceId: String?): String =
            if (category == SettingsCategory.SOURCE || category?.carPlayOnly == true)
                "${sourceId ?: ProjectionSourceIds.CARPLAY}:${category.name}"
            else category?.name ?: "index"
    }
}

internal data class SettingsRuntime(
    val authenticationError: String? = null,
    val importing: Boolean = false,
    val webBusy: Boolean = false,
    val awaitingVpnConsent: Boolean = false,
    val exporting: Boolean = false,
    val rootGranted: Boolean = false,
    val rootChecking: Boolean = false,
    val rootStatus: String = "",
    val teslaStatus: String = "",
    val audioStatus: String = "",
    val microphoneStatus: String = "",
    val version: String = "",
    val fingerprint: String? = null,
)

/** The Activity executes platform operations; composables only describe UI and emit actions. */
internal class SettingsActions(
    val choice: (ChoiceSetting, Int) -> Unit,
    val toggle: (ToggleSetting, Boolean) -> Unit,
    val text: (TextSetting, String) -> String?,
    val credentials: (String, String) -> String?,
    val margins: (CarPlayResolutionSlot, CarPlaySafeMargins) -> Unit,
    val resetBranding: (Boolean) -> Unit,
    val command: (SettingsCommand) -> Unit,
    val renameBrowser: (String, String) -> Unit,
    val removeBrowser: (String?) -> Unit,
    val selectSource: (String) -> Unit = {},
)
