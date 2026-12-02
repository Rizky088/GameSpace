/*
 * Copyright (C) 2018 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package com.android.settingslib.display

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Standard AOSP SettingsLib HLG gamma <-> linear display brightness conversion.
 */
object BrightnessUtils {
    const val GAMMA_SPACE_MIN = 0
    const val GAMMA_SPACE_MAX = 65535

    private const val R = 0.5f
    private const val A = 0.17883277f
    private const val B = 1f - 4f * A
    private const val C = 0.55991073f

    @JvmStatic
    fun convertGammaToLinearFloat(valInt: Int, min: Float, max: Float): Float {
        val normalizedVal = norm(GAMMA_SPACE_MIN.toFloat(), GAMMA_SPACE_MAX.toFloat(), valInt.toFloat())
        val ret = if (normalizedVal <= R) {
            (normalizedVal / R).pow(2f)
        } else {
            exp((normalizedVal - C) / A) + B
        }
        val normalizedRet = ret.coerceIn(0f, 12f) / 12f
        return lerp(min, max, normalizedRet)
    }

    @JvmStatic
    fun convertLinearToGammaFloat(valFloat: Float, min: Float, max: Float): Int {
        val normalizedVal = norm(min, max, valFloat) * 12f
        val ret = if (normalizedVal <= 1f) {
            sqrt(normalizedVal) * R
        } else {
            A * ln(normalizedVal - B) + C
        }
        return lerp(GAMMA_SPACE_MIN.toFloat(), GAMMA_SPACE_MAX.toFloat(), ret).roundToInt()
            .coerceIn(GAMMA_SPACE_MIN, GAMMA_SPACE_MAX)
    }

    private fun norm(start: Float, stop: Float, value: Float): Float {
        if (stop == start) return 0f
        return ((value - start) / (stop - start)).coerceIn(0f, 1f)
    }

    private fun lerp(start: Float, stop: Float, amount: Float): Float =
        start + (stop - start) * amount
}
