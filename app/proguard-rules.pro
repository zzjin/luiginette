# Copyright © 2026 Luiginette contributors
# SPDX-License-Identifier: GPL-3.0-or-later

# Keep line numbers for the local crash recorder (MainActivity.installCrashRecorder)
# without leaking local source file paths.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
