package moe.feng.wheelplay.projection.desktop

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.Surface
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Shizuku constructs this Binder in its shell/root app_process, not an Android Service. */
@Keep
@RequiresApi(29)
class ShizukuDesktopUserService(context: Context) : IDesktopService.Stub() {
    private val hostUid = context.applicationInfo.uid
    private val shellContext = context.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY)
    private val displays = DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply {
        isAccessible = true
    }.newInstance(shellContext)
    private val lock = Any()
    @Volatile private var token: String? = null
    private var owner: IBinder? = null
    private var display: VirtualDisplay? = null
    private var surface: Surface? = null
    @Volatile private var lastHeartbeat = SystemClock.elapsedRealtime()
    @Volatile private var used = false
    private val taskDisplayId = Class.forName("android.app.TaskInfo").getField("displayId")
    private val inputClass = Class.forName("android.hardware.input.InputManager")
    // getInstance() moved out of InputManager on newer Android versions. The context service
    // retains the public wrapper on both old and new systems, including shell UserServices.
    private val inputManager = requireNotNull(shellContext.getSystemService(android.hardware.input.InputManager::class.java))
    private val injectMethod = inputClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    private val setDisplay = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    private var negotiated: DesktopServiceInfo? = null
    private var config: DesktopDisplayConfig? = null
    @Volatile private var layoutRevision = DesktopProtocol.LAYOUT
    private var sessionFeatures = 0L
    private var lastToken: String? = null
    private var sessionFailure: DesktopStatus? = null
    private var actualDisplay: DesktopDisplayInfo? = null
    private var lastInputEpoch = 0
    private var touches: DesktopTouch? = null
    @Volatile private var touchQueue: DesktopTouchQueue? = null
    private val idleTracker = DesktopIdleTracker()
    private var visibilityWarningLogged = false
    private val death = IBinder.DeathRecipient { terminate() }
    private val watchdog = Executors.newSingleThreadScheduledExecutor()

    init {
        check(Process.myUid() == 2000 || Process.myUid() == 0)
        watchdog.scheduleWithFixedDelay({
            val expired = SystemClock.elapsedRealtime() - lastHeartbeat > if (used) 10_000 else 30_000
            // Do not acquire the IPC lock here: a stuck system call must not block the
            // watchdog too. Kernel Binder death destroys the display and its input target.
            if (expired) Process.killProcess(Process.myPid())
        }, 1, 1, TimeUnit.SECONDS)
    }

    private fun <T> hostCall(block: () -> T): T {
        desktopCheck(Binder.getCallingUid() == hostUid, DesktopErrorCode.PERMISSION_DENIED) { "Caller does not own this helper" }
        val identity = Binder.clearCallingIdentity()
        try { return synchronized(lock, block) } finally { Binder.restoreCallingIdentity(identity) }
    }

    private fun statusCall(block: () -> Unit) = desktopServiceStatus { hostCall(block) }

    override fun hello(version: Int, hostFeatures: Long, requiredFeatures: Long): DesktopHandshakeResult = DesktopHandshakeResult().apply {
        status = statusCall {
            desktopCheck(negotiated == null && !used, DesktopErrorCode.INVALID_STATE) { "Handshake already completed" }
            desktopCheck(Build.VERSION.SDK_INT >= 29, DesktopErrorCode.UNSUPPORTED_CAPABILITY) { "Android 10 or later required" }
            info = DesktopNegotiation.negotiate(version = version, requested = hostFeatures, helperUid = Process.myUid(), required = requiredFeatures,
                available = DesktopFeatures.availableOn(Build.VERSION.SDK_INT))
                .also { negotiated = it }
        }
    }

    private fun requireFeature(feature: Long) {
        desktopCheck((if (used) sessionFeatures else negotiated?.enabledFeatures ?: 0L) and feature == feature,
            DesktopErrorCode.UNSUPPORTED_CAPABILITY) { "Operation was not negotiated: $feature" }
    }

    override fun start(session: String, client: IBinder, target: Surface, config: DesktopStartConfig): DesktopStartResult = DesktopStartResult().apply {
        status = desktopServiceStatus {
            display = startDisplay(session, client, target, config)
            enabledFeatures = sessionFeatures
        }
    }

    private fun startDisplay(session: String, client: IBinder, target: Surface,
        request: DesktopStartConfig): DesktopDisplayInfo = hostCall {
        desktopCheck(negotiated != null && !used && token == null, DesktopErrorCode.INVALID_STATE) { "Handshake required; helper may only start once" }
        val capabilities = checkNotNull(negotiated)
        val requested = DesktopDisplayConfig(width = request.width, height = request.height, dpi = request.dpi)
        val enabled = request.enabledWithin(capabilities.enabledFeatures)
        require(session.length in 16..128 && target.isValid)
        val intent = appIntent(request.component)
        used = true; token = session; lastToken = session; owner = client; surface = target
        sessionFeatures = enabled
        config = requested
        touches = DesktopTouch(requested, ::inject)
        try {
            client.linkToDeath(death, 0)
            val flags = DesktopDisplayFlags.create(Build.VERSION.SDK_INT, enabled and DesktopFeatures.SYSTEM_DECORATIONS != 0L)
            val virtualDisplay = desktopOperation(DesktopErrorCode.DISPLAY_FAILED) {
                // AOSP DisplayManager hidden flags are intentionally used by this shell-UID service.
                // Their bits are version-gated by DesktopDisplayFlags; SDK IntDef omits them.
                @android.annotation.SuppressLint("WrongConstant")
                val created = displays.createVirtualDisplay("WheelPlay Android desktop", requested.width,
                    requested.height, requested.dpi, target, flags)
                requireNotNull(created) { "Virtual displays are unsupported" }
            }.also { display = it }
            val displayId = virtualDisplay.display.displayId
            desktopCheck(displayId > 0, DesktopErrorCode.DISPLAY_FAILED) { "Refusing the default display" }
            desktopCheck(layoutValid(), DesktopErrorCode.LAYOUT_CHANGED) { "Unsupported display layout" }
            actualDisplay = displayInfo()
            launchOnDisplay(intent, displayId)
            // DisplayManager publishes the display before WindowManager creates DisplayContent.
            // IWindowManager silently ignores policies for a display it does not know yet. A task
            // on this display proves WM has adopted it; apply before exposing the input queue.
            configureWindowPolicies(displayId)
            desktopCheck(layoutValid(), DesktopErrorCode.LAYOUT_CHANGED) { "Unsupported display layout after launch" }
            lastHeartbeat = SystemClock.elapsedRealtime()
            // The queue also owns Back's epoch barrier when touch was not negotiated.
            touchQueue = DesktopTouchQueue(
                process = { frame -> synchronized(lock) {
                    // A synchronous stop can overtake pending oneway calls. Never inject after release.
                    if (token == session && display != null) {
                        owned(session, frame.layout)
                        requireFeature(DesktopFeatures.TOUCH)
                        require(frame.ids.size <= capabilities.maxTouchContacts)
                        checkNotNull(touches).update(frame.ids, frame.xs, frame.ys, frame.down)
                    }
                } },
                cancel = { synchronized(lock) { if (token == session && display != null) touches?.cancel() } },
                diagnose = { Log.w("ShizukuDesktop", "Touch error ${it.code}: ${it.diagnostic}", it) },
                operationLock = lock,
            )
            displayInfo().also { actualDisplay = it }
        } catch (failure: Throwable) {
            sessionFailure = desktopServiceStatus { throw failure }
            try { release() } catch (cleanup: Throwable) {
                sessionFailure = desktopServiceStatus { throw cleanup }
                cleanup.addSuppressed(failure); throw cleanup
            }
            throw failure
        }
    }

    private fun appIntent(component: String): Intent {
        val activity = requireNotNull(ComponentName.unflattenFromString(component))
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(activity)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val info = shellContext.packageManager.resolveActivity(intent, 0)?.activityInfo
        desktopCheck(info?.isDesktopLaunchable == true, DesktopErrorCode.APP_UNAVAILABLE) { "Application cannot be launched" }
        return intent
    }

    private fun launchOnDisplay(intent: Intent, displayId: Int) {
        desktopCheck(displayId > 0 && display?.display?.displayId == displayId, DesktopErrorCode.DISPLAY_FAILED) {
            "Refusing launch outside the owned display"
        }
        val activity = checkNotNull(intent.component)
        val activities = shellContext.getSystemService(ActivityManager::class.java)
        val options = ActivityOptions.makeBasic().apply { launchDisplayId = displayId }.toBundle()
        val existing = activities.getRunningTasks(100).firstOrNull {
            isReusableDesktopTask(it, taskDisplayId.getInt(it), displayId, activity)
        }
        desktopOperation(DesktopErrorCode.LAUNCH_FAILED) {
            if (existing == null) startActivity(intent, options)
            else {
                // Keep the app's back stack when switching back. Only tasks proven to
                // belong to this display may be brought forward; never move phone tasks.
                val manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
                Class.forName("android.app.IActivityManager").getMethod("moveTaskToFront",
                    Class.forName("android.app.IApplicationThread"), String::class.java,
                    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Bundle::class.java)
                    .invoke(manager, null, "com.android.shell", existing.taskId, 0, options)
            }
        }
        val deadline = SystemClock.elapsedRealtime() + 2_000
        while (true) {
            // A target left in the background is not a successful switch. A known
            // system clone chooser is allowed so the user can finish selection remotely.
            val foreground = activities.getRunningTasks(100).firstOrNull { taskDisplayId.getInt(it) == displayId }
            if (foreground != null && isDesktopLaunchTask(foreground, displayId, displayId, activity.packageName) { component ->
                    runCatching { shellContext.packageManager.getActivityInfo(component, 0) }.getOrNull()
                }) return
            desktopCheck(SystemClock.elapsedRealtime() < deadline, DesktopErrorCode.LAUNCH_FAILED) {
                "Application did not become foreground on the virtual display"
            }
            Thread.sleep(50)
        }
    }

    override fun launchApp(session: String, layout: Int, inputEpoch: Int, component: String) = statusCall {
        owned(session, layout)
        requireFeature(DesktopFeatures.LAUNCH_APP)
        checkNotNull(touchQueue).barrier(inputEpoch) {
            // Advance input even when application validation fails, so the host can
            // keep using this display without an ambiguous cancellation epoch.
            val intent = appIntent(component)
            launchOnDisplay(intent, checkNotNull(display).display.displayId)
            desktopCheck(layoutValid(), DesktopErrorCode.LAYOUT_CHANGED) { "Layout changed during application launch" }
            lastHeartbeat = SystemClock.elapsedRealtime()
        }
    }

    private fun configureWindowPolicies(displayId: Int) {
        desktopCheck(displayId > 0 && display?.display?.displayId == displayId, DesktopErrorCode.DISPLAY_FAILED) {
            "Refusing window policies outside the owned display"
        }
        if (Build.VERSION.SDK_INT < 31) return // Orientation policy API added in Android 12.
        desktopOperation(DesktopErrorCode.DISPLAY_FAILED) {
            // A shell app_process has no ApplicationSharedMemory/ActivityThread initialization.
            // WindowManagerGlobal initializes app-only state on newer ROMs; bind directly instead.
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "window") as IBinder
            val windowManager = Class.forName("android.view.IWindowManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            val windowManagerClass = Class.forName("android.view.IWindowManager")
            if (Build.VERSION.SDK_INT >= 33) {
                // Match DesktopDisplayFlags' trusted-display path. IME placement is independent
                // of system decorations; the default fallback otherwise puts it on the phone.
                val localImePolicy = 0 // WindowManager.DISPLAY_IME_POLICY_LOCAL (hidden API).
                windowManagerClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType).invoke(windowManager, displayId, localImePolicy)
                val actualImePolicy = windowManagerClass.getMethod("getDisplayImePolicy", Int::class.javaPrimitiveType)
                    .invoke(windowManager, displayId) as Int
                check(actualImePolicy == localImePolicy) {
                    "Virtual display $displayId rejected local IME policy: $actualImePolicy"
                }
                Log.i("ShizukuDesktop", "Display $displayId IME policy LOCAL applied")
            }
            // The browser owns the display's dimensions. Let WM handle app orientation inside
            // that canvas (including portrait letterboxing), without rotating the output Surface.
            // On vivo, the default secondary-display policy retains the old portrait bounds when
            // a video requests landscape. This policy makes WM recompute those bounds on every
            // request, including repeated fullscreen entry/exit, and survives display.resize().
            windowManagerClass
                .getMethod("setIgnoreOrientationRequest", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .invoke(windowManager, displayId, true)
        }
    }

    private fun startActivity(intent: Intent, options: Bundle) {
        // A UserService has no registered application thread. Context.startActivity supplies
        // an invalid caller; call the shell API with a null caller and an explicit host user.
        val manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
        val method = Class.forName("android.app.IActivityManager").getMethod("startActivityAsUser",
            Class.forName("android.app.IApplicationThread"), String::class.java, Intent::class.java,
            String::class.java, IBinder::class.java, String::class.java, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Class.forName("android.app.ProfilerInfo"), Bundle::class.java, Int::class.javaPrimitiveType)
        val result = method.invoke(manager, null, "com.android.shell", intent, null, null, null, 0, 0, null, options, hostUid / 100000) as Int
        check(result in 0..3) { "Application launch rejected ($result)" }
    }

    private fun owned(session: String, layout: Int) {
        desktopCheck(token == session && layout == layoutRevision && display != null, DesktopErrorCode.STALE_SESSION) { "Stale desktop session/layout" }
        sessionFailure?.throwIfError()
        if (!layoutValid()) {
            runCatching { touches?.cancel() }
            throw DesktopException(DesktopErrorCode.LAYOUT_CHANGED, "Display layout changed; reconnect the virtual desktop")
        }
    }

    private fun layoutValid(): Boolean {
        val expected = config ?: return false
        val screen = display?.display ?: return false
        if (screen.displayId <= 0 || !screen.isValid || screen.rotation != Surface.ROTATION_0) return false
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION") screen.getRealMetrics(metrics)
        return metrics.widthPixels == expected.width && metrics.heightPixels == expected.height &&
            metrics.densityDpi == expected.dpi
    }

    override fun touch(session: String, frame: DesktopTouchFrame) {
        // Only enqueue here: no privileged operation, display lock or synchronous reply on the Binder thread.
        if (Binder.getCallingUid() != hostUid || token != session || frame.layout != layoutRevision) return
        touchQueue?.offer(frame)
    }

    override fun back(session: String, layout: Int, inputEpoch: Int) = statusCall {
        owned(session, layout)
        requireFeature(DesktopFeatures.BACK)
        checkNotNull(touchQueue).barrier(inputEpoch) {
            val now = SystemClock.uptimeMillis()
            try { inject(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)) }
            finally { inject(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)) }
        }
    }

    private fun inject(event: InputEvent) = desktopOperation(DesktopErrorCode.INPUT_FAILED) {
        val id = display?.display?.displayId ?: error("No owned display")
        check(id > 0) { "Refusing input to the default display" }
        setDisplay.invoke(event, id) // Failure is fatal: never fall back to display 0.
        check(injectMethod.invoke(inputManager, event, 0) == true) { "Display input injection rejected; check manufacturer permissions" }
    }

    private fun displayInfo(): DesktopDisplayInfo {
        val screen = checkNotNull(display).display
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION") screen.getRealMetrics(metrics)
        return DesktopDisplayInfo().apply {
            displayId = screen.displayId; width = metrics.widthPixels; height = metrics.heightPixels
            dpi = metrics.densityDpi; rotation = screen.rotation; layoutRevision = this@ShizukuDesktopUserService.layoutRevision
        }
    }

    /** Read task visibility rather than task existence: Back may only background a task. */
    private fun visibleDesktopTask(): Boolean? = try {
        val id = checkNotNull(display).display.displayId
        check(id > 0)
        val manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
        val method = if (Build.VERSION.SDK_INT >= 31) "getAllRootTaskInfos" else "getAllStackInfos"
        val tasks = Class.forName("android.app.IActivityTaskManager").getMethod(method).invoke(manager) as List<*>
        tasks.filterNotNull().any { task ->
            task.javaClass.getField("displayId").getInt(task) == id &&
                task.javaClass.getField("visible").getBoolean(task) &&
                task.javaClass.getField("topActivity").get(task) != null
        }
    } catch (error: Exception) {
        // Some ROMs omit hidden visibility APIs. Keep manual app selection working;
        // inability to inspect tasks must neither stop the session nor claim it is empty.
        if (!visibilityWarningLogged) {
            visibilityWarningLogged = true
            Log.w("ShizukuDesktop", "Task visibility unavailable; automatic app picker disabled", error)
        }
        null
    }

    private fun snapshotState() = DesktopSessionState().apply {
        failure = touchQueue?.fault?.let { DesktopStatus(it.code, it.diagnostic.take(1024)) } ?: sessionFailure
            ?: if (this@ShizukuDesktopUserService.display != null && !layoutValid())
                DesktopStatus(DesktopErrorCode.LAYOUT_CHANGED.wire, "Display layout changed") else null
        phase = when {
            failure != null -> DesktopSessionState.FAILED
            this@ShizukuDesktopUserService.display != null -> DesktopSessionState.RUNNING
            used -> DesktopSessionState.STOPPED
            else -> DesktopSessionState.IDLE
        }
        desktopIdle = idleTracker.update(if (this@ShizukuDesktopUserService.display != null) visibleDesktopTask() else null,
            SystemClock.elapsedRealtime())
        enabledFeatures = sessionFeatures
        inputEpoch = touchQueue?.inputEpoch ?: lastInputEpoch
        display = if (this@ShizukuDesktopUserService.display != null) displayInfo() else actualDisplay
    }

    override fun healthy(session: String, layout: Int) = DesktopStateResult().apply {
        status = statusCall {
            try {
                owned(session, layout)
                touchQueue?.fault?.let { throw it }
                lastHeartbeat = SystemClock.elapsedRealtime()
            } catch (error: DesktopException) {
                if (session == token) sessionFailure = DesktopStatus(error.code, error.diagnostic.take(1024))
                throw error
            } finally { if (session == lastToken) state = snapshotState() }
        }
    }

    override fun getState(session: String) = DesktopStateResult().apply {
        status = statusCall {
            desktopCheck(session == lastToken, DesktopErrorCode.STALE_SESSION) { "Unknown desktop session" }
            state = snapshotState() // Intentionally does not renew lastHeartbeat.
        }
    }

    override fun cancelInput(session: String, layout: Int, inputEpoch: Int) = statusCall {
        owned(session, layout)
        checkNotNull(touchQueue).barrier(inputEpoch) {}
    }

    override fun resize(session: String, layout: Int, inputEpoch: Int, target: Surface,
        width: Int, height: Int, dpi: Int) = DesktopStateResult().apply {
        var adopted = false
        status = statusCall {
            owned(session, layout)
            requireFeature(DesktopFeatures.RESIZE_DISPLAY)
            val requested = DesktopDisplayConfig(width, height, dpi)
            desktopCheck(target.isValid, DesktopErrorCode.INVALID_ARGUMENT) { "Invalid replacement Surface" }
            val nextRevision = Math.incrementExact(layoutRevision)
            try {
                checkNotNull(touchQueue).barrier(inputEpoch) {
                    val current = checkNotNull(display)
                    desktopOperation(DesktopErrorCode.DISPLAY_FAILED) {
                        current.resize(width, height, requested.dpi)
                    }
                    config = requested
                    val deadline = SystemClock.elapsedRealtime() + 2_000
                    while (!layoutValid()) {
                        desktopCheck(SystemClock.elapsedRealtime() < deadline, DesktopErrorCode.LAYOUT_CHANGED) {
                            "Display did not reach requested ${width}x${height} within 2 seconds"
                        }
                        Thread.sleep(20)
                    }
                    desktopOperation(DesktopErrorCode.DISPLAY_FAILED) { current.surface = target }
                    val previous = surface
                    surface = target
                    adopted = true
                    previous?.release()
                    touches = DesktopTouch(requested, ::inject)
                    layoutRevision = nextRevision
                    actualDisplay = displayInfo()
                    lastHeartbeat = SystemClock.elapsedRealtime()
                    state = snapshotState()
                }
            } catch (error: Exception) {
                // The caller cannot safely resume the old layout after a partially applied resize.
                sessionFailure = desktopServiceStatus { throw error }
                throw error
            }
        }
        // This process owns only its received handle; the host retains its consumer until acknowledgement/death.
        if (!adopted) target.release()
    }

    override fun stop(session: String) = statusCall {
        desktopCheck(token == null || token == session, DesktopErrorCode.STALE_SESSION) { "Stale desktop session" }
        try { release() } catch (error: Throwable) {
            sessionFailure = desktopServiceStatus { throw error }
            throw error
        }
    }

    private fun release() = desktopOperation(DesktopErrorCode.CLEANUP_FAILED) {
        // Even rejected input must not prevent the display and its tasks from being destroyed.
        lastInputEpoch = touchQueue?.inputEpoch ?: lastInputEpoch
        sessionFailure = touchQueue?.fault?.let { DesktopStatus(it.code, it.diagnostic.take(1024)) } ?: sessionFailure
        touchQueue?.close(); touchQueue = null
        runCatching { touches?.cancel() }
        display?.release()
        display = null
        touches = null; config = null
        surface?.release(); surface = null
        owner?.let { runCatching { it.unlinkToDeath(death, 0) } }; owner = null
        token = null
    }

    override fun destroy() {
        // Shizuku's reserved transaction has no application result payload.
        val caller = Binder.getCallingUid()
        if (caller != hostUid && caller != 0 && caller != 2000) throw SecurityException("Caller cannot destroy this helper")
        Handler(Looper.getMainLooper()).postDelayed({ terminate() }, 100)
    }

    private fun terminate() {
        try { synchronized(lock) { release() } } finally {
            watchdog.shutdownNow()
            // Required by the Shizuku UserService contract. Process death also releases system-owned display tokens.
            Process.killProcess(Process.myPid())
        }
    }
}
