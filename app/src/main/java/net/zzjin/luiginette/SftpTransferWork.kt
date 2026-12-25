// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import java.io.File

/** Work items tracked by the session transfer queue; the local copy is deleted however a transfer ends. */
internal sealed interface SftpWork {
    class Upload(val staged: File, val size: Long, val remoteDirectory: String) : SftpWork
    class Download(val remotePath: String) : SftpWork
}

/** A local copy of a selected document, readable for as long as the queued upload runs. */
internal data class PreparedSftpUpload(val name: String, val staged: File, val size: Long)
