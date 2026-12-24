// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.media

import android.view.Surface

/** Owns the Android decoder for one negotiated High Performance leg (H.264 or HEVC). */
class VideoMediaDecoder(
    width: Int,
    height: Int,
    surface: Surface,
    codec: MediaVideoCodec = MediaVideoCodec.H264,
    hdr: Boolean = false,
    onDecoded: (MediaPicture) -> Unit = {},
    onFailure: () -> Unit = {},
    onDelivered: () -> Unit = {},
) : AutoCloseable {
    private val h264Decoder = if (codec == MediaVideoCodec.H264) {
        VideoDecoder(width, height, surface, onDecoded, onFailure, onDelivered)
    } else null
    private val hevcDecoder = if (codec == MediaVideoCodec.HEVC) {
        HevcVideoDecoder(width, height, surface, hdr, onDecoded, onFailure, onDelivered)
    } else null

    fun submit(picture: MediaPicture): VideoDecoderResult = when (picture) {
        is H264Picture -> h264Decoder?.submit(
            H264AccessUnit(
                timestamp = picture.unit.timestamp,
                nalUnits = picture.unit.nalUnits,
                isKeyframe = picture.unit.isKeyframe,
            ),
            picture,
        ) ?: VideoDecoderResult.Rejected(
            0L,
            VideoDecoderError.InvalidAccessUnit("H.264 picture arrived on an HEVC decoder"),
        )
        is HevcPicture -> hevcDecoder?.submit(picture) ?: VideoDecoderResult.Rejected(
            0L,
            VideoDecoderError.InvalidAccessUnit("HEVC picture arrived on an H.264 decoder"),
        )
    }

    fun reset() {
        h264Decoder?.reset()
        hevcDecoder?.reset()
    }

    override fun close() {
        h264Decoder?.close()
        hevcDecoder?.close()
    }
}
