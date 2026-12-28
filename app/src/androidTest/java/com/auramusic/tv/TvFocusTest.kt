package com.auramusic.tv

import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.SourceType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TvFocusTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun focused(label: String) {
        val node = (hasText(label) or hasContentDescription(label)) and isFocused()
        compose.waitUntil(10_000) {
            compose.onAllNodes(node).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(node).assertIsFocused()
    }

    private fun press(code: Int) {
        instrumentation.sendKeyDownUpSync(code)
        compose.waitForIdle()
    }

    @Test fun homeSearchSettingsAndPlayerDrawerRestoreFocus() {
        val app = instrumentation.targetContext.applicationContext as AuraMusicApp
        val prefs = app.preferences
        val initial = runBlocking { prefs.settingsFlow.first() }
        // A paused, local silent fixture keeps the Now Playing tab available offline.
        val audio = File.createTempFile("focus", ".wav", app.cacheDir)
        try {
            audio.writeBytes(ByteBuffer.allocate(16044).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(16036).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(16000)
            }.array())
            runBlocking {
                prefs.setTelemetryEnabled(false)
                prefs.setOnboardingCompleted(true)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                focused("曲库")
                press(KeyEvent.KEYCODE_DPAD_RIGHT)
                focused("搜索")
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                focused("A")
                press(KeyEvent.KEYCODE_BACK)
                focused("曲库")
                repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
                focused("设置")
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                focused("数据源与曲库")
                press(KeyEvent.KEYCODE_BACK)
                focused("曲库")
                scenario.onActivity {
                    val track = AudioTrack("fixture", "test", SourceType.LOCAL, audio.path,
                        audio.toURI().toString(), "Fixture", "Test", "Test", 1000)
                    it.playbackEngine.setQueueAndPlay(listOf(track), autoPlay = false)
                }
                compose.waitUntil(5000) { compose.onAllNodesWithText("正在播放").fetchSemanticsNodes().isNotEmpty() }
                repeat(2) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
                focused("正在播放")
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                focused("继续播放")
                press(KeyEvent.KEYCODE_MENU)
                focused("播放队列")
                press(KeyEvent.KEYCODE_BACK)
                focused("继续播放")
                scenario.onActivity { it.playbackEngine.clearQueue() }
            }
        } finally {
            audio.delete()
            runBlocking {
                prefs.setOnboardingCompleted(initial.hasCompletedOnboarding)
                prefs.setTelemetryEnabled(initial.telemetryEnabled)
            }
        }
    }
}
