package com.dimodori.app.ui.playerpip

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Framework/controller callback contracts on a debug fixture, not media tests.
 * Real video continuity/surfaces still require the device acceptance matrix.
 */
@RunWith(AndroidJUnit4::class)
class PlayerPipControllerTest {
    @Test
    fun dataBearingRemoteActionsReachReceiverAndOldSessionsAreIgnored() {
        ActivityScenario.launch(PipTestActivity::class.java).use { scenario ->
            lateinit var controller: PlayerPipController
            val pauses = AtomicInteger()
            val plays = AtomicInteger()
            val paused = CountDownLatch(1)
            val resumed = CountDownLatch(1)
            val newSessionPaused = CountDownLatch(1)
            fun send(activity: PipTestActivity, session: Int, action: String) {
                val intent = Intent("com.dimodori.app.pip.$action")
                    .setPackage(activity.packageName)
                    .setData(Uri.parse("dimodori://pip/$session/com.dimodori.app.pip.$action"))
                    .putExtra("pip_session", session)
                PendingIntent.getBroadcast(
                    activity, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ).send()
            }
            try {
                scenario.onActivity { activity ->
                    controller = PlayerPipController(activity)
                    controller.bind(
                        { pauses.incrementAndGet(); paused.countDown() },
                        { plays.incrementAndGet(); resumed.countDown() },
                        {},
                    )
                    send(activity, 1, "PAUSE")
                }
                assertTrue("PiP pause broadcast was not delivered", paused.await(3, TimeUnit.SECONDS))
                scenario.onActivity { send(it, 1, "PLAY") }
                assertTrue("PiP play broadcast was not delivered", resumed.await(3, TimeUnit.SECONDS))
                scenario.onActivity { activity ->
                    controller.bind(
                        { pauses.incrementAndGet(); newSessionPaused.countDown() },
                        { plays.incrementAndGet() }, {},
                    )
                    send(activity, 1, "PAUSE") // Cannot control the new player.
                    send(activity, 1, "PLAY")
                    send(activity, 2, "PAUSE")
                }
                assertTrue("New session pause was not delivered", newSessionPaused.await(3, TimeUnit.SECONDS))
                assertEquals(2, pauses.get())
                assertEquals(1, plays.get())
            } finally {
                scenario.onActivity { controller.destroy() }
            }
        }
    }

    @Test
    fun ineligibleOrPausedPlaybackDoesNotAutoEnterAndReturnDoesNotAutoPlay() {
        ActivityScenario.launch(PipTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val controller = PlayerPipController(activity)
                var pauses = 0
                var plays = 0
                val binding = controller.bind({ pauses++ }, { plays++ }, {})
                controller.update(binding, false, true, 16f / 9f, null)
                controller.onUserLeaveHint()
                controller.onPause()
                assertFalse(controller.showPipUi)
                assertEquals(1, pauses)
                controller.update(binding, true, false, 16f / 9f, null)
                controller.onUserLeaveHint()
                controller.onResume()
                assertFalse(controller.showPipUi)
                assertEquals(0, plays)
                controller.destroy()
            }
        }
    }

    @Test
    fun stopAfterPipClosesOnceAndRepeatedCallbacksCannotCloseAgain() {
        ActivityScenario.launch(PipTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val controller = PlayerPipController(activity)
                var closes = 0
                val binding = controller.bind({}, {}, { closes++ })
                controller.update(binding, true, true, 16f / 9f, null)
                controller.onModeChanged(true)
                controller.onStop()
                controller.onStop()
                controller.onModeChanged(false)
                controller.unbind(binding)
                assertEquals(1, closes)
                assertFalse(controller.showPipUi)
                controller.destroy()
            }
        }
    }

    @Test
    fun expandingWhileVisibleDoesNotCloseOrRestartPlayback() {
        ActivityScenario.launch(PipTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val controller = PlayerPipController(activity)
                var closes = 0
                var plays = 0
                controller.bind({}, { plays++ }, { closes++ })
                controller.onModeChanged(true)
                controller.onModeChanged(false)
                controller.onResume()
                assertEquals(0, closes)
                assertEquals(0, plays)
                controller.destroy()
            }
        }
    }

    @Test
    fun disposingOldScreenCannotDetachNewPlayback() {
        ActivityScenario.launch(PipTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val controller = PlayerPipController(activity)
                val oldBinding = controller.bind({}, {}, {})
                var closes = 0
                controller.bind({}, {}, { closes++ })
                controller.unbind(oldBinding)
                controller.onModeChanged(true)
                controller.onStop()
                assertEquals(1, closes)
                controller.destroy()
            }
        }
    }
}
