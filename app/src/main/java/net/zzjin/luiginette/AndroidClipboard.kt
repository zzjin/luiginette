// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.content.ClipData
import android.content.ClipDescription
import android.os.PersistableBundle
import android.text.Html
import net.zzjin.luiginette.clipboard.ClipboardContent
import net.zzjin.luiginette.clipboard.MacClipboard

internal object AndroidClipboard {
    const val EXTRA_OWN_WRITE = "net.zzjin.luiginette.OWN_WRITE"

    /** Password managers mark secrets with this flag so background polling never forwards them. */
    fun isSensitive(clip: ClipData?): Boolean =
        clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true

    /** A clip this app wrote while mirroring the Mac pasteboard must not echo back to the Mac. */
    fun isOwnWrite(clip: ClipData?): Boolean =
        clip?.description?.extras?.getBoolean(EXTRA_OWN_WRITE, false) == true

    /** Read only inline values. Never open a content URI or serialize an intent. */
    fun read(clip: ClipData?, allowSensitive: Boolean = false): ClipboardContent? {
        if (clip == null || clip.itemCount == 0) return null
        if (!allowSensitive && isSensitive(clip)) return null
        // The 1.5 s background poll uses the default signature; manual paste may still read this clip.
        if (isOwnWrite(clip) && !allowSensitive) return null
        val item = clip.getItemAt(0)
        val text = item.text?.toString() ?: return null
        val content = ClipboardContent(text, item.htmlText?.takeIf { it.isNotEmpty() })
        if (MacClipboard.canSend(content)) return content
        return content.copy(html = null).takeIf { text.isNotEmpty() && MacClipboard.canSend(it) }
    }

    fun write(content: ClipboardContent): ClipData {
        val html = content.html
        val png = content.png
        val clip = when {
            !html.isNullOrEmpty() -> {
                val plain = content.text.ifEmpty { Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString() }
                ClipData.newHtmlText("Luiginette", plain, html)
            }
            // Image-only replies carry no text or HTML flavour; keep a valid placeholder clip.
            content.text.isEmpty() && png != null && png.isNotEmpty() ->
                ClipData.newPlainText("Luiginette", "")
            else -> ClipData.newPlainText("Luiginette", content.text)
        }
        clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_OWN_WRITE, true) }
        return clip
    }
}
