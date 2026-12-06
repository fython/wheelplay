package moe.feng.wheelplay.projection.desktop

/** Unknown visibility is not evidence of an empty display. Transitions get a brief grace period. */
internal class DesktopIdleTracker(private val delayMillis: Long = 400) {
    private var emptySince: Long? = null
    fun update(hasVisibleTask: Boolean?, now: Long): Boolean {
        if (hasVisibleTask != false) { emptySince = null; return false }
        val since = emptySince ?: now.also { emptySince = it }
        return now - since >= delayMillis
    }
}
