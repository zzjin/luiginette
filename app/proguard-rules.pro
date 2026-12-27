# Copyright © 2026 Luiginette contributors
# SPDX-License-Identifier: GPL-3.0-or-later

# Keep line numbers for the local crash recorder (MainActivity.installCrashRecorder)
# without leaking local source file paths.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Compose compiler synthetic stability fields are read by generated call sites.
# R8 can remove them when it cannot prove the read, which crashes with
# NoSuchFieldError (for example on inner classes passed to composables).
-keepclassmembers class * {
    static int $stable;
}
