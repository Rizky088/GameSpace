/*
 * NDK compatibility shim for <cutils/properties.h>
 * Replaces private libcutils dependency with bionic's __system_property_get
 * so libAFME_layer.so and libVkLayer_AFME.so link cleanly against public NDK libs.
 * SPDX-License-Identifier: Apache-2.0
 */
#pragma once

#include <cstring>
#include <sys/system_properties.h>

#ifndef PROPERTY_VALUE_MAX
#define PROPERTY_VALUE_MAX PROP_VALUE_MAX
#endif

#ifndef PROPERTY_KEY_MAX
#define PROPERTY_KEY_MAX PROP_NAME_MAX
#endif

static inline int property_get(const char* key, char* value, const char* default_value) {
    int len = __system_property_get(key, value);
    if (len > 0) {
        return len;
    }
    if (default_value != nullptr) {
        size_t dlen = strlen(default_value);
        if (dlen >= PROPERTY_VALUE_MAX) dlen = PROPERTY_VALUE_MAX - 1;
        memcpy(value, default_value, dlen);
        value[dlen] = '\0';
        return static_cast<int>(dlen);
    }
    value[0] = '\0';
    return 0;
}
