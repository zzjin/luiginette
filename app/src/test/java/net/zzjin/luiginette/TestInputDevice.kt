// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette

import android.view.InputDevice

/** Builds a non-virtual input device through the framework Builder for Robolectric tests. */
internal fun testInputDevice(
    id: Int,
    name: String,
    sources: Int,
    keyboardType: Int? = null,
): InputDevice {
    val builderClass = Class.forName("android.view.InputDevice\$Builder")
    val builder = builderClass.getDeclaredConstructor().newInstance()
    fun set(method: String, value: Any) {
        val type: Class<*> = if (value is Int) Int::class.javaPrimitiveType!! else String::class.java
        builderClass.getMethod(method, type).invoke(builder, value)
    }
    set("setId", id)
    set("setName", name)
    set("setSources", sources)
    if (keyboardType != null) set("setKeyboardType", keyboardType)
    return builderClass.getMethod("build").invoke(builder) as InputDevice
}
