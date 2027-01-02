// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.content.ClipData
import android.content.ClipboardManager
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import net.zzjin.luiginette.desktop.DesktopActions
import net.zzjin.luiginette.desktop.TypePasswordDialog
import net.zzjin.luiginette.library.ClipboardMode
import net.zzjin.luiginette.library.Computer
import net.zzjin.luiginette.library.ConnectionMode
import net.zzjin.luiginette.session.ControlMode
import net.zzjin.luiginette.session.Finger
import net.zzjin.luiginette.session.ScriptedMac
import net.zzjin.luiginette.session.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class SessionRedesignTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @After fun clearPreferences() {
        app.activity.getSharedPreferences("session_preferences", 0).edit().clear().commit()
    }

    private companion object {
        const val HARDWARE_KEYBOARD_ID = 9001
        const val HARDWARE_TOUCHPAD_ID = 9002
        const val HARDWARE_MOUSE_ID = 9003
    }

    private fun waitFor(tag: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForUnmerged(tag: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitUntilGone(tag: String) {
        app.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitUntilGoneUnmerged(tag: String) {
        app.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForEnabled(tag: String) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            app.onAllNodes(hasTestTag(tag) and androidx.compose.ui.test.isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun closeMoreSheet() {
        app.waitForIdle()
        Espresso.pressBack()
        waitUntilGone("session-details")
    }

    /** Adds a non-virtual alphabetic keyboard before the session's InputView attaches. */
    private fun addHardwareKeyboard() {
        val manager = app.activity.getSystemService(InputManager::class.java)
        shadowOf(manager).addInputDevice(
            testInputDevice(
                HARDWARE_KEYBOARD_ID,
                "Test external keyboard",
                InputDevice.SOURCE_KEYBOARD,
                InputDevice.KEYBOARD_TYPE_ALPHABETIC,
            ),
        )
    }

    private fun removeHardwareKeyboard() {
        val manager = app.activity.getSystemService(InputManager::class.java)
        shadowOf(manager).removeInputDevice(HARDWARE_KEYBOARD_ID)
    }

    /** Sessions start with the control strip collapsed; reveal its handle if faded, then open it. */
    private fun expandControls() {
        app.waitForIdle()
        if (app.onAllNodes(hasTestTag("expand-controls")).fetchSemanticsNodes().isEmpty()) {
            app.onRoot().performTouchInput {
                down(Offset(10f, 10f))
                up()
            }
        }
        waitFor("expand-controls")
        app.onNodeWithTag("expand-controls").performClick()
        waitFor("control-strip")
    }

    private fun withSession(
        mac: ScriptedMac,
        computer: Computer = Computer(),
        server: (ScriptedMac, Socket) -> Unit = { _, _ -> },
        block: (ConnectionModel, ConnectionModel.Attempt) -> Unit,
    ) {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 15_000
            val peer = CompletableFuture.runAsync {
                listener.accept().use { socket ->
                    socket.soTimeout = 15_000
                    mac.handshake(socket)
                    mac.sendFrame()
                    server(mac, socket)
                    while (socket.getInputStream().read() != -1) { /* Drain until the viewer closes. */ }
                }
            }
            val model = ViewModelProvider(app.activity)[ConnectionModel::class.java]
            app.runOnIdle {
                model.connect(
                    computer.copy(
                        name = computer.name.ifBlank { "Test desktop" },
                        host = "localhost",
                        port = listener.localPort,
                        mode = ConnectionMode.STANDARD,
                    ),
                )
            }
            waitFor("login-account")
            app.onNodeWithTag("login-account").performTextInput("dev")
            app.onNodeWithTag("login-password").performTextInput("test-only")
            app.onNodeWithTag("login-submit").performClick()
            waitFor("remote-display")
            expandControls()
            try {
                block(model, model.active ?: error("No active session"))
            } finally {
                app.runOnIdle { model.stop() }
                peer.get(10, TimeUnit.SECONDS)
            }
        }
    }

    @Test fun keyboardButtonCyclesModesSyncsStripIconAndClosesForMore() {
        withSession(ScriptedMac()) { model, _ ->
            waitForEnabled("input-panel")
            app.onNodeWithTag("input-panel")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "系统键盘"))
            app.onNodeWithTag("input-panel").performClick()
            waitFor("keyboard-panel")
            waitFor("system-keyboard-panel")
            // The one-row accessory bar has its own hide button; no strip badge is drawn.
            app.onAllNodes(hasTestTag("keyboard-collapse-badge")).assertCountEquals(0)

            // A second press while open cycles to the Mac keyboard and hides the system bar.
            app.onNodeWithTag("input-panel").performClick()
            waitFor("mac-keyboard-deck")
            waitUntilGone("system-keyboard-panel")
            app.onNodeWithTag("input-panel")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Mac 键盘"))
            app.runOnIdle {
                assertEquals(KeyboardTab.MAC, model.active?.preferences?.keyboardTab)
                assertEquals(KeyboardTab.MAC, SessionPreferences.load(app.activity).keyboardTab)
            }

            app.onNodeWithTag("hide-keyboard").performClick()
            waitUntilGone("keyboard-panel")
            // Closed: the next press opens the last chosen mode instead of advancing it.
            app.onNodeWithTag("input-panel").performClick()
            waitFor("mac-keyboard-deck")

            // Another press while open cycles to shortcuts; all groups are shown without tabs.
            app.onNodeWithTag("input-panel").performClick()
            waitFor("shortcut-system-spotlight")
            waitFor("shortcut-editing-copy")
            app.onNodeWithTag("input-panel")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "快捷键"))
            app.runOnIdle {
                assertEquals(KeyboardTab.SHORTCUTS, SessionPreferences.load(app.activity).keyboardTab)
            }

            // Opening More hides the keyboard panel; closing More lets the last mode reopen.
            app.onNodeWithTag("more-menu").performClick()
            waitUntilGone("keyboard-panel")
            waitFor("session-details")
            closeMoreSheet()
            app.onNodeWithTag("input-panel").performClick()
            waitFor("shortcut-system-spotlight")
        }
    }

    @Test fun systemKeyboardHideButtonClosesThePanel() {
        withSession(ScriptedMac()) { _, _ ->
            waitForEnabled("input-panel")
            app.onNodeWithTag("input-panel").performClick()
            waitFor("keyboard-panel")
            waitFor("system-keyboard-panel")
            app.onAllNodes(hasTestTag("keyboard-collapse-badge")).assertCountEquals(0)
            app.onNodeWithTag("hide-keyboard").performClick()
            waitUntilGone("keyboard-panel")
            waitUntilGone("system-keyboard-panel")

            // Closing only collapses the panel; the next press reopens the stored system mode.
            app.onNodeWithTag("input-panel").performClick()
            waitFor("keyboard-panel")
            waitFor("system-keyboard-panel")
        }
    }

    @Test fun hardwareKeyboardButtonOnlyTogglesLocalIme() {
        app.activity.getSharedPreferences("session_preferences", 0).edit()
            .putString("keyboard.tab", KeyboardTab.MAC.name).commit()
        addHardwareKeyboard()
        try {
            withSession(ScriptedMac()) { _, _ ->
                waitForEnabled("input-panel")
                app.onNodeWithTag("input-panel").assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        "本地输入法 · 外接键盘已连接",
                    ),
                )
                app.onNodeWithTag("input-panel").performClick()
                // Physical keyboard present: the stored Mac touch panel never opens and no
                // other touch keyboard surface is offered.
                waitUntilGone("mac-keyboard-deck")
                app.onAllNodes(hasTestTag("keyboard-panel")).assertCountEquals(0)
                app.onAllNodes(hasTestTag("system-keyboard-panel")).assertCountEquals(0)

                // A second press closes the local IME instead of cycling touch modes.
                app.onNodeWithTag("input-panel").performClick()
                app.onAllNodes(hasTestTag("keyboard-panel")).assertCountEquals(0)
                app.runOnIdle {
                    assertEquals(KeyboardTab.MAC, SessionPreferences.load(app.activity).keyboardTab)
                }
            }
        } finally {
            removeHardwareKeyboard()
        }
    }

    @Test fun hardwareKeyboardImeDoesNotResizeOrMoveControls() {
        addHardwareKeyboard()
        try {
            withSession(ScriptedMac()) { _, _ ->
                waitForEnabled("input-panel")
                val content = app.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                fun dispatch(insets: WindowInsetsCompat) {
                    ViewCompat.dispatchApplyWindowInsets(content, insets)
                    app.waitForIdle()
                }
                dispatch(
                    WindowInsetsCompat.Builder()
                        .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 0, 0, 24))
                        .setInsets(WindowInsetsCompat.Type.systemGestures(), Insets.of(0, 0, 0, 24))
                        .build(),
                )
                val beforeDisplay = app.onNodeWithTag("remote-display").fetchSemanticsNode().boundsInRoot
                val beforeStrip = app.onNodeWithTag("control-strip").fetchSemanticsNode().boundsInRoot
                val beforeControls = app.onNodeWithTag("collapse-controls").fetchSemanticsNode().boundsInRoot

                app.onNodeWithTag("input-panel").performClick()
                app.waitForIdle()
                // Hardware keyboards often leave a compact IME window. Let the IME overlay; while
                // it is visible the picture and both control-strip rows must stay anchored.
                dispatch(
                    WindowInsetsCompat.Builder()
                        .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 0, 0, 30))
                        .setInsets(WindowInsetsCompat.Type.systemGestures(), Insets.of(0, 0, 0, 30))
                        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 120))
                        .setVisible(WindowInsetsCompat.Type.ime(), true)
                        .build(),
                )
                val withImeDisplay = app.onNodeWithTag("remote-display").fetchSemanticsNode().boundsInRoot
                val withImeStrip = app.onNodeWithTag("control-strip").fetchSemanticsNode().boundsInRoot
                val withImeControls = app.onNodeWithTag("collapse-controls").fetchSemanticsNode().boundsInRoot
                assertEquals(
                    "before display=$beforeDisplay; ime display=$withImeDisplay",
                    beforeDisplay, withImeDisplay,
                )
                assertEquals(
                    "before strip=$beforeStrip; ime strip=$withImeStrip",
                    beforeStrip, withImeStrip,
                )
                assertEquals(
                    "before controls=$beforeControls; ime controls=$withImeControls",
                    beforeControls, withImeControls,
                )
            }
        } finally {
            removeHardwareKeyboard()
        }
    }

    @Test fun keyboardPanelRestoresThePersistedTabInANewSession() {
        app.activity.getSharedPreferences("session_preferences", 0).edit()
            .putString("keyboard.tab", KeyboardTab.MAC.name).commit()
        withSession(ScriptedMac()) { _, _ ->
            waitForEnabled("input-panel")
            app.onNodeWithTag("input-panel")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Mac 键盘"))
            app.onNodeWithTag("input-panel").performClick()
            waitFor("mac-keyboard-deck")
        }
    }

    @Test fun controlModesStayAvailableAfterSwitchingToObserve() {
        withSession(ScriptedMac()) { model, _ ->
            waitForEnabled("more-menu")
            app.onNodeWithTag("more-menu").performClick()
            waitFor("control-control")
            app.onNodeWithTag("control-control").assertIsSelected()

            app.onNodeWithTag("control-observe").performClick()
            app.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                model.active?.session?.state?.value?.controlMode == ControlMode.OBSERVE
            }
            assertTrue(model.active!!.session.state.value.readOnly)
            assertTrue(model.active!!.session.state.value.canControl)
            app.onNodeWithTag("control-observe").assertIsSelected()
            app.onNodeWithTag("control-control").assertIsDisplayed().assertIsEnabled()
            app.onNodeWithTag("control-exclusive").assertIsEnabled()
            // Observe hides send-to-Mac shortcuts while keeping Files & Transfers accessible.
            app.onAllNodesWithTag("send-file").assertCountEquals(0)
            app.onAllNodesWithTag("send-folder").assertCountEquals(0)
            app.onNodeWithTag("open-files").performScrollTo().assertIsDisplayed().performClick()
            app.onAllNodesWithTag("fetch-mac-file").assertCountEquals(0)
            app.onNodeWithTag("more-back").performClick()
            waitFor("control-control")

            app.onNodeWithTag("control-control").performScrollTo().performClick()
            app.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                val state = model.active?.session?.state?.value
                state?.controlMode == ControlMode.CONTROL && state.readOnly == false
            }
            app.onNodeWithTag("control-control").assertIsSelected()
            app.onNodeWithTag("send-file").performScrollTo().assertIsDisplayed()
            app.onNodeWithTag("send-folder").performScrollTo().assertIsDisplayed()
            closeMoreSheet()
            waitForEnabled("input-panel")
        }
    }

    @Test fun activeTransferShowsProgressInMoreSheetAndDotOnStrip() {
        withSession(ScriptedMac()) { _, attempt ->
            waitForEnabled("more-menu")
            app.onAllNodesWithTag("files-menu").assertCountEquals(0)
            app.onAllNodes(hasTestTag("more-transfer-dot"), useUnmergedTree = true).assertCountEquals(0)

            val item = attempt.transferQueue.enqueue("archive.zip", net.zzjin.luiginette.transfer.TransferQueue.Direction.UPLOAD)
            attempt.transferQueue.start(item.id)
            attempt.transferQueue.progress(item.id, 0.42)
            waitForUnmerged("more-transfer-dot")
            waitFor("transfer-indicator")
            app.onNodeWithTag("transfer-indicator").assertIsDisplayed()

            app.onNodeWithTag("more-menu").performClick()
            waitFor("open-files")
            waitForText("传输中 42%")
            app.onNodeWithTag("open-files")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "传输中 42%"))
        }
    }

    @Test fun readOnlyComputerShowsDisabledControlChoicesInsteadOfHidingThem() {
        withSession(ScriptedMac(), computer = Computer(readOnly = true)) { model, _ ->
            waitForEnabled("more-menu")
            waitFor("session-status")
            waitFor("session-toolbar")
            val toolbarBounds = app.onNodeWithTag("session-toolbar").fetchSemanticsNode().boundsInRoot
            val statusBounds = app.onNodeWithTag("session-status").fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Expected status pill ($statusBounds) below top toolbar ($toolbarBounds)",
                statusBounds.top >= toolbarBounds.bottom,
            )
            app.onNodeWithTag("more-menu").performClick()
            waitFor("control-observe")
            assertTrue(model.active!!.session.state.value.readOnly)
            assertEquals(false, model.active!!.session.state.value.canControl)
            app.onNodeWithTag("control-observe").assertIsSelected()
            app.onNodeWithTag("control-control").assertIsNotEnabled()
            app.onNodeWithTag("control-exclusive").assertIsNotEnabled()
            waitFor("control-unavailable")
        }
    }

    @Test fun desktopTouchAutomaticallyUsesNativeTouchWhenTheServerSupportsIt() {
        withSession(ScriptedMac(touch = true)) { _, _ ->
            waitForEnabled("toggle-input-mode")
            waitForUnmerged("native-touch-ripple")
            app.onAllNodes(hasTestTag("native-touch-dot"), useUnmergedTree = true).assertCountEquals(0)
            app.onNodeWithTag("toggle-input-mode")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "桌面触控 · 原生多点触控"))

            app.onNodeWithTag("toggle-input-mode").performClick()
            waitUntilGoneUnmerged("native-touch-ripple")
            app.onNodeWithTag("toggle-input-mode")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "触控板"))

            app.onNodeWithTag("toggle-input-mode").performClick()
            waitForUnmerged("native-touch-ripple")
            app.onNodeWithTag("toggle-input-mode")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "桌面触控 · 原生多点触控"))

            // Native touch keeps the Fit icon visible with an explanatory toast when tapped at Fit.
            app.onNodeWithTag("scale-to-fit").assertIsDisplayed().performClick()
            assertEquals(
                "原生多点触控下双指缩放会直接发送给 Mac，切至触控板模式可缩放本地画面",
                ShadowToast.getTextOfLatestToast(),
            )

            // Switching to Trackpad mode restores local pinch-to-zoom and Fit state.
            app.onNodeWithTag("toggle-input-mode").performClick()
            waitUntilGoneUnmerged("native-touch-ripple")
            app.onNodeWithTag("scale-to-fit").assertIsDisplayed().assertIsNotEnabled()
            app.onNodeWithTag("remote-display").performTouchInput {
                pinch(
                    start0 = Offset(centerX - 40f, centerY),
                    end0 = Offset(centerX - 180f, centerY),
                    start1 = Offset(centerX + 40f, centerY),
                    end1 = Offset(centerX + 180f, centerY),
                )
            }
            waitForEnabled("scale-to-fit")
            app.onNodeWithTag("scale-to-fit").performClick()
            app.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                app.onAllNodes(hasTestTag("scale-to-fit") and !androidx.compose.ui.test.isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    @Test fun desktopTouchFallsBackToSimulatedTouchWithoutServerSupport() {
        withSession(ScriptedMac(touch = false)) { _, _ ->
            waitForEnabled("toggle-input-mode")
            app.onNodeWithTag("toggle-input-mode")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "桌面触控 · 模拟触控"))
            app.onAllNodes(hasTestTag("native-touch-ripple"), useUnmergedTree = true).assertCountEquals(0)
            app.onAllNodes(hasTestTag("native-touch-dot"), useUnmergedTree = true).assertCountEquals(0)
        }
    }

    @Test fun standardQuickActionsUseDisabledAudioAndOpenTheDismissibleCurtainDialog() {
        withSession(ScriptedMac(), server = { mac, _ ->
            mac.sendLayout(1, 1, flags = 6)
            mac.sendRawPixel()
        }) { model, _ ->
            waitForEnabled("more-menu")
            app.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                model.active?.session?.state?.value?.canCurtain == true
            }
            app.onNodeWithTag("more-menu").performClick()
            waitFor("audio-toggle")
            app.onNodeWithTag("audio-toggle").assertContentDescriptionContains("标准模式没有声音")
            app.onNodeWithTag("audio-toggle").performClick()
            assertEquals("标准模式没有声音", ShadowToast.getTextOfLatestToast())
            app.onAllNodesWithTag("high-dynamic-range").assertCountEquals(0)
            waitFor("adaptive-quality")
            waitFor("curtain-mode")
            app.onNodeWithTag("curtain-mode").assertIsEnabled().performClick()
            waitFor("curtain-note-field")
            waitForText("遮挡屏幕")
            app.onNodeWithTag("cancel-curtain").performClick()
            waitUntilGone("curtain-note-field")

            app.onNodeWithTag("more-menu").performClick()
            waitFor("curtain-mode")
            app.onNodeWithTag("curtain-mode").performClick()
            waitFor("curtain-note-field")
            app.onNodeWithTag("confirm-curtain").performClick()
            waitUntilGone("curtain-note-field")
            assertEquals("Mac 屏幕已遮挡", ShadowToast.getTextOfLatestToast())
        }
    }

    @Test fun moreHeaderShowsModeAndLockWithTheDetailsInfoButton() {
        withSession(ScriptedMac()) { _, _ ->
            waitForEnabled("more-menu")
            app.onNodeWithTag("more-menu").performClick()
            waitFor("session-details")
            app.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                app.onAllNodes(hasContentDescription("连接已加密"), useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            app.onAllNodesWithText("连接已加密").assertCountEquals(0)
            app.onAllNodesWithTag("more-display").assertCountEquals(0)
            app.onAllNodesWithTag("more-input").assertCountEquals(0)
            app.onAllNodesWithTag("more-clipboard").assertCountEquals(0)
            app.onAllNodesWithTag("keyboard-shortcuts").assertCountEquals(0)
            app.onAllNodesWithTag("disconnect").assertCountEquals(0)
            app.onNodeWithTag("session-details").assertIsDisplayed().performClick()
            waitFor("more-back")
            waitForText("会话详情")
            app.onNodeWithTag("more-back").performClick()
            waitFor("session-details")
            app.onNodeWithText("标准模式").assertIsDisplayed()
        }
    }

    @Test fun detailsFloatAsADraggableCardThatSurvivesHiddenChrome() {
        withSession(ScriptedMac()) { _, _ ->
            waitForEnabled("more-menu")
            // Enter full screen first so the top-right floating card cannot cover the toolbar.
            app.onNodeWithTag("enter-full-screen").performClick()
            waitFor("exit-full-screen")
            app.onNodeWithTag("more-menu").performClick()
            waitFor("session-details")
            app.onNodeWithTag("session-details").performClick()
            waitFor("float-details")
            app.onNodeWithTag("float-details").performClick()
            waitFor("floating-details")
            waitUntilGone("float-details")
            app.onNodeWithTag("floating-details").assertIsDisplayed()

            // The card stays visible after the session toolbar and control strip disappear.
            app.onNodeWithTag("collapse-controls").performClick()
            waitUntilGone("control-strip")
            app.onNodeWithTag("floating-details").assertIsDisplayed()

            // Dragging moves the card and persists the normalised position.
            val before = app.onNodeWithTag("floating-details").fetchSemanticsNode().boundsInRoot
            app.onNodeWithTag("floating-details-drag").performTouchInput {
                val start = center
                swipe(start, start + Offset(-160f, 120f), durationMillis = 200)
            }
            app.waitForIdle()
            val after = app.onNodeWithTag("floating-details").fetchSemanticsNode().boundsInRoot
            assertTrue("expected card to move left: $before -> $after", after.left < before.left - 20f)
            app.runOnIdle {
                assertTrue(
                    SessionPreferences.load(app.activity).detailsPosition !=
                        net.zzjin.luiginette.FloatingKeyboardPosition(1f, 0f),
                )
            }

            // The minus button dismisses the floating card.
            app.onNodeWithTag("floating-details-close").performClick()
            waitUntilGone("floating-details")
        }
    }

    @Test fun explicitClipboardShowsDotOnLocalCopyUntilPaste() {
        withSession(ScriptedMac()) { _, attempt ->
            waitFor("paste-text")
            waitForEnabled("paste-text")
            app.runOnIdle {
                attempt.checkExplicitClipboard()
                val manager = app.activity.getSystemService(ClipboardManager::class.java)
                manager.setPrimaryClip(ClipData.newPlainText("dev", "from the phone"))
                attempt.checkExplicitClipboard()
            }
            waitForUnmerged("paste-clipboard-dot")
            app.onNodeWithTag("paste-text").performScrollTo().performClick()
            waitUntilGoneUnmerged("paste-clipboard-dot")
        }
    }

    @Test fun pasteSendsOneClipboardThenCommandVAndKeepsTheClipboard() {
        val received = CompletableFuture<List<ByteArray>>()
        withSession(ScriptedMac(), server = { mac, _ ->
            val clipboard = mac.nextMessage(0x1f)
            val keys = List(4) { mac.readInput() }
            received.complete(listOf(clipboard) + keys)
        }) { _, attempt ->
            waitFor("paste-text")
            waitForEnabled("paste-text")
            app.runOnIdle {
                attempt.checkExplicitClipboard()
                val manager = app.activity.getSystemService(ClipboardManager::class.java)
                manager.setPrimaryClip(ClipData.newPlainText("dev", "from the phone"))
                attempt.checkExplicitClipboard()
            }
            waitForUnmerged("paste-clipboard-dot")
            app.onNodeWithTag("paste-text").performScrollTo().performClick()
            app.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                received.isDone
            }
            waitUntilGoneUnmerged("paste-clipboard-dot")
            val events = received.get(1, TimeUnit.SECONDS)
            assertEquals(0x1f, events[0][0].toInt())
            val fields = events.drop(1).map { event ->
                val buffer = java.nio.ByteBuffer.wrap(event)
                Triple(buffer.get(1).toInt(), buffer.getInt(2), buffer.getShort(14).toInt())
            }
            assertEquals(
                listOf(
                    Triple(1, 0xffeb, 0x37),
                    Triple(1, 0x76, 0x09),
                    Triple(0, 0x76, 0x09),
                    Triple(0, 0xffeb, 0x37),
                ),
                fields,
            )
            app.runOnIdle {
                val manager = app.activity.getSystemService(ClipboardManager::class.java)
                assertEquals("from the phone", manager.primaryClip?.getItemAt(0)?.text?.toString())
            }
        }
    }

    @Test fun pasteWithEmptyClipboardShowsTheNoTextToast() {
        withSession(ScriptedMac()) { _, _ ->
            waitFor("paste-text")
            waitForEnabled("paste-text")
            app.runOnIdle {
                app.activity.getSystemService(ClipboardManager::class.java).clearPrimaryClip()
            }
            app.onNodeWithTag("paste-text").performScrollTo().performClick()
            app.waitForIdle()
            app.runOnIdle {
                assertEquals(
                    app.activity.getString(R.string.desk_no_text),
                    ShadowToast.getTextOfLatestToast(),
                )
            }
        }
    }

    @Test fun automaticClipboardDoesNotShowPasteDot() {
        withSession(ScriptedMac(), computer = Computer(clipboardMode = ClipboardMode.AUTOMATIC)) { _, attempt ->
            waitFor("paste-text")
            waitForEnabled("paste-text")
            app.runOnIdle {
                attempt.checkExplicitClipboard()
                val manager = app.activity.getSystemService(ClipboardManager::class.java)
                manager.setPrimaryClip(ClipData.newPlainText("dev", "from the phone"))
                attempt.checkExplicitClipboard()
            }
            app.waitForIdle()
            assertEquals(
                0,
                app.onAllNodes(hasTestTag("paste-clipboard-dot"), useUnmergedTree = true)
                    .fetchSemanticsNodes().size,
            )
        }
    }

    @Test fun moreMenuOpensTypePasswordDialogAndSubmits() {
        withSession(ScriptedMac()) { _, _ ->
            waitForEnabled("more-menu")
            app.onNodeWithTag("more-menu").performClick()
            waitFor("open-type-password")
            app.onNodeWithTag("open-type-password").performScrollTo().performClick()
            waitFor("type-password-field")
            app.onNodeWithTag("type-password-field").performTextInput("secret-value")
            app.onNodeWithTag("type-password-return").performClick()
            app.onNodeWithTag("confirm-type-password").performClick()
            waitUntilGone("type-password-field")
        }
    }

    private class PasswordTypingActions : DesktopActions {
        override val options: StateFlow<SessionState> = MutableStateFlow(SessionState())
        var typed: Pair<String, Boolean>? = null

        override fun touch(fingers: List<Finger>) = Unit
        override fun quality(adaptive: Boolean) = Unit
        override fun selectDisplay(id: Int?) = Unit
        override fun selectedDocument(uri: Uri) = Unit
        override fun key(keysym: Int, down: Boolean) = Unit
        override fun pointer(x: Int, y: Int, mask: Int) = Unit
        override fun text(text: String) = Unit
        override fun sendClipboard(text: String) = Unit
        override fun fetchClipboard() = Unit
        override fun disconnect() = Unit
        override fun releaseInput() = Unit
        override fun attachVideoSurface(surface: Surface, width: Int, height: Int) = Unit
        override fun detachVideoSurface(surface: Surface) = Unit
        override fun typePassword(secret: String, sendReturn: Boolean) {
            typed = secret to sendReturn
        }
    }

    @Test fun hardwareMouseTakesPrecedenceOverExternalTouchpadInControlStrip() {
        val manager = app.activity.getSystemService(InputManager::class.java)
        fun addPointerDevice(id: Int, name: String, sources: Int) {
            shadowOf(manager).addInputDevice(testInputDevice(id, name, sources))
        }
        fun removePointerDevice(id: Int) {
            if (manager.getInputDevice(id) != null) shadowOf(manager).removeInputDevice(id)
        }

        // 1. Touchpad only: control strip reports external touchpad across both touch modes.
        addPointerDevice(
            HARDWARE_TOUCHPAD_ID,
            "Test external touchpad",
            InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_TOUCHPAD,
        )
        try {
            withSession(ScriptedMac(touch = true)) { _, _ ->
                waitForEnabled("toggle-input-mode")
                waitForUnmerged("native-touch-ripple")
                app.onAllNodes(hasTestTag("native-touch-dot"), useUnmergedTree = true).assertCountEquals(0)
                app.onNodeWithTag("toggle-input-mode").assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        "桌面触控 · 原生多点触控 · 外接触控板已连接",
                    ),
                )

                app.onNodeWithTag("toggle-input-mode").performClick()
                waitUntilGoneUnmerged("native-touch-ripple")
                app.onNodeWithTag("toggle-input-mode").assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        "触控板 · 外接触控板已连接",
                    ),
                )
            }

            // 2. Both external touchpad and external mouse attached: dormant mouse stays touchpad
            // until the mouse delivers a real pointer event, then mouse takes precedence.
            addPointerDevice(HARDWARE_MOUSE_ID, "Test external mouse", InputDevice.SOURCE_MOUSE)
            withSession(ScriptedMac(touch = true)) { _, _ ->
                waitForEnabled("toggle-input-mode")
                waitForUnmerged("native-touch-ripple")
                app.onAllNodes(hasTestTag("native-touch-dot"), useUnmergedTree = true).assertCountEquals(0)
                app.onNodeWithTag("toggle-input-mode").assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        "桌面触控 · 原生多点触控 · 外接触控板已连接",
                    ),
                )

                fun findInputView(view: View): net.zzjin.luiginette.desktop.InputView? {
                    if (view is net.zzjin.luiginette.desktop.InputView) return view
                    if (view is ViewGroup) {
                        for (i in 0 until view.childCount) {
                            findInputView(view.getChildAt(i))?.let { return it }
                        }
                    }
                    return null
                }

                app.runOnUiThread {
                    val inputView = findInputView(app.activity.window.decorView)!!
                    val props = arrayOf(MotionEvent.PointerProperties().apply {
                        id = 0
                        toolType = MotionEvent.TOOL_TYPE_MOUSE
                    })
                    val coords = arrayOf(MotionEvent.PointerCoords().apply {
                        x = 100f
                        y = 100f
                    })
                    val hover = MotionEvent.obtain(
                        100L, 100L, MotionEvent.ACTION_HOVER_MOVE, 1, props, coords,
                        0, 0, 1f, 1f, HARDWARE_MOUSE_ID, 0, InputDevice.SOURCE_MOUSE, 0,
                    )!!
                    try {
                        inputView.dispatchGenericMotionEvent(hover)
                    } finally {
                        hover.recycle()
                    }
                }
                app.waitForIdle()
                app.onNodeWithTag("toggle-input-mode").assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        "桌面触控 · 原生多点触控 · 外接鼠标已连接",
                    ),
                )

                app.onNodeWithTag("toggle-input-mode").performClick()
                waitUntilGoneUnmerged("native-touch-ripple")
                app.onNodeWithTag("toggle-input-mode").assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        "触控板 · 外接鼠标已连接",
                    ),
                )
            }
        } finally {
            removePointerDevice(HARDWARE_MOUSE_ID)
            removePointerDevice(HARDWARE_TOUCHPAD_ID)
        }
    }

    @Test fun typePasswordDialogSubmitsSecretAndReturnToActions() {
        val actions = PasswordTypingActions()
        app.runOnUiThread {
            app.activity.setContent {
                LuiginetteSessionTheme {
                    var open by remember { mutableStateOf(true) }
                    if (open) {
                        TypePasswordDialog(
                            actions = actions,
                            immersive = false,
                            onClose = { open = false },
                        )
                    }
                }
            }
        }
        waitFor("type-password-field")
        app.onNodeWithTag("type-password-field").performTextInput("hunter2")
        app.onNodeWithTag("type-password-return").performClick()
        app.onNodeWithTag("confirm-type-password").performClick()
        waitUntilGone("type-password-field")
        app.runOnIdle {
            assertEquals("hunter2" to true, actions.typed)
        }
    }
}
