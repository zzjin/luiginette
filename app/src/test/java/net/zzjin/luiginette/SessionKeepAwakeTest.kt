// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.os.Looper
import android.view.WindowManager
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import net.zzjin.luiginette.library.Computer
import net.zzjin.luiginette.library.ConnectionMode
import net.zzjin.luiginette.session.ScriptedMac
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class SessionKeepAwakeTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun waitFor(tag: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForKeepScreenOn(expected: Boolean) {
        app.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            keepScreenOn() == expected
        }
    }

    private fun keepScreenOn(): Boolean =
        app.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    @Test fun keepsScreenOnWhileConnectingAndLiveThenReleasesOnLeave() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket: Socket ->
                    socket.soTimeout = 15_000
                    val mac = ScriptedMac()
                    mac.handshake(socket)
                    mac.sendFrame()
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            val model = ViewModelProvider(app.activity)[ConnectionModel::class.java]
            try {
                app.runOnIdle {
                    model.connect(
                        Computer(
                            name = "Awake desktop",
                            host = "localhost",
                            port = listener.localPort,
                            mode = ConnectionMode.STANDARD,
                        ),
                    )
                }
                // The login prompt is part of the active attempt, before the session is live.
                waitFor("login-account")
                waitForKeepScreenOn(true)
                assertTrue(keepScreenOn())
                app.onNodeWithTag("login-account").performTextInput("dev")
                app.onNodeWithTag("login-password").performTextInput("test-only")
                app.onNodeWithTag("login-submit").performClick()
                waitFor("remote-display")
                waitForKeepScreenOn(true)
                assertTrue(keepScreenOn())
            } finally {
                app.runOnIdle { model.stop() }
                peer.get(10, TimeUnit.SECONDS)
            }
        }
        waitForKeepScreenOn(false)
        assertFalse(keepScreenOn())
    }
}
