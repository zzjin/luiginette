// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette

import android.content.ClipData
import android.text.Html
import net.zzjin.luiginette.clipboard.ClipboardContent
import net.zzjin.luiginette.clipboard.MacClipboard

internal object AndroidClipboard {
    /** Read only inline values. Never open a content URI or serialize an intent. */
    fun read(clip: ClipData?): ClipboardContent? {
        if (clip == null || clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        val text = item.text?.toString() ?: return null
        val content = ClipboardContent(text, item.htmlText?.takeIf { it.isNotEmpty() })
        if (MacClipboard.canSend(content)) return content
        return content.copy(html = null).takeIf { text.isNotEmpty() && MacClipboard.canSend(it) }
    }

    fun write(content: ClipboardContent): ClipData {
        val html = content.html
        if (html.isNullOrEmpty()) return ClipData.newPlainText("Luiginette", content.text)
        val plain = content.text.ifEmpty { Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString() }
        return ClipData.newHtmlText("Luiginette", plain, html)
    }
}
