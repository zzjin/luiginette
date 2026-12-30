// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's RemoteDesktopInteractionTests/VirtualDisplaySizerTests.

package net.zzjin.luiginette.interaction

import net.zzjin.luiginette.media.MediaNegotiation
import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplaySizerTest {
    private val simulatedLimits = DisplayLimits(
        maximumVirtualDisplays = 2,
        minimumPointWidth = 800,
        minimumPointHeight = 600,
        minimumHiDpiPointWidth = 800,
        minimumHiDpiPointHeight = 600,
        maximumPixelWidth = 3840,
        maximumPixelHeight = 2160,
    )

    private val macLimits = DisplayLimits.MAC

    private val roomyLimits = DisplayLimits(
        maximumVirtualDisplays = 2,
        minimumPointWidth = 800,
        minimumPointHeight = 600,
        minimumHiDpiPointWidth = 800,
        minimumHiDpiPointHeight = 600,
        maximumPixelWidth = 8192,
        maximumPixelHeight = 8192,
    )

    private fun propose(
        width: Double,
        height: Double,
        deviceScale: Double,
        limits: DisplayLimits = macLimits,
        retina: Boolean = true,
        zoom: DisplayZoom = DisplayZoom.STANDARD,
    ): VirtualDisplaySizer.Proposal =
        checkNotNull(VirtualDisplaySizer.proposal(width, height, deviceScale, limits, retina, zoom))

    @Test fun aPhoneHeldUprightGetsAPortraitDisplayOfTwiceItsPoints() {
        val proposal = propose(402.0, 874.0, deviceScale = 3.0)
        assertEquals(804 to 1748, proposal.request.width to proposal.request.height)
        assertEquals(1, proposal.request.scale)
        assertEquals(0.5, proposal.residualZoom, 1e-6)
    }

    @Test fun aPhoneOnItsSideGetsALandscapeDisplay() {
        val retina = propose(874.0, 402.0, deviceScale = 3.0)
        assertEquals(1312 to 604, retina.request.width to retina.request.height)
        assertEquals(2, retina.request.scale)
        assertEquals(2.0 / 3.0, retina.residualZoom, 0.01)

        val plain = propose(874.0, 402.0, deviceScale = 3.0, retina = false)
        assertEquals(1748 to 804, plain.request.width to plain.request.height)
        assertEquals(1, plain.request.scale)
        assertEquals(0.5, plain.residualZoom, 1e-6)
    }

    @Test fun aDuoOpenOnItsSideGetsItsOwnPixelsAtRetina() {
        val proposal = propose(951.0, 669.0, deviceScale = 3.0)
        assertEquals(2, proposal.request.scale)
        assertEquals(1426 to 1004, proposal.request.width to proposal.request.height)
        assertEquals(2.0 / 3.0, proposal.residualZoom, 0.01)
    }

    @Test fun withoutRetinaABigPaneGetsItsOwnPixelsAt1x() {
        val proposal = propose(1376.0, 1032.0, deviceScale = 2.0, retina = false)
        assertEquals(1, proposal.request.scale)
        assertEquals(2752 to 2064, proposal.request.width to proposal.request.height)
        assertTrue(proposal.request.height <= 2160)
    }

    @Test fun duoDisplays() {
        val outer = propose(382.0, 562.0, deviceScale = 3.0)
        assertEquals(764 to 1124, outer.request.width to outer.request.height)
        assertEquals(1, outer.request.scale)
        assertEquals(0.5, outer.residualZoom, 1e-6)

        val inner = propose(669.0, 951.0, deviceScale = 3.0)
        assertEquals(1338 to 1902, inner.request.width to inner.request.height)
        assertEquals(1, inner.request.scale)
        assertEquals(0.5, inner.residualZoom, 1e-6)
    }

    @Test fun aPaneBigEnoughForHiDpiIsUsedAsItIs() {
        val landscape = propose(1376.0, 1032.0, deviceScale = 2.0)
        assertEquals(1376 to 1032, landscape.request.width to landscape.request.height)
        assertEquals(2, landscape.request.scale)
        assertEquals(1.0, landscape.residualZoom, 1e-6)

        val portrait = propose(1032.0, 1376.0, deviceScale = 2.0, limits = roomyLimits)
        assertEquals(1032 to 1376, portrait.request.width to portrait.request.height)
        assertEquals(2, portrait.request.scale)
        assertEquals(1.0, portrait.residualZoom, 1e-6)
    }

    @Test fun aTallHiDpiPaneShrinksUniformlyUnderThePixelCap() {
        val proposal = propose(1032.0, 1376.0, deviceScale = 2.0)
        assertEquals(2, proposal.request.scale)
        assertEquals(810 to 1080, proposal.request.width to proposal.request.height)
        assertEquals(1376.0 / 1080.0, proposal.residualZoom, 0.01)
        assertEquals(1032.0 / 1376.0, 810.0 / 1080.0, 0.01)
    }

    @Test fun aPlainMonitorGetsScaleOne() {
        val proposal = propose(1920.0, 1080.0, deviceScale = 1.0)
        assertEquals(1920 to 1080, proposal.request.width to proposal.request.height)
        assertEquals(1, proposal.request.scale)
        assertEquals(1.0, proposal.residualZoom, 1e-6)
    }

    @Test fun aHugePaneIsHeldToThePixelCap() {
        val proposal = propose(3840.0, 2160.0, deviceScale = 2.0)
        assertEquals(2, proposal.request.scale)
        assertEquals(1920 to 1080, proposal.request.width to proposal.request.height)
        assertEquals(2.0, proposal.residualZoom, 1e-6)
    }

    @Test fun aTinyPaneGrowsToTheMinimumKeepingItsShape() {
        val retina = propose(80.0, 60.0, deviceScale = 2.0)
        assertEquals(2, retina.request.scale)
        assertEquals(800 to 600, retina.request.width to retina.request.height)

        val plain = propose(80.0, 60.0, deviceScale = 2.0, retina = false)
        assertEquals(1, plain.request.scale)
        assertEquals(266 to 200, plain.request.width to plain.request.height)
        assertEquals(0.3, plain.residualZoom, 0.01)
    }

    @Test fun oneMinimumForBothScalesStillFillsThePane() {
        val phone = propose(402.0, 874.0, deviceScale = 3.0, limits = simulatedLimits)
        assertEquals(804 to 1748, phone.request.width to phone.request.height)
        assertEquals(1, phone.request.scale)

        val outer = propose(382.0, 562.0, deviceScale = 3.0, limits = simulatedLimits)
        assertEquals(1, outer.request.scale)
        assertEquals(800, outer.request.width)
        assertTrue(abs(outer.request.height - 1177) <= 1)
        assertEquals(382.0 / 800.0, outer.residualZoom, 0.01)
    }

    @Test fun oddSizesBecomeEven() {
        val proposal = propose(1033.0, 1001.0, deviceScale = 2.0, limits = roomyLimits)
        assertEquals(0, proposal.request.width % 2)
        assertEquals(0, proposal.request.height % 2)
        assertTrue(abs(proposal.request.width - 1033) <= 1)
        assertTrue(abs(proposal.request.height - 1001) <= 1)
    }

    @Test fun nothingToProposeForEmptyPanesOrFixedDisplays() {
        assertNull(VirtualDisplaySizer.proposal(0.0, 0.0, 2.0, simulatedLimits))
        assertNull(VirtualDisplaySizer.proposal(400.0, 0.0, 2.0, simulatedLimits))
        assertNull(VirtualDisplaySizer.proposal(Double.NaN, 300.0, 2.0, simulatedLimits))
        assertNull(VirtualDisplaySizer.proposal(Double.POSITIVE_INFINITY, 300.0, 2.0, simulatedLimits))
        assertNull(
            VirtualDisplaySizer.proposal(
                800.0,
                600.0,
                2.0,
                simulatedLimits.copy(maximumVirtualDisplays = 0),
            ),
        )
    }

    @Test fun everyProposalRespectsTheLimits() {
        val random = Random(11L)
        val scales = doubleArrayOf(1.0, 2.0, 2.625, 3.0)
        repeat(2000) {
            val paneW = 1.0 + random.nextDouble() * 2999.0
            val paneH = 1.0 + random.nextDouble() * 2999.0
            val deviceScale = scales[random.nextInt(scales.size)]
            for (limits in listOf(simulatedLimits, macLimits, roomyLimits)) {
                val proposal = checkNotNull(VirtualDisplaySizer.proposal(paneW, paneH, deviceScale, limits))
                val request = proposal.request
                val minW = if (request.scale == 2) limits.minimumHiDpiPointWidth else limits.minimumPointWidth
                val minH = if (request.scale == 2) limits.minimumHiDpiPointHeight else limits.minimumPointHeight
                assertTrue(request.width >= minW && request.height >= minH)
                assertEquals(0, request.width % 2)
                assertEquals(0, request.height % 2)
                assertTrue(request.scale == 1 || request.scale == 2)
                assertTrue(request.width * request.scale <= limits.maximumPixelWidth)
                assertTrue(request.height * request.scale <= limits.maximumPixelHeight)
                assertTrue(proposal.residualZoom > 0.0 && proposal.residualZoom.isFinite())
                assertTrue(request.width * proposal.residualZoom <= paneW + 2.0)
                assertTrue(request.height * proposal.residualZoom <= paneH + 2.0)
            }
        }
    }

    @Test fun debounceAndAppliedTrackingCoalesceResizeStorms() {
        val sizer = VirtualDisplaySizer(limits = roomyLimits)
        assertNull(sizer.nextDeadline)
        assertNull(sizer.poll(100.0))

        for (step in 0..30) {
            val time = step * 0.01
            sizer.paneChanged(466.0 + step * 6.77, 678.0 + step * 9.1, 3.0, time)
            assertNull(sizer.poll(time))
        }
        val deadline = checkNotNull(sizer.nextDeadline)
        assertEquals(0.65, deadline, 1e-6)
        assertNull(sizer.poll(0.60))

        val proposal = checkNotNull(sizer.poll(deadline))
        assertEquals(VirtualDisplaySizer.proposal(669.1, 951.0, 3.0, roomyLimits), proposal)
        assertNull(sizer.nextDeadline)
        assertEquals(proposal, sizer.lastProposal)

        // Sub-pixel wobble rounding to the same request emits nothing.
        sizer.paneChanged(669.2, 951.0, 3.0, 2.0)
        assertNull(sizer.poll(3.0))

        sizer.reset()
        assertNull(sizer.lastProposal)
        assertNull(sizer.nextDeadline)
        sizer.paneChanged(874.0, 402.0, 3.0, 3.0)
        assertNotNull(sizer.poll(4.0))
    }

    @Test fun moreSpaceFallsBackToScaleOneWhenRetinaIsWidthCapped() {
        val standard = propose(1032.0, 1376.0, 2.0)
        assertEquals(2, standard.request.scale)
        assertEquals(810 to 1080, standard.request.width to standard.request.height)

        val more = propose(1032.0, 1376.0, 2.0, zoom = DisplayZoom.MORE_SPACE)
        assertEquals(1, more.request.scale)
        assertEquals(1376 to 1834, more.request.width to more.request.height)
        assertTrue(more.request.width > standard.request.width * 1.5)
        assertEquals(0.75, more.residualZoom, 1e-6)

        // Without the pixel cap the 2x request is not "short" and stays at Retina scale.
        val roomy = propose(1032.0, 1376.0, 2.0, limits = roomyLimits, zoom = DisplayZoom.MORE_SPACE)
        assertEquals(2, roomy.request.scale)
        assertEquals(1376 to 1834, roomy.request.width to roomy.request.height)
        assertEquals(0.75, roomy.residualZoom, 0.01)
    }

    @Test fun zoomChangesDebounceAndProposalEvenForTheSamePane() {
        val sizer = VirtualDisplaySizer(limits = macLimits, zoom = DisplayZoom.STANDARD)
        sizer.paneChanged(1032.0, 1376.0, 2.0, 0.0)
        val standard = checkNotNull(sizer.poll(0.35))
        assertEquals(2, standard.request.scale)

        sizer.zoom = DisplayZoom.MORE_SPACE
        sizer.paneChanged(1032.0, 1376.0, 2.0, 1.0)
        val more = checkNotNull(sizer.poll(1.35))
        assertEquals(1, more.request.scale)
        assertEquals(1376, more.request.width)
    }

    @Test fun isPixelSizeCloseEnoughChecksBothAxesAndPositiveSizes() {
        assertTrue(VirtualDisplaySizer.isPixelSizeCloseEnough(2000, 1200, 1840, 1140))
        assertFalse(VirtualDisplaySizer.isPixelSizeCloseEnough(2000, 1200, 1838, 1200))
        assertFalse(VirtualDisplaySizer.isPixelSizeCloseEnough(0, 1200, 0, 1200))
        assertFalse(VirtualDisplaySizer.isPixelSizeCloseEnough(2000, 1200, 0, 1200))
    }

    @Test fun isCloseEnoughToleratesEightPercentPixelChangesAtMatchingScaleAndHdr() {
        val current = MediaNegotiation.DisplayRequest(width = 1000, height = 600, scale = 2, hdr = false)
        // Within 8% (2000 -> 1840 is exactly 8%, 1200 -> 1140 is 5%)
        assertTrue(
            VirtualDisplaySizer.isCloseEnough(
                wanted = MediaNegotiation.DisplayRequest(width = 920, height = 570, scale = 2, hdr = false),
                currentPixelWidth = 2000,
                currentPixelHeight = 1200,
                currentScale = current.scale,
                currentHdr = current.hdr,
            ),
        )
        // Over 8% (2000 -> 1838 is 8.1%)
        assertFalse(
            VirtualDisplaySizer.isCloseEnough(
                wanted = MediaNegotiation.DisplayRequest(width = 919, height = 600, scale = 2, hdr = false),
                currentPixelWidth = 2000,
                currentPixelHeight = 1200,
                currentScale = current.scale,
                currentHdr = current.hdr,
            ),
        )
        // Identical backing pixels (1600×1200) but different scale (1x vs 2x) must renegotiate
        assertFalse(
            VirtualDisplaySizer.isCloseEnough(
                wanted = MediaNegotiation.DisplayRequest(width = 800, height = 600, scale = 2, hdr = false),
                currentPixelWidth = 1600,
                currentPixelHeight = 1200,
                currentScale = 1,
                currentHdr = false,
            ),
        )
        // Same size and scale, different HDR flag must renegotiate
        assertFalse(
            VirtualDisplaySizer.isCloseEnough(
                wanted = MediaNegotiation.DisplayRequest(width = 1000, height = 600, scale = 2, hdr = true),
                currentPixelWidth = 2000,
                currentPixelHeight = 1200,
                currentScale = 2,
                currentHdr = false,
            ),
        )
    }
}
