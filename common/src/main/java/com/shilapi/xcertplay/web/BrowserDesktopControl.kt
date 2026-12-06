package com.shilapi.xcertplay.web

import com.shilapi.xcertplay.projection.*
import moe.feng.wheelplay.projection.desktop.AndroidDesktopSource
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Paired viewers can list/launch apps only in the currently owned desktop session. */
internal class BrowserDesktopControl(
    private val runtime: ProjectionRuntime,
    private val appExecutor: Executor = APP_EXECUTOR,
    private val loadApps: (AndroidDesktopSource) -> List<AndroidDesktopSource.BrowserApp> = AndroidDesktopSource::browserApps,
) {
    private fun current(): Triple<Long, ProjectionSession, AndroidDesktopSource>? {
        val state = runtime.controlSnapshot()
        if (!state.occupied || state.state.cleanup == ProjectionCleanup.UNCONFIRMED ||
            state.state.phase in setOf(ProjectionPhase.STOPPING, ProjectionPhase.STOPPED, ProjectionPhase.FAILED)) return null
        val session = state.session ?: return null
        val provider = runtime.sources().filterIsInstance<AndroidDesktopSource>().firstOrNull {
            it.browserState(session) != null
        } ?: return null
        return Triple(state.generation, session, provider)
    }

    fun snapshot(): JSONObject? {
        val (generation, session, provider) = current() ?: return null
        val state = provider.browserState(session) ?: return null
        return JSONObject().put("generation", generation).put("idle", state.idle)
            .put("switching", state.switching).put("selected", state.selected)
    }

    fun execute(action: String, generation: Long, component: String?, reply: (JSONObject) -> Unit) {
        fun result(value: String) = JSONObject().put("result", value).put("generation", generation)
        val (actual, session, provider) = current() ?: run { reply(result("stale")); return }
        if (actual != generation) { reply(result("stale")); return }
        fun stillCurrent(): Boolean = current()?.let {
            it.first == generation && it.second === session && it.third === provider
        } == true
        try {
            when (action) {
                "list" -> appExecutor.execute {
                    val response = try {
                        if (!stillCurrent()) result("stale") else {
                            val apps = JSONArray().apply {
                                loadApps(provider).forEach { app -> put(JSONObject().put("component", app.component)
                                    .put("label", app.label).put("packageName", app.packageName)) }
                            }
                            if (stillCurrent()) result("listed").put("apps", apps) else result("stale")
                        }
                    } catch (_: Exception) { result("failed") }
                    reply(response)
                }
                "launch" -> provider.launchBrowserApp(session, requireNotNull(component)).whenComplete { _, error ->
                    reply(result(if (error == null) "launched" else "failed"))
                }
                else -> reply(result("failed"))
            }
        } catch (_: Exception) { reply(result("failed")) }
    }

    companion object {
        // Package label loading can involve disk/Binder work. Bound queued refreshes,
        // share the worker across controllers, and release it when idle.
        private val APP_EXECUTOR = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            ArrayBlockingQueue(1), { task -> Thread(task, "desktop-app-list").apply { isDaemon = true } })
            .apply { allowCoreThreadTimeOut(true) }
    }
}
