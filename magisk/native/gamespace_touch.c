/*
 * Copyright (C) 2026 Rizky088 & IRedDragonICY
 * SPDX-License-Identifier: Apache-2.0
 *
 * Native /dev/xiaomi-touch ioctl CLI bridge for Xiaomi Pad 6S Pro (sheng / SM8550)
 * and other Xiaomi devices running custom AOSP/AOSPA ROMs without HyperOS's
 * vendor.xiaomi.hw.touchfeature.ITouchFeature AIDL service.
 *
 * Verified against Xiaomi SM8550 (kalama/sheng) kernel xiaomi_touch driver ABI:
 *   IOCTL_SELECT_TOUCH_ID = 0x40005403
 *   IOCTL_COMMON_DATA     = 0xC2085400 (sizeof == 520 bytes)
 *
 * Usage:
 *   gamespace_touch set   <mode> <value>
 *   gamespace_touch get   <mode>
 *   gamespace_touch def   <mode>
 *   gamespace_touch min   <mode>
 *   gamespace_touch max   <mode>
 *   gamespace_touch reset <mode>
 */

#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#define TOUCH_DEV_PATH        "/dev/xiaomi-touch"
#define IOCTL_SELECT_TOUCH_ID 0x40005403UL
#define IOCTL_COMMON_DATA     0xC2085400UL

enum touch_cmd {
    CMD_SET_CUR_VALUE = 0,
    CMD_GET_CUR_VALUE = 1,
    CMD_GET_DEF_VALUE = 2,
    CMD_GET_MIN_VALUE = 3,
    CMD_GET_MAX_VALUE = 4,
    CMD_GET_MODE_VALUE = 5,
    CMD_RESET_MODE = 6,
};

struct xiaomi_touch_common_data {
    int8_t   touch_id;
    int8_t   cmd;
    uint16_t mode;
    uint16_t data_len;
    uint16_t pad;
    int32_t  data_buf[128];
};

_Static_assert(sizeof(struct xiaomi_touch_common_data) == 520,
               "xiaomi_touch_common_data ABI size must be 520 bytes");

static int parse_int(const char *s, int *out) {
    char *end = NULL;
    errno = 0;
    long v = strtol(s, &end, 10);
    if (errno != 0 || end == s || *end != '\0') {
        return -1;
    }
    *out = (int)v;
    return 0;
}

static void usage(const char *prog) {
    fprintf(stderr,
            "Usage: %s <set|get|def|min|max|reset> <mode> [value]\n",
            prog);
}

int main(int argc, char **argv) {
    if (argc < 3) {
        usage(argv[0]);
        return 2;
    }

    const char *op = argv[1];
    int mode = 0;
    if (parse_int(argv[2], &mode) != 0 || mode < 0 || mode > 65535) {
        fprintf(stderr, "Invalid mode: %s\n", argv[2]);
        return 2;
    }

    int cmd = -1;
    int value = 0;
    int print_result = 0;

    if (strcmp(op, "set") == 0) {
        if (argc < 4 || parse_int(argv[3], &value) != 0) {
            fprintf(stderr, "set requires an integer value\n");
            return 2;
        }
        cmd = CMD_SET_CUR_VALUE;
    } else if (strcmp(op, "get") == 0) {
        cmd = CMD_GET_CUR_VALUE;
        print_result = 1;
    } else if (strcmp(op, "def") == 0) {
        cmd = CMD_GET_DEF_VALUE;
        print_result = 1;
    } else if (strcmp(op, "min") == 0) {
        cmd = CMD_GET_MIN_VALUE;
        print_result = 1;
    } else if (strcmp(op, "max") == 0) {
        cmd = CMD_GET_MAX_VALUE;
        print_result = 1;
    } else if (strcmp(op, "reset") == 0) {
        cmd = CMD_RESET_MODE;
    } else {
        usage(argv[0]);
        return 2;
    }

    int fd = open(TOUCH_DEV_PATH, O_RDWR);
    if (fd < 0) {
        fprintf(stderr, "Failed to open %s: %s\n", TOUCH_DEV_PATH, strerror(errno));
        return 1;
    }

    if (ioctl(fd, IOCTL_SELECT_TOUCH_ID, 0) < 0) {
        /* Some kernels allow common_data without explicit select; warn only */
        fprintf(stderr, "Warning: SELECT_TOUCH_ID failed: %s\n", strerror(errno));
    }

    struct xiaomi_touch_common_data data;
    memset(&data, 0, sizeof(data));
    data.touch_id = 0;
    data.cmd = (int8_t)cmd;
    data.mode = (uint16_t)mode;
    data.data_len = 1;
    data.data_buf[0] = (int32_t)value;

    int rc = ioctl(fd, IOCTL_COMMON_DATA, &data);
    int saved_errno = errno;
    close(fd);

    if (rc < 0) {
        fprintf(stderr, "ioctl(COMMON_DATA, cmd=%d, mode=%d) failed: %s\n",
                cmd, mode, strerror(saved_errno));
        return 1;
    }

    if (print_result) {
        printf("%d\n", data.data_buf[0]);
    }

    return 0;
}
