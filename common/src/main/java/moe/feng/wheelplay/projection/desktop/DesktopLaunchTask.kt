package moe.feng.wheelplay.projection.desktop

import android.app.ActivityManager
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import androidx.annotation.RequiresApi

/** Reuse only the requested entry point on our display, never a task on the phone. */
@RequiresApi(29)
internal fun isReusableDesktopTask(task: ActivityManager.RunningTaskInfo, taskDisplayId: Int,
    displayId: Int, activity: ComponentName): Boolean = displayId > 0 && taskDisplayId == displayId && task.taskId > 0 &&
    (task.baseIntent.component == activity || task.baseActivity == activity)

/** A system app chooser is a launch step which needs the virtual screen's video and input. */
@RequiresApi(29)
internal fun isDesktopLaunchTask(
    task: ActivityManager.RunningTaskInfo,
    taskDisplayId: Int,
    displayId: Int,
    targetPackage: String,
    activityInfo: (ComponentName) -> ActivityInfo?,
): Boolean {
    if (displayId <= 0 || taskDisplayId != displayId) return false
    if (task.baseActivity?.packageName == targetPackage) return true

    // OriginOS interposes this chooser even for an explicit component in the host user.
    // Do not accept an arbitrary foreground app, system launcher or same-named third-party app.
    val resolver = ComponentName("com.vivo.doubleinstance", "com.vivo.doubleinstance.DoubleAppResolverActivity")
    if (task.baseActivity != resolver || task.topActivity != resolver ||
        task.baseIntent.action != "android.intent.action.CHOOSER_DOUBLE_APP") return false
    val info = activityInfo(resolver) ?: return false
    return info.desktopComponent == resolver && info.enabled && info.applicationInfo.enabled &&
        info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
        info.applicationInfo.uid % 100000 == 1000
}
