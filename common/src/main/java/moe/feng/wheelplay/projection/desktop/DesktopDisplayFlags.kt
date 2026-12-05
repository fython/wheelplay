package moe.feng.wheelplay.projection.desktop

import android.hardware.display.DisplayManager

/** Hidden AOSP display flags, used only by the shell/root helper. Never change the main display. */
internal object DesktopDisplayFlags {
    private const val SUPPORTS_TOUCH = 1 shl 6
    private const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
    private const val SHOW_SYSTEM_DECORATIONS = 1 shl 9
    private const val TRUSTED = 1 shl 10
    private const val OWN_DISPLAY_GROUP = 1 shl 11
    private const val OWN_FOCUS = 1 shl 14

    // Match the existing trusted-display path; older systems keep the undecorated path.
    fun supportsSystemDecorations(sdk: Int) = sdk >= 33

    fun create(sdk: Int, systemDecorations: Boolean): Int {
        desktopCheck(!systemDecorations || supportsSystemDecorations(sdk), DesktopErrorCode.UNSUPPORTED_CAPABILITY) {
            "System decorations require the Android 13+ trusted-display path"
        }
        var flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            SUPPORTS_TOUCH or DESTROY_CONTENT_ON_REMOVAL
        if (sdk >= 33) flags = flags or TRUSTED or OWN_DISPLAY_GROUP
        if (sdk >= 34) flags = flags or OWN_FOCUS
        if (systemDecorations) flags = flags or SHOW_SYSTEM_DECORATIONS
        return flags
    }
}
