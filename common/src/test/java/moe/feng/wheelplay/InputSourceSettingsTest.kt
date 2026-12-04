package moe.feng.wheelplay

import android.content.Intent
import androidx.compose.ui.test.*
import com.shilapi.xcertplay.projection.*
import com.shilapi.xcertplay.web.WebSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CompletableFuture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "zh-rCN-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InputSourceSettingsTest : ComposeSettingsTest() {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test
    fun firstEntryRoutesToEveryBuiltInSourceAndSwitchingDoesNotConnect() {
        val controller = Robolectric.buildActivity(WheelPlayActivity::class.java).setup()
        try {
            SettingsNavigation.open(controller.get(), "输入源设置", compose)
            compose.onNodeWithTag("category:CONNECTION").assertExists()
            compose.onNodeWithTag("category:CARPLAY_DISPLAY").assertExists()
            compose.onNodeWithTag("choice:STREAM").assertDoesNotExist()
            for ((label, id, tag) in listOf(
                Triple("Android Auto", "android-auto", "aa:LOCAL"),
                Triple("CarLife", "carlife", "carlife:settings"),
                Triple("VNC", "vnc", "action:VNC"),
                Triple(app.getString(com.shilapi.xcertplay.shared.R.string.desktop_title), "android-desktop", "action:DESKTOP_DISPLAY"),
            )) {
                clickTag("settings:switch-source")
                compose.onNodeWithTag("settings:source-option:${WheelPlayPreferences.homeSource(app)}")
                    .assertIsSelected()
                compose.onNodeWithTag("settings:source-option:$id").performScrollTo().performClick()
                assertEquals(id, WheelPlayPreferences.homeSource(app))
                compose.onNodeWithTag(tag).assertExists()
                compose.onNodeWithTag("category:AUTHENTICATION").assertDoesNotExist()
                compose.onNodeWithTag("nav:settings").assertIsSelected()
                assertNull(shadowOf(controller.get()).nextStartedActivity)
                assertFalse(projectionSessions.hasSession())
                controller.recreate()
                compose.onNodeWithTag(tag).assertExists()
                clickTag("settings:back")
                compose.onNodeWithTag("category:SOURCE").assertTextContains(label, substring = true)
                clickTag("category:SOURCE")
                compose.onNodeWithTag(tag).assertExists()
            }
            clickTag("settings:switch-source")
            clickTag("settings:switch-source")
            compose.onNodeWithTag("settings:source-option:vnc").assertDoesNotExist()
            assertEquals("android-desktop", WheelPlayPreferences.homeSource(app))
            compose.onNodeWithTag("action:DESKTOP_DISPLAY").assertExists()
        } finally {
            controller.pause().stop().destroy()
            WebSession.stop()
        }
    }

    @Test
    fun missingCarPlayAuthenticationDoesNotRedirectOtherSourcesAndExplicitImportKeepsSelection() {
        WheelPlayPreferences.saveHomeSource(app, "vnc")
        val controller = Robolectric.buildActivity(WheelPlayActivity::class.java).setup()
        try {
            compose.onNodeWithTag("nav:service").assertIsSelected()
            compose.onNodeWithText("从 DiPlay APK 导入").assertDoesNotExist()
            compose.onNodeWithTag("nav:settings").performClick()
            compose.onNodeWithTag("category:SOURCE").assertExists()
            compose.onNodeWithTag("category:AUTHENTICATION").assertDoesNotExist()
            clickTag("category:SOURCE")
            compose.onNodeWithTag("action:VNC").assertExists()
            compose.runOnIdle { controller.newIntent(Intent(Intent.ACTION_VIEW)) }
            compose.onNodeWithText("从 DiPlay APK 导入").assertExists()
            assertEquals("vnc", WheelPlayPreferences.homeSource(app))
            compose.runOnIdle { controller.get().onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithTag("category:CARPLAY_DISPLAY").assertExists()
            clickTag("settings:back")
            clickTag("category:SOURCE")
            compose.onNodeWithTag("action:VNC").assertExists()
        } finally {
            controller.pause().stop().destroy()
            WebSession.stop()
        }
    }

    @Test
    fun selectionChangesKeepActiveSessionAndGenericStatusUsesItsCapabilities() {
        val active = object : ProjectionSession {
            override val descriptor = SourceDescriptor("vnc-tcp", "VNC test")
            override val capabilities = ProjectionCapabilities(setOf(VideoIngressKind.FRAMEBUFFER))
            override val inputReady = true
            override fun touch(contacts: List<ProjectionContact>) = false
            override fun stop() = CompletableFuture.completedFuture(Unit)
        }
        assertTrue(projectionSessions.adopt(active, emptySet()))
        WheelPlayPreferences.saveHomeSource(app, "vnc")
        val controller = Robolectric.buildActivity(WheelPlayActivity::class.java).setup()
        try {
            SettingsNavigation.open(controller.get(), "输入源设置", compose)
            clickTag("settings:switch-source")
            compose.onNodeWithText("Android Auto").performClick()
            assertSame(active, projectionSessions.snapshot())
            compose.onNodeWithText("当前正在运行：VNC test。切换所选输入源不会停止或发起连接。").assertExists()
            SettingsNavigation.open(controller.get(), "音频与麦克风", compose)
            compose.onNodeWithText("当前输入源不提供音频播放。").assertExists()
            compose.onNodeWithText("当前输入源不提供麦克风输入。").assertExists()
            assertSame(active, projectionSessions.snapshot())
        } finally {
            controller.pause().stop().destroy()
            projectionSessions.stop().join()
            WebSession.stop()
        }
    }
}
