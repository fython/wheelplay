package moe.feng.wheelplay.projection.desktop

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DesktopLaunchTaskTest {
    private val target = ComponentName("tv.danmaku.bili", "tv.danmaku.bili.MainActivityV2")
    private val resolver = ComponentName("com.vivo.doubleinstance", "com.vivo.doubleinstance.DoubleAppResolverActivity")
    private fun task(component: ComponentName) = ActivityManager.RunningTaskInfo().apply {
        baseActivity = component
        topActivity = component
        baseIntent = Intent("android.intent.action.CHOOSER_DOUBLE_APP").setComponent(component)
    }
    private fun resolverInfo() = ActivityInfo().apply {
        packageName = resolver.packageName; name = resolver.className; enabled = true
        applicationInfo = ApplicationInfo().apply { flags = ApplicationInfo.FLAG_SYSTEM; uid = 1000; enabled = true }
    }

    @Test fun reuseRequiresExactEntryPointAndOwnedSecondaryDisplay() {
        val existing = task(target).apply { taskId = 42 }
        assertTrue(isReusableDesktopTask(existing, 8, 8, target))
        assertFalse(isReusableDesktopTask(existing, 0, 8, target))
        assertFalse(isReusableDesktopTask(existing, 0, 0, target))
        assertFalse(isReusableDesktopTask(existing, 9, 8, target))
        assertFalse(isReusableDesktopTask(existing, 8, 8, ComponentName(target.packageName, "Other")))
        existing.taskId = 0
        assertFalse(isReusableDesktopTask(existing, 8, 8, target))
    }

    @Test fun targetMustBeOnOwnedVirtualDisplay() {
        assertTrue(isDesktopLaunchTask(task(target), 8, 8, target.packageName) { null })
        assertFalse(isDesktopLaunchTask(task(target), 0, 8, target.packageName) { null })
        assertFalse(isDesktopLaunchTask(task(target), 0, 0, target.packageName) { null })
    }

    @Test fun systemCloneChooserCanBeStreamedBeforeTargetStarts() {
        assertTrue(isDesktopLaunchTask(task(resolver), 8, 8, target.packageName) { resolverInfo() })
        assertFalse(isDesktopLaunchTask(task(resolver), 0, 8, target.packageName) { resolverInfo() })
    }

    @Test fun unrelatedOrUntrustedTasksDoNotHideLaunchFailure() {
        val task = task(resolver)
        assertFalse(isDesktopLaunchTask(task, 8, 8, target.packageName) { null })
        assertFalse(isDesktopLaunchTask(task, 8, 8, target.packageName) {
            resolverInfo().apply { applicationInfo.flags = 0 }
        })
        assertFalse(isDesktopLaunchTask(task, 8, 8, target.packageName) {
            resolverInfo().apply { applicationInfo.uid = 10324 }
        })
        task.baseIntent.action = Intent.ACTION_MAIN
        assertFalse(isDesktopLaunchTask(task, 8, 8, target.packageName) { resolverInfo() })
        task.baseIntent.action = "android.intent.action.CHOOSER_DOUBLE_APP"
        task.topActivity = target
        assertFalse(isDesktopLaunchTask(task, 8, 8, target.packageName) { resolverInfo() })
        val home = task(ComponentName("com.bbk.launcher2", "com.bbk.launcher2.Launcher"))
        assertFalse(isDesktopLaunchTask(home, 8, 8, target.packageName) { resolverInfo() })
    }
}
