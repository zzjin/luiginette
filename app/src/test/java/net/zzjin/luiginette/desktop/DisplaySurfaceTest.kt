// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.desktop

import android.graphics.SurfaceTexture
import android.view.Surface
import net.zzjin.luiginette.interaction.Layout
import net.zzjin.luiginette.interaction.Point
import net.zzjin.luiginette.interaction.Viewport
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class DisplaySurfaceTest {
    @Test fun renderSkipsAlreadyReleasedSurface() {
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        val target = SurfaceCanvas(surface)
        val image = DesktopImage().apply { update(2, 2, IntArray(4) { -1 }) }
        val layout = Layout(100, 100, 100, 2, 2)
        val frame = DisplayFrame(DisplayArea(Point(0f, 0f), layout, 0, 0), Viewport(layout))
        surface.release()
        texture.release()

        val drew = AtomicBoolean(false)
        target.render { drew.set(true) }
        target.render(image, frame)
        assertFalse(drew.get())
    }

    @Test fun renderSurvivesSurfaceReleasedBeforeUnlockCanvasAndPost() {
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        val target = SurfaceCanvas(surface)
        try {
            val drew = AtomicBoolean(false)
            target.render {
                drew.set(true)
                surface.release()
            }
            assertTrue(drew.get())
        } finally {
            surface.release()
            texture.release()
        }
    }

    @Test fun destroyWaitsForInFlightRenderAndBlocksSubsequentDraws() {
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        val target = SurfaceCanvas(surface)
        val drawStarted = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val drawCompleted = AtomicBoolean(false)
        val destroyCompleted = AtomicBoolean(false)

        try {
            val worker = CompletableFuture.runAsync {
                target.render {
                    drawStarted.countDown()
                    assertTrue(allowFinish.await(5, TimeUnit.SECONDS))
                    drawCompleted.set(true)
                }
            }
            assertTrue(drawStarted.await(5, TimeUnit.SECONDS))

            val destroyer = CompletableFuture.runAsync {
                target.destroy()
                assertTrue(drawCompleted.get())
                destroyCompleted.set(true)
                surface.release()
            }

            Thread.sleep(50)
            assertFalse(destroyCompleted.get())

            allowFinish.countDown()
            worker.get(5, TimeUnit.SECONDS)
            destroyer.get(5, TimeUnit.SECONDS)
            assertTrue(destroyCompleted.get())

            val drewAfterDestroy = AtomicBoolean(false)
            target.render { drewAfterDestroy.set(true) }
            assertFalse(drewAfterDestroy.get())
        } finally {
            allowFinish.countDown()
            surface.release()
            texture.release()
        }
    }
}
