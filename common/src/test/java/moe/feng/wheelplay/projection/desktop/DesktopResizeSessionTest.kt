package moe.feng.wheelplay.projection.desktop

import android.graphics.SurfaceTexture
import android.view.Surface
import com.shilapi.xcertplay.web.BrowserDesktopControl
import com.shilapi.xcertplay.web.WebSession.BrowserViewport
import com.shilapi.xcertplay.media.CompressedVideoFrame
import com.shilapi.xcertplay.media.VideoCodec
import com.shilapi.xcertplay.projection.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DesktopResizeSessionTest {
    private val events = CopyOnWriteArrayList<String>()
    private val videos = CopyOnWriteArrayList<Video>()
    private val healthCalls = AtomicInteger()
    private val resized = CopyOnWriteArrayList<DesktopDisplayConfig>()
    private var session: ProjectionSession? = null
    private var listener: ((BrowserViewport?) -> Unit)? = null
    private var adaptive = true
    private var viewport: BrowserViewport? = null
    private var canResize = true
    private var outputFailure = false
    private var resizeFailure = false
    private var closeFailure = false
    private var prepareGate: CountDownLatch? = null
    private var resizeGate: CountDownLatch? = null
    private var launchGate: CountDownLatch? = null
    private val launching = CountDownLatch(1)
    private var launchFailure: DesktopErrorCode? = null
    private var launchSupported = true
    private var cancelGate: CountDownLatch? = null
    private val preparing = CountDownLatch(1)
    private val applying = CountDownLatch(1)
    private val cancelling = CountDownLatch(1)
    @Volatile private var actual = DesktopDisplayConfig()
    @Volatile private var idle = false
    private var revision = 1

    private inner class Video(val config: DesktopDisplayConfig) : ProjectionVideoOutput {
        override val surface = Surface(SurfaceTexture(0))
        @Volatile override var hasFrame = false
        @Volatile override var hasPublishedFrame = false
        @Volatile override var failure: Throwable? = null
        @Volatile var active = false
        override fun activate() { active = true; events += "activate:${config.width}" }
        override fun close() {
            events += "close:${config.width}"
            if (closeFailure) throw IllegalStateException("GL thread still owns Surface")
            surface.release()
        }
        override fun configure(codec: VideoCodec, codecData: ByteArray, requestKeyframe: () -> Unit): Long = error("Surface only")
        override fun frame(formatRevision: Long, frame: CompressedVideoFrame, ptsUs: Long) = false
        override fun framebuffer(snapshot: ProjectionFramebuffer.Snapshot) = false
        fun ready() { hasFrame = true; hasPublishedFrame = true }
    }

    private val connection = object : DesktopConnection {
        override val uid = 2000
        override val capabilities = ProjectionCapabilities(setOf(VideoIngressKind.SURFACE), 10, backButton = true)
        override val supportsResize get() = canResize
        override val supportsAppLaunch get() = launchSupported
        override fun launchApp(component: String) {
            events += "launch:$component"; launching.countDown()
            launchGate?.await(5, TimeUnit.SECONDS)
            launchFailure?.let { throw DesktopException(it, "Launch failed") }
        }
        override fun start(surface: Surface, component: String, config: DesktopDisplayConfig, systemDecorations: Boolean): DesktopDisplayInfo {
            actual = config; events += "start"; events += "initial:$component"; return displayInfo()
        }
        override fun resize(surface: Surface, config: DesktopDisplayConfig): DesktopDisplayInfo {
            events += "resize:${config.width}"; applying.countDown()
            resizeGate?.await(5, TimeUnit.SECONDS)
            if (resizeFailure) throw DesktopException(DesktopErrorCode.LAYOUT_CHANGED, "Resize timed out")
            actual = config; revision++; resized += config
            return displayInfo()
        }
        override fun touch(contacts: List<ProjectionContact>) { events += "touch:${actual.width}" }
        override fun back() { events += "back" }
        override fun cancelInput() { cancelling.countDown(); cancelGate?.await(5, TimeUnit.SECONDS); events += "cancel" }
        override fun healthy(): DesktopSessionState { healthCalls.incrementAndGet(); return state() }
        override fun state() = DesktopSessionState().apply { phase = DesktopSessionState.RUNNING; desktopIdle = idle; display = displayInfo() }
        override fun close() { events += "disconnect" }
        private fun displayInfo() = DesktopDisplayInfo().apply {
            displayId = 42; width = actual.width; height = actual.height; dpi = actual.dpi; layoutRevision = revision
        }
    }

    private fun source(saved: DesktopDisplayConfig = DesktopDisplayConfig(), frameTimeout: Long = 15_000): AndroidDesktopSource = AndroidDesktopSource(
        context = RuntimeEnvironment.getApplication(),
        backend = object : DesktopBackend {
            override fun probe() = SourceAvailability.Ready
            override fun connect() = CompletableFuture.completedFuture(connection as DesktopConnection)
        },
        output = { config ->
            if (videos.isNotEmpty()) {
                preparing.countDown(); prepareGate?.await(5, TimeUnit.SECONDS)
                if (outputFailure) throw IllegalStateException("Allocation failed")
            }
            Video(config).also { videos += it }
        },
        targetAvailable = { true }, adaptiveSize = { adaptive }, browserViewport = { viewport },
        subscribeViewport = { callback ->
            listener = callback
            callback(viewport)
            AutoCloseable { listener = null; events += "unsubscribe" }
        }, resizeDelayMillis = 50, firstFrameTimeoutMillis = frameTimeout,
    ).apply { selectApp("app/.Main"); configureDisplay(saved) }

    private fun start(source: AndroidDesktopSource = source()): ProjectionSession = source.open().get(2, TimeUnit.SECONDS).also {
        session = it; it.activate()
        await { videos.firstOrNull()?.active == true }
        videos.first().ready()
        await { it.inputReady }
    }
    private fun report(width: Int?, height: Int?, scale: Double = 1.0) {
        viewport = if (width != null && height != null) BrowserViewport(width, height, scale) else null
        checkNotNull(listener).invoke(viewport)
    }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue("Timed out; events=$events", condition())
    }
    @After fun cleanup() {
        prepareGate?.countDown(); resizeGate?.countDown(); cancelGate?.countDown(); launchGate?.countDown()
        session?.let { runCatching { it.stop().get(5, TimeUnit.SECONDS) } }
        videos.forEach { it.surface.release() }
    }

    @Test fun appSwitchKeepsConnectionSurfaceAndRunningSession() {
        val source = source(); val session = start(source)
        launchGate = CountDownLatch(1)
        val result = source.selectApp("other/.Main")
        assertTrue(launching.await(2, TimeUnit.SECONDS))
        assertTrue(source.switchingApp()); assertFalse(session.inputReady)
        assertEquals("app/.Main", source.selectedApp())
        assertFalse(result.isDone)
        assertThrows(ExecutionException::class.java) { source.selectApp("third/.Main").get() }
        launchGate!!.countDown(); result.get(3, TimeUnit.SECONDS)
        assertFalse(source.switchingApp()); assertTrue(session.inputReady)
        assertEquals("other/.Main", source.selectedApp())
        source.selectApp("app/.Main").get(3, TimeUnit.SECONDS)
        assertEquals(1, events.count { it == "start" }); assertEquals(1, videos.size)
        assertFalse(events.any { it == "disconnect" || it.startsWith("close:") })
        assertEquals(ProjectionPhase.RUNNING, session.state.phase)
    }

    @Test fun failedAppSwitchKeepsPreviousSelectionAndCanRetry() {
        val source = source(); val session = start(source)
        launchFailure = DesktopErrorCode.APP_UNAVAILABLE
        assertThrows(ExecutionException::class.java) { source.selectApp("missing/.Main").get(3, TimeUnit.SECONDS) }
        assertEquals("app/.Main", source.selectedApp())
        assertEquals(DesktopErrorCode.APP_UNAVAILABLE, source.lastError!!.category)
        assertFalse(source.switchingApp()); assertTrue(session.inputReady)
        assertEquals(ProjectionPhase.RUNNING, session.state.phase)
        launchFailure = null
        source.selectApp("other/.Main").get(3, TimeUnit.SECONDS)
        assertEquals("other/.Main", source.selectedApp()); assertNull(source.lastError)
    }

    @Test fun switchDiscardsQueuedOldInputAndRequiresReleaseOfHeldFinger() {
        val source = source(); val session = start(source)
        cancelGate = CountDownLatch(1)
        session.cancelInput(ProjectionCancelReason.USER_REQUEST)
        assertTrue(cancelling.await(2, TimeUnit.SECONDS))
        val contact = listOf(ProjectionContact(0, .5, .5, true))
        assertTrue(session.touch(contact))
        assertTrue(session.input(ProjectionInput.Key("BrowserBack", true)))
        val result = source.selectApp("other/.Main")
        cancelGate!!.countDown(); result.get(3, TimeUnit.SECONDS)
        assertFalse(events.any { it.startsWith("touch:") || it == "back" })
        assertFalse(session.inputReady); assertFalse(session.touch(contact))
        assertTrue(session.cancelInput(ProjectionCancelReason.USER_REQUEST))
        assertTrue(session.inputReady); assertTrue(session.touch(contact))
        await { events.any { it.startsWith("touch:") } }
    }

    @Test fun stoppedSessionCancelsQueuedSwitchWithoutSavingOrLaunching() {
        val source = source(); val session = start(source)
        cancelGate = CountDownLatch(1)
        session.cancelInput(ProjectionCancelReason.USER_REQUEST)
        assertTrue(cancelling.await(2, TimeUnit.SECONDS))
        val result = source.selectApp("other/.Main")
        val stopped = session.stop()
        assertTrue(result.isCompletedExceptionally)
        cancelGate!!.countDown(); stopped.get(3, TimeUnit.SECONDS)
        assertEquals("app/.Main", source.selectedApp())
        assertFalse(events.any { it.startsWith("launch:") })
        source.selectApp("saved/.Main").get()
        assertEquals("saved/.Main", source.selectedApp())
    }

    @Test fun stoppedSessionCannotPersistLateSwitchSuccess() {
        val source = source(); val session = start(source)
        launchGate = CountDownLatch(1)
        val result = source.selectApp("other/.Main")
        assertTrue(launching.await(2, TimeUnit.SECONDS))
        val stopped = session.stop()
        assertTrue(result.isCompletedExceptionally)
        source.selectApp("saved/.Main").get()
        launchGate!!.countDown(); stopped.get(3, TimeUnit.SECONDS)
        assertEquals("saved/.Main", source.selectedApp())
    }

    @Test fun selectionBeforeActivationAndSwitchAfterResizeAreSerialized() {
        val source = source()
        val opened = source.open().get(2, TimeUnit.SECONDS)
        source.selectApp("latest/.Main").get()
        session = opened; opened.activate()
        await { videos.firstOrNull()?.active == true }
        videos.first().ready(); await { opened.inputReady }
        assertTrue("initial:latest/.Main" in events)
        resizeGate = CountDownLatch(1)
        report(1920, 1080)
        assertTrue(applying.await(2, TimeUnit.SECONDS))
        val switched = source.selectApp("other/.Main")
        assertFalse(events.any { it.startsWith("launch:") })
        resizeGate!!.countDown(); switched.get(3, TimeUnit.SECONDS)
        assertTrue(events.indexOf("activate:1920") < events.indexOf("launch:other/.Main"))
        videos.last().ready(); await { opened.inputReady }
        assertEquals(1, events.count { it == "start" })
    }

    @Test fun unsupportedSwitchLeavesSessionUsableAndTransportFailureStopsIt() {
        val source = source(); val session = start(source)
        launchSupported = false
        assertThrows(ExecutionException::class.java) { source.selectApp("other/.Main").get() }
        assertTrue(session.inputReady); assertFalse(source.switchingApp())
        assertEquals("app/.Main", source.selectedApp())
        launchSupported = true; launchFailure = DesktopErrorCode.DISCONNECTED
        assertThrows(Exception::class.java) { source.selectApp("other/.Main").get(3, TimeUnit.SECONDS) }
        session.stop().get(3, TimeUnit.SECONDS)
        assertEquals(ProjectionPhase.FAILED, session.state.phase)
    }

    @Test fun startsAtBrowserDensityWithoutUsingOrOverwritingSavedDpi() {
        viewport = BrowserViewport(1920, 1080)
        val saved = DesktopDisplayConfig(1280, 720, 240)
        val source = source(saved); start(source)
        assertEquals(DesktopDisplayConfig(1920, 1080, 160), actual)
        assertEquals(saved, source.displayConfig())
        assertTrue(resized.isEmpty())
    }

    @Test fun densityOnlyChangeUsesLayoutBarrierAndToggleRestoresSavedDpi() {
        viewport = BrowserViewport(1280, 720, 2.0)
        val saved = DesktopDisplayConfig(1280, 720, 240)
        val source = source(saved); val session = start(source)
        assertEquals(320, actual.dpi)
        report(1280, 720, 1.5)
        await { videos.size == 2 && videos.last().active }
        assertEquals(240, actual.dpi)
        assertFalse(session.inputReady)
        assertFalse(session.touch(listOf(ProjectionContact(0, .5, .5, true))))
        videos.last().ready(); await { session.inputReady }
        report(1280, 720, 1.0)
        await { videos.size == 3 && videos.last().active }
        assertEquals(160, actual.dpi)
        videos.last().ready(); await { session.inputReady }
        adaptive = false; report(null, null)
        await { videos.size == 4 && videos.last().active }
        assertEquals(saved, actual)
        videos.last().ready(); await { session.inputReady }
        report(1920, 1080, 3.0); Thread.sleep(150)
        assertEquals(saved, actual)
        adaptive = true; report(1280, 720, 2.0)
        await { videos.size == 5 && videos.last().active }
        assertEquals(320, actual.dpi)
        assertEquals(saved, source.displayConfig())
    }

    @Test fun adaptiveStartupWithoutBrowserUsesBaseDpiAndManualStartupUsesSavedDpi() {
        val saved = DesktopDisplayConfig(1280, 720, 300)
        val first = start(source(saved))
        assertEquals(160, actual.dpi)
        first.stop().get(3, TimeUnit.SECONDS)
        adaptive = false
        val manual = source(saved).open().get(2, TimeUnit.SECONDS)
        session = manual; manual.activate()
        await { actual.dpi == 300 }
        assertEquals(saved, actual)
    }

    @Test fun browserOrientationOverridesSavedSizeAndObsoleteDirectionPreference() {
        viewport = BrowserViewport(1920, 1080)
        val saved = DesktopDisplayConfig(720, 1280, 240)
        val source = source(saved)
        RuntimeEnvironment.getApplication().getSharedPreferences("android-desktop", 0)
            .edit().putString("orientation", "PORTRAIT").apply()
        val session = start(source)
        assertEquals(DesktopDisplayConfig(1920, 1080, 160), actual)
        report(1080, 1920)
        await { videos.size == 2 && videos.last().active }
        assertEquals(DesktopDisplayConfig(1080, 1920, 160), actual)
        videos.last().ready(); await { session.inputReady }
        report(1600, 900)
        await { videos.size == 3 && videos.last().active }
        assertEquals(DesktopDisplayConfig(1600, 900, 160), actual)
        videos.last().ready(); await { session.inputReady }
        adaptive = false; report(null, null)
        await { videos.size == 4 && videos.last().active }
        assertEquals(saved, actual)
    }

    @Test fun lateViewportCoalescesAndNewImageGatesInputAndReleasesOldOutputAfterCommit() {
        val session = start()
        report(1600, 900); report(1920, 1080); report(1920, 1080)
        await { videos.size == 2 && videos.last().active }
        assertEquals(listOf(DesktopDisplayConfig(1920, 1080)), resized)
        assertFalse(session.inputReady)
        assertFalse(session.touch(listOf(ProjectionContact(0, .5, .5, true))))
        assertTrue(events.indexOf("resize:1920") < events.indexOf("activate:1920"))
        await { "close:1280" in events }
        assertTrue(events.indexOf("activate:1920") < events.indexOf("close:1280"))
        videos.last().hasFrame = true
        Thread.sleep(600)
        assertFalse(session.inputReady)
        videos.last().hasPublishedFrame = true
        await { session.inputReady }
        assertTrue(session.touch(listOf(ProjectionContact(0, 1.0, 1.0, true))))
        await { "touch:1920" in events }
        report(1920, 1080); Thread.sleep(150)
        assertEquals(1, resized.size)
    }

    @Test fun disablingAdaptiveSizingAppliesLatestSavedSettingsAndMissingViewportKeepsSize() {
        viewport = BrowserViewport(1920, 1080)
        val saved = DesktopDisplayConfig(1024, 768, 240)
        val source = source(saved); val session = start(source)
        val next = DesktopDisplayConfig(800, 600, 200)
        source.configureDisplay(next)
        assertEquals(next, source.displayConfig())
        report(null, null); Thread.sleep(150)
        assertTrue(resized.isEmpty())
        adaptive = false; report(null, null)
        await { videos.size == 2 && videos.last().active }
        assertEquals(next, actual)
        videos.last().ready(); await { session.inputReady }
        report(2560, 1440); Thread.sleep(150)
        assertEquals(1, resized.size)
    }

    @Test fun manualSizeChangesResizeTheRunningSessionAndGateInputUntilNewImage() {
        adaptive = false
        val source = source(); val session = start(source)
        val next = DesktopDisplayConfig(720, 1280, 240)
        source.configureDisplay(next)
        await { videos.size == 2 && videos.last().active }
        assertEquals(next, actual)
        assertEquals(next, source.displayConfig())
        assertEquals(1, events.count { it == "start" })
        assertFalse("disconnect" in events)
        assertFalse(session.inputReady)
        assertFalse(session.touch(listOf(ProjectionContact(0, .5, .5, true))))
        await { "close:1280" in events }
        assertTrue(events.indexOf("resize:720") < events.indexOf("close:1280"))
        videos.last().ready(); await { session.inputReady }
        assertTrue(session.touch(listOf(ProjectionContact(0, .5, .5, true))))
        await { "touch:720" in events }
        source.configureDisplay(next); Thread.sleep(150)
        assertEquals(1, resized.size)
    }

    @Test fun manualDpiOnlyChangeAppliesWithoutRestarting() {
        adaptive = false
        val source = source(); val session = start(source)
        val next = DesktopDisplayConfig(dpi = 320)
        source.configureDisplay(next)
        await { videos.size == 2 && videos.last().active }
        assertEquals(next, actual)
        videos.last().ready(); await { session.inputReady }
        assertEquals(1, events.count { it == "start" })
        assertFalse("disconnect" in events)
    }

    @Test fun manualEditsCoalesceAndLatestTargetWinsDuringResize() {
        adaptive = false
        val source = source(); val session = start(source)
        resizeGate = CountDownLatch(1)
        source.configureDisplay(DesktopDisplayConfig(800, 600))
        source.configureDisplay(DesktopDisplayConfig(1600, 900))
        assertTrue(applying.await(2, TimeUnit.SECONDS))
        source.configureDisplay(DesktopDisplayConfig(1920, 1080))
        val latest = DesktopDisplayConfig(720, 1280, 240)
        source.configureDisplay(latest)
        resizeGate!!.countDown()
        await { videos.size == 2 && videos.last().active }
        videos.last().ready()
        await { videos.size == 3 && videos.last().active }
        assertEquals(listOf(1600, 720), resized.map { it.width })
        assertEquals(latest, actual)
        assertEquals(latest, source.displayConfig())
        videos.last().ready(); await { session.inputReady }
    }

    @Test fun savingSameManualSizeRetriesPreparationFailure() {
        adaptive = false
        val source = source(); val session = start(source)
        val next = DesktopDisplayConfig(1920, 1080)
        outputFailure = true
        source.configureDisplay(next)
        await { source.lastError != null }
        assertEquals(DesktopDisplayConfig(), actual)
        assertTrue(session.inputReady)
        assertTrue(resized.isEmpty())
        outputFailure = false
        source.configureDisplay(next)
        await { videos.size == 2 && videos.last().active }
        assertEquals(next, actual)
        videos.last().ready(); await { session.inputReady }
        assertNull(source.lastError)
    }

    @Test fun stopCancelsPendingManualResizeButKeepsSavedSettings() {
        adaptive = false
        val source = source(); val session = start(source)
        val next = DesktopDisplayConfig(800, 600)
        source.configureDisplay(next)
        session.stop().get(3, TimeUnit.SECONDS)
        Thread.sleep(150)
        assertTrue(resized.isEmpty())
        assertEquals(next, source.displayConfig())
        source.configureDisplay(DesktopDisplayConfig(720, 1280))
        assertEquals(1, videos.size)
    }

    @Test fun preparationFailureKeepsOldLayoutAndDoesNotRetrySameTarget() {
        val source = source(); val session = start(source)
        outputFailure = true
        report(1920, 1080)
        await { source.lastError != null }
        assertTrue(session.inputReady); assertEquals(DesktopDisplayConfig(), actual)
        assertFalse(events.any { it.startsWith("close:") })
        outputFailure = false
        report(1920, 1080); Thread.sleep(150)
        assertTrue(resized.isEmpty())
        report(1600, 900)
        await { videos.size == 2 && videos.last().active }
        videos.last().ready(); await { session.inputReady }
        assertNull(source.lastError)
    }

    @Test fun healthChecksContinueDuringSurfacePreparationAndStopOwnsLateCandidate() {
        val session = start(); prepareGate = CountDownLatch(1)
        report(1920, 1080)
        assertTrue(preparing.await(2, TimeUnit.SECONDS))
        val before = healthCalls.get()
        await { healthCalls.get() > before }
        assertTrue(session.inputReady)
        val completion = session.stop()
        await { "disconnect" in events }
        assertFalse(completion.isDone)
        prepareGate!!.countDown()
        completion.get(3, TimeUnit.SECONDS)
        assertTrue(resized.isEmpty())
        assertFalse(videos.last().active)
        assertTrue(events.indexOf("disconnect") < events.indexOf("close:1920"))
        assertNull(listener)
    }

    @Test fun onlyLatestTargetRunsAfterInFlightResize() {
        val session = start(); resizeGate = CountDownLatch(1)
        report(1600, 900)
        assertTrue(applying.await(2, TimeUnit.SECONDS))
        report(1920, 1080); report(2560, 1440)
        resizeGate!!.countDown()
        await { videos.size == 2 && videos.last().active }
        videos.last().ready()
        await { videos.size == 3 && videos.last().active }
        assertEquals(listOf(1600, 2560), resized.map { it.width })
        videos.last().ready(); await { session.inputReady }
    }

    @Test fun queuedTouchAndBackFromOldLayoutAreDiscardedBeforeResize() {
        val session = start(); cancelGate = CountDownLatch(1)
        session.cancelInput(ProjectionCancelReason.USER_REQUEST)
        assertTrue(cancelling.await(2, TimeUnit.SECONDS))
        assertTrue(session.touch(listOf(ProjectionContact(0, .5, .5, true))))
        assertTrue(session.input(ProjectionInput.Key("BrowserBack", true)))
        report(1920, 1080)
        await { videos.size == 2 && !session.inputReady }
        cancelGate!!.countDown()
        await { videos.last().active }
        assertFalse(events.any { it.startsWith("touch:") || it == "back" })
        videos.last().ready(); await { session.inputReady }
    }

    @Test fun ambiguousResizeFailureRetainsBothSurfacesUntilHelperRelease() {
        val source = source(); val session = start(source)
        resizeFailure = true; report(1920, 1080)
        await { "disconnect" in events }
        session.stop().get(3, TimeUnit.SECONDS)
        assertEquals(DesktopErrorCode.LAYOUT_CHANGED, source.lastError!!.category)
        assertFalse(videos.last().active)
        for (width in listOf(1280, 1920)) assertTrue(events.indexOf("disconnect") < events.indexOf("close:$width"))
        assertEquals(ProjectionPhase.FAILED, session.state.phase)
    }

    @Test fun stopDuringResizeDoesNotActivateReplacementOrReleaseProducerEarly() {
        val session = start(); resizeGate = CountDownLatch(1)
        report(1920, 1080); assertTrue(applying.await(2, TimeUnit.SECONDS))
        val completion = session.stop()
        assertFalse(completion.isDone); assertFalse(events.any { it.startsWith("close:") })
        resizeGate!!.countDown(); completion.get(3, TimeUnit.SECONDS)
        assertFalse(videos.last().active)
        assertTrue(events.indexOf("disconnect") < events.indexOf("close:1280"))
        assertTrue(events.indexOf("disconnect") < events.indexOf("close:1920"))
    }

    @Test fun cleanupFailureCannotReportSuccessfulStop() {
        val session = start(); closeFailure = true
        report(1920, 1080)
        await { "disconnect" in events }
        assertThrows(ExecutionException::class.java) { session.stop().get(3, TimeUnit.SECONDS) }
        assertEquals(ProjectionErrorCategory.CLEANUP, session.state.failure!!.category)
    }

    @Test fun optionalResizeDowngradeKeepsStartupLayout() {
        canResize = false; viewport = BrowserViewport(1920, 1080)
        val session = start()
        assertFalse(session.requiresVersionedInput)
        report(1600, 900); Thread.sleep(150)
        assertEquals(DesktopDisplayConfig(1920, 1080), actual)
        assertTrue(resized.isEmpty())
    }

    @Test fun replacementWithoutFirstFrameTimesOutAndReleasesAfterHelper() {
        val source = source(frameTimeout = 100); val session = start(source)
        report(1920, 1080)
        await { "disconnect" in events }
        session.stop().get(3, TimeUnit.SECONDS)
        assertEquals(DesktopErrorCode.NO_FRAME, source.lastError!!.category)
        assertFalse(session.inputReady)
        assertTrue(events.indexOf("disconnect") < events.indexOf("close:1920"))
    }

    @Test fun emptyDesktopKeepsSessionAndSurfaceAliveAndReopeningRestoresInput() {
        val source = source(); val session = start(source)
        assertTrue(session.inputReady)
        idle = true
        await { source.browserState(session)?.idle == true && "cancel" in events }
        assertFalse(session.inputReady)
        assertEquals(ProjectionPhase.RUNNING, session.state.phase)
        assertFalse(session.input(ProjectionInput.Key("BrowserBack", true)))
        assertFalse(session.touch(listOf(ProjectionContact(0, .5, .5, true))))
        assertEquals(1, videos.size)
        assertFalse("disconnect" in events)
        idle = false
        source.launchBrowserApp(session, "app/.Main").get(2, TimeUnit.SECONDS)
        await { session.inputReady }
        assertFalse(source.browserState(session)!!.idle)
        assertEquals(1, events.count { it == "start" })
        assertEquals(1, videos.size)
        assertTrue("launch:app/.Main" in events)
    }

    @Test fun browserControlRejectsOldGenerationAndCannotLaunchAfterStop() {
        val source = source(); val session = start(source)
        val runtime = ProjectionRuntime().apply { register(source); adopt(session, setOf(ProjectionResource.DISPLAY)) }
        val control = BrowserDesktopControl(runtime)
        val generation = control.snapshot()!!.getLong("generation")
        val replies = CopyOnWriteArrayList<String>()
        control.execute("launch", generation + 1, "other/.Main") { replies += it.getString("result") }
        assertEquals(listOf("stale"), replies)
        assertFalse("launch:other/.Main" in events)
        control.execute("launch", generation, "other/.Main") { replies += it.getString("result") }
        await { replies.last() == "launched" }
        assertEquals("other/.Main", source.selectedApp())
        session.stop().get(3, TimeUnit.SECONDS)
        assertNull(control.snapshot())
        control.execute("launch", generation, "third/.Main") { replies += it.getString("result") }
        assertEquals("stale", replies.last())
        assertFalse("launch:third/.Main" in events)
    }

    @Test fun browserLaunchCannotChangeSelectionAfterSessionStops() {
        val source = source(); val session = start(source)
        session.stop().get(3, TimeUnit.SECONDS)
        assertNull(source.browserState(session))
        assertThrows(IllegalStateException::class.java) { source.launchBrowserApp(session, "other/.Main") }
        assertEquals("app/.Main", source.selectedApp())
        assertFalse("launch:other/.Main" in events)
    }

    @Test fun browserAppListLoadsOffCallerThreadWithoutBlockingAndDropsStoppedSessionResult() {
        val source = source(); val session = start(source)
        val runtime = ProjectionRuntime().apply { register(source); adopt(session, setOf(ProjectionResource.DISPLAY)) }
        val loading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val caller = Thread.currentThread()
        val worker = java.util.concurrent.atomic.AtomicReference<Thread>()
        val response = CompletableFuture<org.json.JSONObject>()
        val control = BrowserDesktopControl(runtime, loadApps = {
            worker.set(Thread.currentThread()); loading.countDown()
            check(release.await(3, TimeUnit.SECONDS))
            listOf(AndroidDesktopSource.BrowserApp("other/.Main", "Other", "other"))
        })
        try {
            control.execute("list", control.snapshot()!!.getLong("generation"), null) { response.complete(it) }
            assertTrue(loading.await(2, TimeUnit.SECONDS))
            assertNotSame(caller, worker.get())
            assertFalse(response.isDone)
            session.stop().get(3, TimeUnit.SECONDS)
            release.countDown()
            assertEquals("stale", response.get(2, TimeUnit.SECONDS).getString("result"))
            assertFalse(response.get().has("apps"))
        } finally { release.countDown() }
    }

    @Test fun browserAppListReturnsLoadedAppsAndHandlesWorkerFailure() {
        val source = source(); val session = start(source)
        val runtime = ProjectionRuntime().apply { register(source); adopt(session, setOf(ProjectionResource.DISPLAY)) }
        var fail = false
        val control = BrowserDesktopControl(runtime, loadApps = {
            if (fail) error("Package manager unavailable")
            listOf(AndroidDesktopSource.BrowserApp("other/.Main", "Other", "other"))
        })
        val generation = control.snapshot()!!.getLong("generation")
        val listed = CompletableFuture<org.json.JSONObject>()
        control.execute("list", generation, null) { listed.complete(it) }
        val response = listed.get(2, TimeUnit.SECONDS)
        assertEquals("listed", response.getString("result"))
        assertEquals("other/.Main", response.getJSONArray("apps").getJSONObject(0).getString("component"))
        fail = true
        val failed = CompletableFuture<org.json.JSONObject>()
        control.execute("list", generation, null) { failed.complete(it) }
        assertEquals("failed", failed.get(2, TimeUnit.SECONDS).getString("result"))
    }

    @Test fun queuedBrowserAppListDoesNotLoadAfterGenerationChanges() {
        val source = source(); val session = start(source)
        val runtime = ProjectionRuntime().apply { register(source); adopt(session, setOf(ProjectionResource.DISPLAY)) }
        val queued = java.util.ArrayDeque<Runnable>()
        var loaded = false
        val control = BrowserDesktopControl(runtime, appExecutor = Executor { queued.add(it) }, loadApps = {
            loaded = true; emptyList()
        })
        val response = CompletableFuture<org.json.JSONObject>()
        control.execute("list", control.snapshot()!!.getLong("generation"), null) { response.complete(it) }
        runtime.stop().get(3, TimeUnit.SECONDS)
        queued.removeFirst().run()
        assertFalse(loaded)
        assertEquals("stale", response.get().getString("result"))
    }

    @Test fun browserAppListReportsBusyExecutorWithoutBlocking() {
        val source = source(); val session = start(source)
        val runtime = ProjectionRuntime().apply { register(source); adopt(session, setOf(ProjectionResource.DISPLAY)) }
        val control = BrowserDesktopControl(runtime, appExecutor = Executor { throw RejectedExecutionException() })
        val response = CompletableFuture<org.json.JSONObject>()
        control.execute("list", control.snapshot()!!.getLong("generation"), null) { response.complete(it) }
        assertEquals("failed", response.get().getString("result"))
    }

    @Test fun lateVideoFallbackGetsTimeToRenderItsFirstImage() {
        val source = source(frameTimeout = 1_200); val session = start(source)
        await { healthCalls.get() >= 3 }
        val before = healthCalls.get()
        videos.first().hasFrame = false
        videos.first().hasPublishedFrame = false
        assertFalse(session.inputReady)
        await { healthCalls.get() > before }
        assertFalse("disconnect" in events)
        videos.first().ready()
        await { healthCalls.get() > before + 1 }
        assertTrue(session.inputReady)
        assertEquals(ProjectionPhase.RUNNING, session.state.phase)
    }

    @Test fun lateVideoFallbackWithoutDecodedImageStillTimesOut() {
        val source = source(frameTimeout = 600); val session = start(source)
        await { healthCalls.get() >= 2 }
        videos.first().hasFrame = false
        videos.first().hasPublishedFrame = false
        await { "disconnect" in events }
        session.stop().get(3, TimeUnit.SECONDS)
        assertEquals(DesktopErrorCode.NO_FRAME, source.lastError!!.category)
        assertFalse(session.inputReady)
        assertTrue(events.indexOf("disconnect") < events.indexOf("close:1280"))
    }

    @Test fun encoderFailureAfterFirstFrameStopsSessionAndReleasesAfterHelper() {
        val session = start()
        videos.first().failure = IllegalStateException("Encoder drain failed")
        await { "disconnect" in events }
        session.stop().get(3, TimeUnit.SECONDS)
        assertEquals(ProjectionPhase.FAILED, session.state.phase)
        assertFalse(session.inputReady)
        assertTrue(events.indexOf("disconnect") < events.indexOf("close:1280"))
    }
}
