package moe.feng.wheelplay.projection.desktop

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import com.shilapi.xcertplay.shared.R
import com.shilapi.xcertplay.projection.*
import com.shilapi.xcertplay.web.WebSession
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

internal class AndroidDesktopSource(
    private val context: Context,
    private val backend: DesktopBackend = ShizukuDesktopBackend(context),
    private val output: (DesktopDisplayConfig) -> ProjectionVideoOutput = { config ->
        DesktopVideoOutput.create(context, config)
    },
    private val targetAvailable: (String) -> Boolean = { component ->
        val target = ComponentName.unflattenFromString(component)
        target != null && context.packageManager.queryIntentActivities(launcherIntent(), 0).any {
            it.activityInfo.run { isDesktopLaunchable && desktopComponent == target }
        }
    },
    private val adaptiveSize: () -> Boolean = { WebSession.adaptiveBrowserSize },
    private val browserViewport: () -> WebSession.BrowserViewport? = { WebSession.currentBrowserDisplay },
    private val subscribeViewport: ((WebSession.BrowserViewport?) -> Unit) -> AutoCloseable = WebSession::subscribeBrowserDisplay,
    private val resizeDelayMillis: Long = 300,
    private val firstFrameTimeoutMillis: Long = 15_000,
) : ProjectionSourceProvider {
    override val descriptor get() = SourceDescriptor(DesktopProtocol.SOURCE_ID, context.getString(R.string.desktop_title))
    override val resources = setOf(ProjectionResource.DISPLAY)
    private val preferences = context.getSharedPreferences("android-desktop", Context.MODE_PRIVATE)
    @Volatile var lastFailure: String? = null
        private set
    @Volatile var lastError: DesktopException? = null
        private set
    @Volatile var preparing = false
        private set
    private val appLock = Any()
    @Volatile private var currentSession: Session? = null
    data class BrowserState(val idle: Boolean, val switching: Boolean, val selected: String)
    data class BrowserApp(val component: String, val label: String, val packageName: String)
    fun browserState(session: ProjectionSession): BrowserState? = synchronized(appLock) {
        currentSession?.takeIf { it === session && it.canLaunchApps }?.let {
            BrowserState(it.desktopIdle, it.switchingApp, selectedApp())
        }
    }
    fun browserApps(): List<BrowserApp> = context.packageManager.queryIntentActivities(launcherIntent(), 0)
        .filter { it.activityInfo.isDesktopLaunchable }.distinctBy { it.activityInfo.desktopComponent }
        .map { BrowserApp(it.activityInfo.desktopComponent.flattenToString(), it.loadLabel(context.packageManager).toString(), it.activityInfo.packageName) }
        .sortedWith(compareBy(java.text.Collator.getInstance()) { it.label })
    fun launchBrowserApp(session: ProjectionSession, component: String): CompletableFuture<Unit> {
        val active = synchronized(appLock) {
            currentSession.also { check(it === session && it != null) { "Desktop session changed" } }!!
        }
        require(targetAvailable(component))
        return active.switchApp(component)
    }
    fun switchingApp(): Boolean = currentSession?.switchingApp == true
    fun selectedApp(): String = preferences.getString("component", "").orEmpty()
    fun selectApp(component: String): CompletableFuture<Unit> {
        require(targetAvailable(component))
        val active = synchronized(appLock) {
            currentSession ?: run {
                preferences.edit { putString("component", component) }
                return CompletableFuture.completedFuture(Unit)
            }
        }
        return active.switchApp(component)
    }
    fun systemNavigation(): Boolean = preferences.all["system_navigation"] as? Boolean ?: false
    fun configureSystemNavigation(enabled: Boolean) {
        preferences.edit { putBoolean("system_navigation", enabled) }
    }
    fun displayConfig(): DesktopDisplayConfig = runCatching {
        val saved = preferences.all
        val defaults = DesktopDisplayConfig()
        DesktopDisplayConfig(
            width = saved["width"] as? Int ?: defaults.width,
            height = saved["height"] as? Int ?: defaults.height,
            dpi = saved["dpi"] as? Int ?: defaults.dpi,
        )
    }.getOrDefault(DesktopDisplayConfig())
    fun configureDisplay(config: DesktopDisplayConfig) {
        preferences.edit {
            putInt("width", config.width)
            putInt("height", config.height)
            putInt("dpi", config.dpi)
        }
        currentSession?.configureDisplay(config)
    }
    fun dependencyStatus() = backend.probe()
    override fun probe(): SourceAvailability {
        val dependency = backend.probe()
        if (dependency is SourceAvailability.Unavailable) return dependency
        return if (targetAvailable(selectedApp())) SourceAvailability.Ready
        else SourceAvailability.Unavailable(context.getString(R.string.desktop_choose_app))
    }
    override fun open() = open(ProjectionStartup())
    override fun open(startup: ProjectionStartup): CompletableFuture<ProjectionSession> {
        startup.checkActive()
        val state = probe()
        if (state is SourceAvailability.Unavailable) return CompletableFuture<ProjectionSession>().also {
            it.completeExceptionally(ProjectionException(state.failure))
        }
        val config = displayConfig()
        val systemNavigation = systemNavigation()
        lastFailure = null
        lastError = null
        preparing = true
        val pending = try { backend.connect(startup) } catch (error: Throwable) {
            preparing = false; recordFailure(error)
            return CompletableFuture<ProjectionSession>().also { it.completeExceptionally(error) }
        }
        return pending.thenApply<ProjectionSession> { Session(it, config, systemNavigation) }.whenComplete { _, failure ->
            preparing = false
            if (failure != null && projectionFailure(failure).category != ProjectionErrorCategory.CANCELLED) recordFailure(failure)
        }
    }

    private fun recordFailure(error: Throwable): String {
        val failure = desktopFailure(error)
        lastError = failure
        Log.w("AndroidDesktop", "Desktop error ${failure.code}: ${failure.diagnostic}", failure)
        return context.getString(failure.category.message).also { lastFailure = it }
    }

    private inner class Session(private val connection: DesktopConnection,
        savedConfig: DesktopDisplayConfig, private val systemNavigation: Boolean) : ProjectionSession {
        override val descriptor = this@AndroidDesktopSource.descriptor
        override val capabilities get() = connection.capabilities
        override val requiresVersionedInput get() = connection.supportsResize
        private val stopped = AtomicBoolean()
        private val activated = AtomicBoolean()
        private val completion = CompletableFuture<Unit>()
        private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(64),
            ThreadFactory { Thread(it, "android-desktop-input").apply { isDaemon = true } })
        private val monitor = Executors.newSingleThreadScheduledExecutor { Thread(it, "android-desktop-monitor").apply { isDaemon = true } }
        private val preparation = Executors.newSingleThreadExecutor { Thread(it, "android-desktop-surface").apply { isDaemon = true } }
        private val outputs = CopyOnWriteArrayList<ProjectionVideoOutput>()
        private val resizeLock = Any()
        private var manualConfig = savedConfig // Updated/read under resizeLock after construction.
        private var viewportSubscription: AutoCloseable? = null
        private var resizeTask: ScheduledFuture<*>? = null
        private var resizeInFlight = false
        private var failedConfig: DesktopDisplayConfig? = null
        @Volatile private var config = if (adaptiveSize()) browserViewport()?.let {
            DesktopDisplayConfig.forViewport(it.width, it.height, DesktopDisplayConfig.dpiForScale(it.scale))
        } ?: savedConfig.copy(dpi = DesktopDisplayConfig.BASE_DPI) else savedConfig
        private var desiredConfig = config
        @Volatile private var resizing = false
        @Volatile var switchingApp = false
            private set
        private var pendingApp: CompletableFuture<Unit>? = null
        private var heldTouch = false
        @Volatile private var awaitingAppTouchRelease = false
        private var awaitingResizeFrame = false // Only the IPC worker changes this flag.
        @Volatile private var inputGeneration = 0L
        @Volatile private var video: ProjectionVideoOutput? = null
        @Volatile private var started = false
        @Volatile private var failure: String? = null
        @Volatile private var startupCleanupFailure: Throwable? = null
        @Volatile private var lastProgress = System.nanoTime()
        private var lastFrameReadyAt = 0L
        @Volatile private var lifecycleFailure: ProjectionFailure? = null
        @Volatile private var helperState: DesktopSessionState? = null
        override val state get() = ProjectionSessionState(
            when { completion.isDone -> if (lifecycleFailure != null) ProjectionPhase.FAILED else ProjectionPhase.STOPPED
                stopped.get() -> ProjectionPhase.STOPPING
                started && !resizing && video?.hasFrame == true -> ProjectionPhase.RUNNING
                started -> ProjectionPhase.NEGOTIATING
                else -> ProjectionPhase.CONNECTING }, capabilities, inputReady, lifecycleFailure)
        val canLaunchApps get() = started && !stopped.get() && connection.supportsAppLaunch
        val desktopIdle get() = helperState?.desktopIdle == true
        override val inputReady get() = !desktopIdle && started && !stopped.get() && !resizing && !switchingApp && !awaitingAppTouchRelease && video?.hasFrame == true && video?.hasPublishedFrame == true &&
            (capabilities.maxTouchContacts > 0 || capabilities.backButton)
        override val statusText: String get() = failure ?: when {
            stopped.get() -> context.getString(R.string.desktop_stopping)
            switchingApp -> context.getString(R.string.desktop_app_switching)
            resizing -> context.getString(R.string.desktop_resizing)
            desktopIdle -> context.getString(R.string.web_desktop_idle)
            !started || video?.hasFrame != true -> context.getString(R.string.desktop_preparing)
            !WebSession.hasViewer || video?.hasPublishedFrame != true -> context.getString(R.string.desktop_waiting_browser)
            else -> context.getString(R.string.desktop_connected_size, connection.uid, config.width, config.height, config.dpi)
        }

        override fun activate() {
            if (stopped.get() || !activated.compareAndSet(false, true)) return
            synchronized(appLock) {
                val target = selectedApp()
                enqueue {
                    val initial = config
                    val output = output(initial).also { outputs.add(it); video = it }
                    connection.start(output.surface, target, initial, systemNavigation)
                    if (stopped.get()) return@enqueue
                    output.activate()
                    lastFrameReadyAt = System.nanoTime()
                    started = true
                    synchronized(resizeLock) { scheduleResize() }
                }
                if (!stopped.get()) currentSession = this
            }
            val subscription = subscribeViewport { viewport -> synchronized(resizeLock) {
                if (!stopped.get()) {
                    val next = if (!adaptiveSize()) manualConfig else if (viewport != null)
                        DesktopDisplayConfig.forViewport(viewport.width, viewport.height, DesktopDisplayConfig.dpiForScale(viewport.scale)) else desiredConfig
                    if (next != desiredConfig) {
                        desiredConfig = next
                        failedConfig = null
                        scheduleResize()
                    }
                }
            } }
            synchronized(resizeLock) {
                if (stopped.get()) subscription.close() else viewportSubscription = subscription
            }
            try { monitor.scheduleWithFixedDelay({
                if (stopped.get()) return@scheduleWithFixedDelay
                if (System.nanoTime() - lastProgress > TimeUnit.SECONDS.toNanos(15)) {
                    fail(DesktopException(DesktopErrorCode.DISCONNECTED, "No IPC progress for 15 seconds"))
                } else enqueue {
                    if (!started) return@enqueue
                    video?.failure?.let { throw it }
                    val dependency = backend.probe()
                    if (dependency is SourceAvailability.Unavailable) {
                        throw DesktopException(
                            if (dependency.failure.category == ProjectionErrorCategory.PERMISSION) DesktopErrorCode.PERMISSION_DENIED
                            else DesktopErrorCode.DISCONNECTED,
                            dependency.reason,
                        )
                    }
                    refreshHelperState()
                    val frameReady = video?.hasFrame == true
                    val now = System.nanoTime()
                    // WebRTC may have bypassed local decoding entirely. Give its JPEG
                    // replacement time to render after the browser detaches that stream.
                    if (frameReady) lastFrameReadyAt = now
                    if (awaitingResizeFrame && frameReady) {
                        awaitingResizeFrame = false
                        finishResize()
                    }
                    projectionSessions.changed(this)
                    desktopCheck(frameReady || now - lastFrameReadyAt < TimeUnit.MILLISECONDS.toNanos(firstFrameTimeoutMillis), DesktopErrorCode.NO_FRAME) {
                        "No decoded or browser-displayed frame within $firstFrameTimeoutMillis ms"
                    }
                }
            }, 500, 500, TimeUnit.MILLISECONDS) } catch (error: RejectedExecutionException) {
                if (!stopped.get()) throw error
            }
        }

        private fun refreshHelperState() {
            val wasIdle = desktopIdle
            helperState = connection.healthy()
            if (!wasIdle && desktopIdle) {
                synchronized(resizeLock) {
                    inputGeneration++
                    heldTouch = false
                    awaitingAppTouchRelease = false
                }
                connection.cancelInput()
            }
        }

        fun switchApp(component: String): CompletableFuture<Unit> {
            val result = CompletableFuture<Unit>()
            synchronized(resizeLock) {
                if (stopped.get()) return result.also { it.completeExceptionally(CancellationException("Desktop stopped")) }
                if (switchingApp) return result.also { it.completeExceptionally(IllegalStateException("Application switch in progress")) }
                if (!connection.supportsAppLaunch) return result.also {
                    it.completeExceptionally(DesktopException(DesktopErrorCode.UNSUPPORTED_CAPABILITY, "App launching was not negotiated"))
                }
                switchingApp = true
                pendingApp = result
                awaitingAppTouchRelease = awaitingAppTouchRelease || heldTouch
                inputGeneration++
            }
            projectionSessions.changed(this)
            enqueue {
                var error: Throwable? = null
                try {
                    connection.launchApp(component)
                    refreshHelperState()
                    synchronized(appLock) {
                        if (stopped.get() || currentSession !== this) throw CancellationException("Desktop stopped")
                        preferences.edit { putString("component", component) }
                    }
                    failure = null
                    lastFailure = null
                    lastError = null
                } catch (caught: Throwable) {
                    error = caught
                    if (!stopped.get()) {
                        val category = desktopFailure(caught).category
                        if (category in setOf(DesktopErrorCode.APP_UNAVAILABLE, DesktopErrorCode.LAUNCH_FAILED, DesktopErrorCode.INVALID_ARGUMENT)) {
                            failure = recordFailure(caught)
                        } else fail(caught)
                    }
                } finally {
                    synchronized(resizeLock) { switchingApp = false; pendingApp = null }
                    projectionSessions.changed(this)
                    if (error == null) result.complete(Unit) else result.completeExceptionally(error)
                }
            }
            return result
        }

        fun configureDisplay(next: DesktopDisplayConfig) = synchronized(resizeLock) {
            if (stopped.get()) return@synchronized
            manualConfig = next
            if (!adaptiveSize()) {
                desiredConfig = next
                // Explicitly saving again retries a failed allocation for the same size.
                failedConfig = null
                scheduleResize()
            }
        }

        /** Called under resizeLock. Size changes replace one pending request, never fill the IPC queue. */
        private fun scheduleResize() {
            resizeTask?.cancel(false)
            if (stopped.get() || !started || !connection.supportsResize || resizeInFlight ||
                desiredConfig == config || desiredConfig == failedConfig) return
            resizeTask = monitor.schedule({ prepareResize() }, resizeDelayMillis, TimeUnit.MILLISECONDS)
        }

        private fun prepareResize() {
            synchronized(resizeLock) {
                if (stopped.get() || resizeInFlight || desiredConfig == config || desiredConfig == failedConfig) return
                val requested = desiredConfig
                resizeInFlight = true
                preparation.execute {
                    val candidate = try { output(requested).also { outputs.add(it) } } catch (error: Throwable) {
                        if (generateSequence(error) { it.cause }.any { it is ProjectionCleanupException }) fail(error)
                        else if (!stopped.get()) {
                            synchronized(resizeLock) {
                                recordFailure(error)
                                failure = context.getString(R.string.desktop_resize_failed, config.width, config.height)
                                failedConfig = requested
                                finishResize()
                            }
                            projectionSessions.changed(this)
                        }
                        return@execute
                    }
                    synchronized(resizeLock) {
                        if (stopped.get()) return@execute // Stop owns all prepared outputs, including this one.
                        resizing = true
                        inputGeneration++
                    }
                    projectionSessions.changed(this)
                    enqueue {
                        connection.resize(candidate.surface, requested)
                        if (stopped.get()) return@enqueue
                        val previous = video
                        config = requested
                        candidate.activate()
                        video = candidate
                        lastFrameReadyAt = System.nanoTime()
                        awaitingResizeFrame = true
                        failure = null
                        lastFailure = null
                        lastError = null
                        if (previous != null) closeOutput(previous)
                        projectionSessions.changed(this)
                    }
                }
            }
        }

        private fun finishResize() = synchronized(resizeLock) {
            resizing = false
            resizeInFlight = false
            scheduleResize()
        }

        private fun closeOutput(output: ProjectionVideoOutput) {
            try { output.close(); outputs.remove(output) } catch (error: Throwable) {
                throw ProjectionCleanupException("Desktop output release unconfirmed", error)
            }
        }

        private fun enqueue(block: () -> Unit): Boolean {
            if (stopped.get()) return false
            return try {
                worker.execute {
                    if (!stopped.get()) try { block(); lastProgress = System.nanoTime() } catch (error: Throwable) { fail(error) }
                }
                true
            } catch (_: RejectedExecutionException) {
                if (!stopped.get()) fail(DesktopException(DesktopErrorCode.INPUT_QUEUE_FULL, "Desktop input queue overflow"))
                false
            }
        }
        override fun touch(contacts: List<ProjectionContact>): Boolean {
            val generation: Long
            synchronized(resizeLock) {
                if (capabilities.maxTouchContacts == 0 || (!inputReady && contacts.any { it.down }) ||
                    contacts.size > capabilities.maxTouchContacts || contacts.map { it.id }.distinct().size != contacts.size ||
                    contacts.any { it.id !in 0..31 || !it.x.isFinite() || !it.y.isFinite() || it.x !in 0.0..1.0 || it.y !in 0.0..1.0 }) return false
                heldTouch = contacts.any { it.down }
                if (!heldTouch) awaitingAppTouchRelease = false
                generation = inputGeneration
            }
            val copy = contacts.toList()
            return enqueue {
                if (generation == inputGeneration && started && !resizing && (copy.none { it.down } || inputReady)) connection.touch(copy)
            }
        }
        override fun input(event: ProjectionInput): Boolean {
            val generation = inputGeneration
            return when {
                event == ProjectionInput.Release -> cancelInput(ProjectionCancelReason.USER_REQUEST)
                event is ProjectionInput.Key && event.key == "BrowserBack" && capabilities.backButton && inputReady ->
                    if (event.down) {
                        enqueue { if (generation == inputGeneration && inputReady) { connection.back(); refreshHelperState(); projectionSessions.changed(this) } }
                    } else true
                else -> false
            }
        }
        override fun cancelInput(reason: ProjectionCancelReason): Boolean {
            val generation = synchronized(resizeLock) {
                heldTouch = false
                awaitingAppTouchRelease = false
                inputGeneration
            }
            return enqueue { if (started && generation == inputGeneration) connection.cancelInput() }
        }
        private fun fail(error: Throwable) {
            lifecycleFailure = desktopFailure(error).projectionFailure()
            // A failed video constructor may already have lost its object reference while
            // retaining a GL thread/Surface. Never release runtime ownership in that case.
            if (generateSequence(error) { it.cause }.any { it is ProjectionCleanupException }) startupCleanupFailure = error
            failure = recordFailure(error)
            stop().whenComplete { _, cleanup ->
                if (cleanup == null) projectionSessions.ended(this)
                else { failure = recordFailure(DesktopException(DesktopErrorCode.CLEANUP_FAILED, cleanup.toString(), cleanup)) }
            }
        }
        override fun stop(): CompletableFuture<Unit> {
            if (!stopped.compareAndSet(false, true)) return completion
            synchronized(appLock) { if (currentSession === this) currentSession = null }
            val cancelled = synchronized(resizeLock) {
                switchingApp = false
                pendingApp.also { pendingApp = null }
            }
            cancelled?.completeExceptionally(CancellationException("Desktop stopped"))
            projectionSessions.changed(this)
            synchronized(resizeLock) {
                viewportSubscription?.close(); viewportSubscription = null
                resizeTask?.cancel(false)
                monitor.shutdownNow()
                preparation.shutdown()
            }
            worker.queue.clear()
            worker.shutdown()
            CompletableFuture.runAsync {
                try {
                    check(worker.awaitTermination(5, TimeUnit.SECONDS)) { "Desktop IPC did not stop" }
                    // Helper releases gestures/display and exits before the consumer Surface is released.
                    connection.close()
                    check(preparation.awaitTermination(15, TimeUnit.SECONDS)) { "Desktop Surface preparation did not stop" }
                    outputs.toList().forEach(::closeOutput)
                    startupCleanupFailure?.let { throw it }
                    completion.complete(Unit)
                    projectionSessions.changed(this)
                } catch (error: Throwable) {
                    lifecycleFailure = ProjectionFailure(ProjectionErrorCategory.CLEANUP, error.toString(), "desktop")
                    failure = recordFailure(DesktopException(DesktopErrorCode.CLEANUP_FAILED, error.toString(), error))
                    completion.completeExceptionally(ProjectionCleanupException("Virtual desktop cleanup unconfirmed", error))
                    projectionSessions.changed(this)
                }
            }
            return completion
        }
    }

    companion object {
        fun launcherIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    }
}
