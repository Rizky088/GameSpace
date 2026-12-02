/*
 * Copyright (C) 2018 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package com.android.settingslib.display;

/**
 * Standard AOSP SettingsLib HLG gamma <-> linear display brightness conversion.
 * Implemented as a Java class so Kotlin star-imports (`import ...BrightnessUtils.*`) work.
 */
public final class BrightnessUtils {
    public static final int GAMMA_SPACE_MIN = 0;
    public static final int GAMMA_SPACE_MAX = 65535;

    private static final float R = 0.5f;
    private static final float A = 0.17883277f;
    private static final float B = 1f - 4f * A;
    private static final float C = 0.55991073f;

    private BrightnessUtils() {}

    public static float convertGammaToLinearFloat(int val, float min, float max) {
        final float normalizedVal = norm(GAMMA_SPACE_MIN, GAMMA_SPACE_MAX, val);
        final float ret;
        if (normalizedVal <= R) {
            ret = (float) Math.pow(normalizedVal / R, 2.0);
        } else {
            ret = (float) Math.exp((normalizedVal - C) / A) + B;
        }
        final float clamped = Math.max(0f, Math.min(12f, ret)) / 12f;
        return lerp(min, max, clamped);
    }

    public static int convertLinearToGammaFloat(float val, float min, float max) {
        final float normalizedVal = norm(min, max, val) * 12f;
        final float ret;
        if (normalizedVal <= 1f) {
            ret = (float) Math.sqrt(normalizedVal) * R;
        } else {
            ret = A * (float) Math.log(normalizedVal - B) + C;
        }
        final int gamma = Math.round(lerp(GAMMA_SPACE_MIN, GAMMA_SPACE_MAX, ret));
        return Math.max(GAMMA_SPACE_MIN, Math.min(GAMMA_SPACE_MAX, gamma));
    }

    private static float norm(float start, float stop, float value) {
        if (stop == start) return 0f;
        float r = (value - start) / (stop - start);
        return Math.max(0f, Math.min(1f, r));
    }

    private static float lerp(float start, float stop, float amount) {
        return start + (stop - start) * amount;
    }
}
