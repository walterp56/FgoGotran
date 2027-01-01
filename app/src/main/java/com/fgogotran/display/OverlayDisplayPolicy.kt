package com.fgogotran.display

/** Window placement is independent of the game server and the foreground test preference. */
internal object OverlayDisplayPolicy {
    const val APP_PACKAGE = "com.fgogotran"

    fun isTransientSystemUi(name: String) = name == "com.android.systemui"
    fun isNonBlockingOverlay(name: String) = name == "com.samsung.android.app.smartcapture"

    fun isAppWindow(name: String, className: CharSequence?): Boolean = when {
        name == APP_PACKAGE -> className?.toString() == "com.fgogotran.MainActivity"
        name.isBlank() || isTransientSystemUi(name) || isNonBlockingOverlay(name) -> false
        else -> true
    }
}
