// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

import android.view.Surface

/**
 * Owns the Android decoder for one negotiated High Performance leg (H.264 or HEVC).
 *
 * The underlying decoder is created lazily for the codec of each arriving picture, so a Mac that
 * answers an offer with H.264 after offering HEVC (or switches payloads mid-session) still decodes.
 */
class VideoMediaDecoder(
    private val surface: Surface,
    @Suppress("UNUSED_PARAMETER") codec: MediaVideoCodec = MediaVideoCodec.H264,
    private val hdr: Boolean = false,
    private val onDecoded: (MediaPicture, Int, Int) -> Unit = { _, _, _ -> },
    private val onFailure: () -> Unit = {},
    private val onDelivered: () -> Unit = {},
) : AutoCloseable {
    private var h264Decoder: VideoDecoder? = null
    private var hevcDecoder: HevcVideoDecoder? = null
    private var closed = false

    @Synchronized
    fun submit(picture: MediaPicture, inputTimeoutUs: Long = 0L): VideoDecoderResult {
        if (closed) {
            return VideoDecoderResult.Closed(h264Decoder?.generation ?: hevcDecoder?.generation ?: 0L)
        }
        return when (picture) {
            is H264Picture -> {
                hevcDecoder?.close()
                hevcDecoder = null
                val decoder = h264Decoder ?: VideoDecoder(
                    surface, onDecoded, onFailure, onDelivered,
                ).also { h264Decoder = it }
                decoder.submit(
                    H264AccessUnit(
                        timestamp = picture.unit.timestamp,
                        nalUnits = picture.unit.nalUnits,
                        isKeyframe = picture.unit.isKeyframe,
                    ),
                    picture,
                    inputTimeoutUs,
                )
            }
            is HevcPicture -> {
                h264Decoder?.close()
                h264Decoder = null
                val decoder = hevcDecoder ?: HevcVideoDecoder(
                    surface, hdr, onDecoded, onFailure, onDelivered,
                ).also { hevcDecoder = it }
                decoder.submit(picture, inputTimeoutUs)
            }
        }
    }

    @Synchronized
    fun reset() {
        h264Decoder?.reset()
        hevcDecoder?.reset()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        h264Decoder?.close()
        hevcDecoder?.close()
    }
}
