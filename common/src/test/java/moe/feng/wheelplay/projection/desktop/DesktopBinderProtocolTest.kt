package moe.feng.wheelplay.projection.desktop

import android.graphics.SurfaceTexture
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.RemoteException
import android.view.Surface
import com.shilapi.xcertplay.projection.ProjectionContact
import com.shilapi.xcertplay.projection.ProjectionCleanupException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exercise generated AIDL proxy/stub marshalling instead of local-interface shortcuts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DesktopBinderProtocolTest {
    private class Helper : IDesktopService.Stub() {
        var offered = DesktopFeatures.SERVICE_SUPPORTED
        var status = DesktopStatus.OK
        var config: DesktopDisplayConfig? = null
        var actual: DesktopDisplayInfo? = null
        var enabled = 0L
        var healthCalls = 0
        var omitState = false
        var frame: DesktopTouchFrame? = null
        var omitStatus = false
        var backCalls = 0
        var resizeCalls = 0
        var launched: String? = null
        var rewriteResize: (DesktopSessionState) -> Unit = {}
        var inputEpoch = 0
        var touchFlags = 0
        var touchReplyWasNull = false
        var phase = DesktopSessionState.RUNNING
        var failure: DesktopStatus? = null
        var onDestroy: () -> Unit = {}
        val lifecycle = mutableListOf<String>()
        override fun hello(version: Int, hostFeatures: Long, requiredFeatures: Long): DesktopHandshakeResult {
            val enabled = offered and hostFeatures
            val serviceInfo = DesktopNegotiation.negotiate(version = version, requested = enabled, helperUid = 2000, required = requiredFeatures)
                .apply { supportedFeatures = offered }
            return DesktopHandshakeResult().apply {
                status = if (omitStatus) null else this@Helper.status
                info = if (this@Helper.status.code == 0) serviceInfo else null
            }
        }
        override fun start(token: String, owner: IBinder, surface: Surface, request: DesktopStartConfig): DesktopStartResult {
            config = DesktopDisplayConfig(request.width, request.height, request.dpi)
            return DesktopStartResult().apply {
                status = if (omitStatus) null else this@Helper.status
                display = DesktopDisplayInfo().apply { displayId = 42; width = request.width; height = request.height; dpi = request.dpi; layoutRevision = 1 }
                enabledFeatures = request.enabledWithin(offered)
                actual = display
                enabled = enabledFeatures
            }
        }
        override fun touch(token: String, frame: DesktopTouchFrame) { this.frame = frame }
        override fun resize(token: String, layout: Int, inputEpoch: Int, surface: Surface, width: Int, height: Int, dpi: Int): DesktopStateResult {
            resizeCalls++
            assertEquals(actual!!.layoutRevision, layout)
            assertEquals(this.inputEpoch + 1, inputEpoch)
            this.inputEpoch = inputEpoch
            config = DesktopDisplayConfig(width, height, dpi)
            actual = DesktopDisplayInfo().apply {
                displayId = 42; this.width = width; this.height = height; this.dpi = config!!.dpi; layoutRevision = layout + 1
            }
            return snapshot().also { it.state?.let(rewriteResize) }
        }
        override fun launchApp(token: String, layout: Int, inputEpoch: Int, component: String): DesktopStatus {
            assertEquals(actual!!.layoutRevision, layout)
            assertEquals(this.inputEpoch + 1, inputEpoch)
            this.inputEpoch = inputEpoch
            launched = component
            return status
        }
        override fun back(token: String, layout: Int, inputEpoch: Int): DesktopStatus {
            assertEquals(this.inputEpoch + 1, inputEpoch)
            this.inputEpoch = inputEpoch
            backCalls++; return status
        }
        private fun snapshot() = DesktopStateResult().apply {
            status = if (omitStatus) null else this@Helper.status
            state = if (omitState) null else DesktopSessionState().apply {
                phase = this@Helper.phase; enabledFeatures = enabled
                failure = this@Helper.failure
                inputEpoch = this@Helper.inputEpoch; display = actual
            }
        }
        override fun healthy(token: String, layout: Int): DesktopStateResult {
            actual?.let { assertEquals(it.layoutRevision, layout) }
            healthCalls++; return snapshot()
        }
        override fun getState(token: String) = snapshot()
        override fun cancelInput(token: String, layout: Int, inputEpoch: Int): DesktopStatus {
            assertEquals(this.inputEpoch + 1, inputEpoch); this.inputEpoch = inputEpoch; return status
        }
        override fun stop(token: String): DesktopStatus { lifecycle += "stop"; return status }
        override fun destroy() { lifecycle += "destroy"; onDestroy() }
    }

    private class RemoteHelper(private val helper: Helper) : IBinder by Binder() {
        private var alive = true
        private var recipient: IBinder.DeathRecipient? = null
        override fun queryLocalInterface(descriptor: String): IInterface? = null
        override fun isBinderAlive() = alive
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { this.recipient = recipient }
        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean {
            this.recipient = null
            return true
        }
        override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int) = helper.transact(code, data, reply, flags)
        fun die() { alive = false; recipient?.binderDied() }
    }

    @Test fun deadHelperStillReleasesConnectionWhenShizukuUnbindFails() {
        val helper = Helper()
        val remote = RemoteHelper(helper)
        helper.onDestroy = remote::die
        var unbindCalls = 0
        val connection = ShizukuDesktopBackend.Connection(IDesktopService.Stub.asInterface(remote), {
            unbindCalls++
            throw RemoteException("Shizuku has stopped")
        }).apply { handshake() }
        val surface = Surface(SurfaceTexture(0))
        try {
            connection.start(surface, "app/.Main", DesktopDisplayConfig())
            connection.close()
            connection.close()
            assertEquals(listOf("stop", "destroy"), helper.lifecycle)
            assertEquals(1, unbindCalls)
            assertThrows(IllegalStateException::class.java) { connection.touch(emptyList()) }
        } finally { surface.release() }
    }

    @Test fun helperDeathBeforeStopDoesNotCallItsDeadBinder() {
        val helper = Helper()
        val remote = RemoteHelper(helper)
        var unbindCalls = 0
        val connection = ShizukuDesktopBackend.Connection(IDesktopService.Stub.asInterface(remote), { unbindCalls++ }).apply { handshake() }
        remote.die()
        connection.close()
        assertTrue(helper.lifecycle.isEmpty())
        assertEquals(1, unbindCalls)
    }

    @Test fun failedUnbindCannotConfirmCleanupWhileTheHelperIsAlive() {
        val helper = Helper()
        val remote = RemoteHelper(helper)
        val unbindFailure = RemoteException("Shizuku has stopped")
        val connection = ShizukuDesktopBackend.Connection(IDesktopService.Stub.asInterface(remote), { throw unbindFailure })
            .apply { handshake() }
        try {
            val failure = assertThrows(ProjectionCleanupException::class.java) { connection.close() }
            assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { it === unbindFailure })
        } finally {
            remote.die()
            connection.close()
        }
    }

    @Test fun rejectedStopStillDestroysHelperBeforeConnectionCloses() {
        val helper = Helper()
        val remote = RemoteHelper(helper)
        helper.onDestroy = remote::die
        val connection = ShizukuDesktopBackend.Connection(IDesktopService.Stub.asInterface(remote), {}).apply { handshake() }
        val surface = Surface(SurfaceTexture(0))
        try {
            connection.start(surface, "app/.Main", DesktopDisplayConfig())
            helper.status = DesktopStatus(DesktopErrorCode.CLEANUP_FAILED.wire, "Display release failed")
            connection.close()
            assertEquals(listOf("stop", "destroy"), helper.lifecycle)
        } finally { surface.release() }
    }

    @Test fun failedHealthSnapshotRetainsTheHelperFailureCodeAndDiagnostic() {
        val helper = Helper()
        val connection = connect(helper)
        val surface = Surface(SurfaceTexture(0))
        try {
            connection.start(surface, "app/.Main", DesktopDisplayConfig())
            helper.phase = DesktopSessionState.FAILED
            helper.failure = DesktopStatus(DesktopErrorCode.INPUT_FAILED.wire, "Device rejected display-directed input")
            val failure = assertThrows(DesktopException::class.java) { connection.healthy() }
            assertEquals(DesktopErrorCode.INPUT_FAILED, failure.category)
            assertEquals(helper.failure!!.diagnostic, failure.diagnostic)
            // A diagnostic query can still inspect the terminal snapshot without renewing health.
            assertEquals(DesktopSessionState.FAILED, connection.state().phase)
        } finally { surface.release() }
    }

    private fun connect(helper: Helper, sessionFeatures: Long = DesktopFeatures.HOST_SUPPORTED): ShizukuDesktopBackend.Connection {
        val remote = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == IBinder.FIRST_CALL_TRANSACTION + 2) {
                    helper.touchFlags = flags
                    helper.touchReplyWasNull = reply == null
                }
                return helper.asBinder().transact(code, data, reply, flags)
            }
        }
        val proxy = IDesktopService.Stub.asInterface(remote)
        assertNotSame(helper, proxy)
        return ShizukuDesktopBackend.Connection(proxy, {}, sessionFeatures = sessionFeatures).apply { handshake() }
    }

    @Test fun systemDecorationsAreOptInAndRequiredOnlyWhenRequested() {
        val surface = Surface(SurfaceTexture(0))
        try {
            for (show in listOf(false, true)) {
                val helper = Helper()
                val connection = connect(helper)
                connection.start(surface, "test.app/.Main", DesktopDisplayConfig(), systemDecorations = show)
                assertEquals(show, helper.enabled and DesktopFeatures.SYSTEM_DECORATIONS != 0L)
                connection.resize(surface, DesktopDisplayConfig(1080, 1920, 160))
                assertEquals(show, connection.healthy().enabledFeatures and DesktopFeatures.SYSTEM_DECORATIONS != 0L)
            }
            val old = Helper().apply { offered = offered and DesktopFeatures.SYSTEM_DECORATIONS.inv() }
            val connection = connect(old)
            assertEquals(DesktopErrorCode.UNSUPPORTED_CAPABILITY, assertThrows(DesktopException::class.java) {
                connection.start(surface, "test.app/.Main", DesktopDisplayConfig(), systemDecorations = true)
            }.category)
            assertNull(old.config) // Reject before starting a display instead of silently ignoring the setting.
            connection.start(surface, "test.app/.Main", DesktopDisplayConfig())
            assertEquals(0L, old.enabled and DesktopFeatures.SYSTEM_DECORATIONS)
        } finally { surface.release() }
    }

    @Test fun generatedProxyTransportsHandshakeDisplaySettingsTouchAndCodedFailures() {
        val helper = Helper()
        val connection = connect(helper)
        assertEquals(2000, connection.uid)
        assertEquals(10, connection.capabilities.maxTouchContacts)
        assertTrue(connection.capabilities.backButton)
        val surface = Surface(SurfaceTexture(0))
        try {
            val config = DesktopDisplayConfig(1080, 1920, 320)
            assertEquals(42, connection.start(surface, "test.app/.Main", config).displayId)
            assertEquals(config, helper.config)
            connection.touch(listOf(ProjectionContact(7, .25, .75, false)))
            assertEquals(0, helper.frame!!.inputEpoch)
            assertEquals(IBinder.FLAG_ONEWAY, helper.touchFlags and IBinder.FLAG_ONEWAY)
            assertTrue(helper.touchReplyWasNull)
            assertArrayEquals(intArrayOf(7), helper.frame!!.ids)
            assertArrayEquals(floatArrayOf(.25f), helper.frame!!.xs, 0f)
            assertArrayEquals(booleanArrayOf(false), helper.frame!!.down)
            connection.back(); assertEquals(1, helper.backCalls)
            connection.touch(emptyList()); assertEquals(1, helper.frame!!.inputEpoch)
            connection.back(); connection.touch(emptyList())
            assertEquals(2, helper.frame!!.inputEpoch)
            assertEquals(DesktopSessionState.RUNNING, connection.healthy().phase)
            helper.status = DesktopStatus(DesktopErrorCode.LAYOUT_CHANGED.wire, "expected 1080x1920; received 1920x1080")
            val error = assertThrows(DesktopException::class.java) { connection.healthy() }
            assertEquals(DesktopErrorCode.LAYOUT_CHANGED, error.category)
            assertEquals(helper.status.diagnostic, error.diagnostic)
            helper.status = DesktopStatus(9001, "future helper failure")
            connection.touch(emptyList()) // No per-frame business failure is returned.
            assertEquals(9001, assertThrows(DesktopException::class.java) { connection.healthy() }.code)
        } finally { surface.release() }
    }

    @Test fun cancellationAdvancesEpochWithoutBackAndStateQueryDoesNotSendHeartbeat() {
        val helper = Helper(); val connection = connect(helper)
        val surface = Surface(SurfaceTexture(0))
        try {
            connection.start(surface, "app/.Main", DesktopDisplayConfig())
            connection.cancelInput(); connection.touch(emptyList())
            assertEquals(1, helper.frame!!.inputEpoch); assertEquals(0, helper.backCalls)
            val state = connection.state()
            assertEquals(1, state.inputEpoch); assertEquals(0, helper.healthCalls)
            connection.healthy(); assertEquals(1, helper.healthCalls)
            helper.omitState = true
            assertEquals(DesktopErrorCode.PROTOCOL_MISMATCH, assertThrows(DesktopException::class.java) { connection.state() }.category)
        } finally { surface.release() }
    }

    @Test fun perSessionReadOnlyDowngradeControlsActualCapabilities() {
        val helper = Helper(); val connection = connect(helper, sessionFeatures = DesktopFeatures.REQUIRED)
        assertTrue(connection.capabilities.backButton)
        val surface = Surface(SurfaceTexture(0))
        try {
            connection.start(surface, "app/.Main", DesktopDisplayConfig())
            assertFalse(connection.capabilities.backButton); assertEquals(0, connection.capabilities.maxTouchContacts)
            connection.cancelInput() // Unconditional lifecycle command also works for read-only sessions.
            assertEquals(1, connection.healthy().inputEpoch)
            assertThrows(DesktopException::class.java) { connection.back() }
            assertThrows(DesktopException::class.java) { connection.touch(emptyList()) }
        } finally { surface.release() }
    }

    @Test fun negotiatedReadOnlyHelperDoesNotReceiveTouchOrBack() {
        val helper = Helper().apply { offered = DesktopFeatures.REQUIRED }
        val connection = connect(helper)
        assertEquals(0, connection.capabilities.maxTouchContacts)
        assertFalse(connection.capabilities.backButton)
        assertEquals(DesktopErrorCode.UNSUPPORTED_CAPABILITY, assertThrows(DesktopException::class.java) {
            connection.touch(listOf(ProjectionContact(0, .5, .5, true)))
        }.category)
        assertThrows(DesktopException::class.java) { connection.back() }
        assertNull(helper.frame); assertEquals(0, helper.backCalls)
    }

    @Test fun rejectedHandshakeRetainsErrorCodeAndDiagnosticAcrossBinder() {
        val helper = Helper().apply { status = DesktopStatus(DesktopErrorCode.PROTOCOL_MISMATCH.wire, "incompatible helper") }
        val error = assertThrows(DesktopException::class.java) { connect(helper) }
        assertEquals(DesktopErrorCode.PROTOCOL_MISMATCH, error.category)
        assertEquals("incompatible helper", error.diagnostic)
    }

    @Test fun missingStructuredStatusIsRejectedForHandshakeAndStart() {
        assertEquals(DesktopErrorCode.PROTOCOL_MISMATCH, assertThrows(DesktopException::class.java) {
            connect(Helper().apply { omitStatus = true })
        }.category)
        val helper = Helper()
        val connection = connect(helper)
        helper.omitStatus = true
        val surface = Surface(SurfaceTexture(0))
        try {
            assertEquals(DesktopErrorCode.PROTOCOL_MISMATCH, assertThrows(DesktopException::class.java) {
                connection.start(surface, "test.app/.Main", DesktopDisplayConfig())
            }.category)
        } finally { surface.release() }
    }

    @Test fun appSwitchUsesExistingDisplayAndFailedLaunchStillAdvancesInputEpoch() {
        val helper = Helper(); val connection = connect(helper)
        val surface = Surface(SurfaceTexture(0))
        try {
            connection.start(surface, "app/.Main", DesktopDisplayConfig())
            val display = connection.state().display
            assertTrue(connection.supportsAppLaunch)
            connection.launchApp("other/.Main")
            assertEquals("other/.Main", helper.launched)
            assertEquals(display, connection.healthy().display)
            assertEquals(1, connection.state().inputEpoch)
            helper.status = DesktopStatus(DesktopErrorCode.APP_UNAVAILABLE.wire, "Unavailable")
            assertEquals(DesktopErrorCode.APP_UNAVAILABLE, assertThrows(DesktopException::class.java) {
                connection.launchApp("missing/.Main")
            }.category)
            helper.status = DesktopStatus.OK
            connection.touch(emptyList())
            assertEquals(2, helper.frame!!.inputEpoch)
            assertEquals(2, connection.healthy().inputEpoch)
            connection.resize(surface, DesktopDisplayConfig(1920, 1080))
            connection.launchApp("app/.Main")
            assertEquals(4, connection.healthy().inputEpoch)
            assertEquals(42, connection.state().display!!.displayId)
        } finally { surface.release() }
    }

    @Test fun appSwitchRejectsMissingCapabilityBeforeSending() {
        val helper = Helper(); val connection = connect(helper, DesktopFeatures.REQUIRED)
        val surface = Surface(SurfaceTexture(0))
        try {
            connection.start(surface, "app/.Main", DesktopDisplayConfig())
            assertFalse(connection.supportsAppLaunch)
            assertThrows(DesktopException::class.java) { connection.launchApp("other/.Main") }
            assertNull(helper.launched)
            assertEquals(0, helper.inputEpoch)
        } finally { surface.release() }
    }

    @Test fun resizeChangesDpiAndAdvancesBothInputAndLayoutAcrossGeneratedBinder() {
        val helper = Helper(); val connection = connect(helper)
        val first = Surface(SurfaceTexture(0)); val second = Surface(SurfaceTexture(0))
        try {
            assertTrue(connection.supportsResize)
            connection.start(first, "app/.Main", DesktopDisplayConfig(1280, 720, 240))
            val resized = connection.resize(second, DesktopDisplayConfig(1920, 1080, 320))
            assertEquals(42, resized.displayId); assertEquals(2, resized.layoutRevision)
            assertEquals(320, resized.dpi); assertEquals(1920, resized.width)
            connection.touch(listOf(ProjectionContact(0, 1.0, 1.0, true)))
            assertEquals(2, helper.frame!!.layout); assertEquals(1, helper.frame!!.inputEpoch)
            connection.back(); connection.cancelInput()
            assertEquals(3, connection.healthy().inputEpoch)
            assertEquals(resized, connection.state().display)
        } finally { first.release(); second.release() }
    }

    @Test fun resizeRejectsMissingCapabilityBeforeSending() {
        val helper = Helper(); val connection = connect(helper, DesktopFeatures.REQUIRED)
        val surface = Surface(SurfaceTexture(0))
        try {
            connection.start(surface, "app/.Main", DesktopDisplayConfig())
            assertFalse(connection.supportsResize)
            assertEquals(DesktopErrorCode.UNSUPPORTED_CAPABILITY, assertThrows(DesktopException::class.java) {
                connection.resize(surface, DesktopDisplayConfig(1920, 1080))
            }.category)
            assertEquals(0, helper.resizeCalls)
        } finally { surface.release() }
    }

    @Test fun resizeRejectsUnconfirmedLayoutEpochDisplayAndMissingState() {
        val changes: List<(DesktopSessionState) -> Unit> = listOf(
            { it.display!!.displayId = 43 }, { it.display!!.layoutRevision = 1 },
            { it.display!!.width = 1280 }, { it.display!!.dpi = 240 },
            { it.inputEpoch = 0 }, { it.phase = DesktopSessionState.FAILED }, { it.display = null },
        )
        val surface = Surface(SurfaceTexture(0))
        try {
            for (change in changes) {
                val helper = Helper(); val connection = connect(helper)
                connection.start(surface, "app/.Main", DesktopDisplayConfig())
                helper.rewriteResize = change
                assertThrows(DesktopException::class.java) { connection.resize(surface, DesktopDisplayConfig(1920, 1080)) }
            }
            val helper = Helper(); val connection = connect(helper)
            connection.start(surface, "app/.Main", DesktopDisplayConfig())
            helper.omitState = true
            assertEquals(DesktopErrorCode.PROTOCOL_MISMATCH, assertThrows(DesktopException::class.java) {
                connection.resize(surface, DesktopDisplayConfig(1920, 1080))
            }.category)
        } finally { surface.release() }
    }
}
