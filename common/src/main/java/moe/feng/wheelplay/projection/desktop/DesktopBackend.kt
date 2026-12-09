package moe.feng.wheelplay.projection.desktop

import com.shilapi.xcertplay.projection.ProjectionSourceIds
import android.view.Surface
import com.shilapi.xcertplay.projection.ProjectionContact
import com.shilapi.xcertplay.projection.ProjectionCapabilities
import com.shilapi.xcertplay.projection.SourceAvailability
import com.shilapi.xcertplay.projection.ProjectionStartup
import java.util.concurrent.CompletableFuture

/** Platform-only port; the shared projection API never depends on Shizuku or Binder. */
internal interface DesktopBackend {
    fun probe(): SourceAvailability
    fun connect(): CompletableFuture<DesktopConnection>
    fun connect(startup: ProjectionStartup): CompletableFuture<DesktopConnection> { startup.checkActive(); return connect() }
}

internal interface DesktopConnection : AutoCloseable {
    val uid: Int
    val capabilities: ProjectionCapabilities
    val supportsResize: Boolean get() = false
    val supportsAppLaunch: Boolean get() = false
    fun launchApp(component: String): Unit =
        throw DesktopException(DesktopErrorCode.UNSUPPORTED_CAPABILITY, "App launching was not negotiated")
    fun start(surface: Surface, component: String, config: DesktopDisplayConfig, systemDecorations: Boolean = false): DesktopDisplayInfo
    fun resize(surface: Surface, config: DesktopDisplayConfig): DesktopDisplayInfo =
        throw DesktopException(DesktopErrorCode.UNSUPPORTED_CAPABILITY, "Display resizing was not negotiated")
    fun touch(contacts: List<ProjectionContact>)
    fun cancelInput()
    fun back()
    /** Also renews the helper's watchdog; rejects unexpected rotation/size changes. */
    fun healthy(): DesktopSessionState
    fun state(): DesktopSessionState
    /** Stop producer, confirm release, then unbind/terminate the helper. */
    override fun close()
}

internal object DesktopProtocol {
    const val VERSION = 11
    const val LAYOUT = 1
    const val SOURCE_ID = ProjectionSourceIds.ANDROID_DESKTOP
}
