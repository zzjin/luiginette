// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.media

import android.annotation.SuppressLint
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat

/** Keep the component name: the default HEVC decoder might only support 4:2:0. */
@SuppressLint("InlinedApi")
object HevcCapability {
    private val decoders by lazy {
        val mime = MediaFormat.MIMETYPE_VIDEO_HEVC
        runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.toList() }
            .getOrDefault(emptyList()).mapNotNull { info ->
                try {
                    if (info.isEncoder || !info.isHardwareAccelerated || info.isSoftwareOnly ||
                        info.supportedTypes.none { it.equals(mime, true) }
                    ) return@mapNotNull null
                    val caps = info.getCapabilitiesForType(mime)
                    Decoder(info.name, caps.profileLevels.map { it.profile }.toSet())
                } catch (_: RuntimeException) {
                    null // A broken component must not hide other decoders.
                }
            }
    }

    fun decodesHevc444(): Boolean = decoders.any { it.supports(false) }
    fun decodesHevc444TenBit(): Boolean = decoders.any { it.supports(true) }
    internal fun names(hdr: Boolean) = decoders.filter { it.supports(hdr) }.map { it.name }

    internal data class Decoder(val name: String, val profiles: Set<Int>) {
        // Android has no Main44410 constant. Main10 on the same component is only a hint;
        // configure with the actual 4:4:4 parameter sets and propagate a refusal to the session.
        fun supports(hdr: Boolean): Boolean = CodecProfileLevel.HEVCProfileMain444 in profiles &&
            (!hdr || CodecProfileLevel.HEVCProfileMain10 in profiles ||
                CodecProfileLevel.HEVCProfileMain10HDR10 in profiles ||
                CodecProfileLevel.HEVCProfileMain10HDR10Plus in profiles)
    }
}
