/*
 * Copyright (C) 2026 Rizky088 & IRedDragonICY
 * SPDX-License-Identifier: Apache-2.0
 *
 * GameSpace Phase 2 Per-Game Opt-In Zygisk Loader for AFME + SGSR + AF.
 *
 * Architecture:
 *  - Runs ONLY for games explicitly opted into AFME / SGSR / AF inside
 *    /data/adb/gamespace/config.json (read by the root companion daemon).
 *  - Non-opted-in apps (99.9% of processes, banking apps, browsers, system UI,
 *    and games with AFME/SGSR/AF OFF) immediately unload via
 *    DLCLOSE_MODULE_LIBRARY with zero hooks and zero memory footprint.
 *  - For armed games:
 *      1. Companion stages persist.sys.afme.* & persist.sys.sgsr.* BEFORE
 *         the game creates its first EGL context or Vulkan swapchain.
 *      2. postAppSpecialize configures android.os.GraphicsEnvironment via JNI
 *         (using the ROM's native libc++ std::string ABI) to point layer search
 *         at /system/lib64/afme for libAFME_layer.so & VK_LAYER_AFME_frame_gen.
 *      3. PLT-hooks ONLY bool GraphicsEnv::isDebuggable() (-> true) and
 *         NativeLoaderNamespace* GraphicsEnv::getAppNamespace() (-> nullptr)
 *         inside libEGL.so & libvulkan.so so layers load cleanly on user builds
 *         without setting PR_SET_DUMPABLE.
 */
#include <sys/types.h>
#include "zygisk.hpp"

#include <android/log.h>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <string>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

#define LOG_TAG "AFME-Zygisk"
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define ALOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char* kConfigPath = "/data/adb/gamespace/config.json";
constexpr const char* kAfmeLayerDir = "/system/lib64/afme";
constexpr const char* kAfmeVkLayer = "VK_LAYER_AFME_frame_gen";
constexpr const char* kAfmeGlesLayer = "libAFME_layer.so";

struct AfmeArmReply {
    uint8_t armed;
    uint8_t fg;
    uint8_t multiplier;
    uint8_t method;
    uint8_t sgsr_mode;
    uint8_t af_taps;
    uint8_t smooth_motion;
    uint8_t vrs_fg;
};

// ── Exact read/write helpers over Unix socket ───────────────────────────────

bool readFull(int fd, void* buf, size_t len) {
    auto* p = static_cast<uint8_t*>(buf);
    while (len > 0) {
        ssize_t n = read(fd, p, len);
        if (n <= 0) return false;
        p += n;
        len -= static_cast<size_t>(n);
    }
    return true;
}

bool writeFull(int fd, const void* buf, size_t len) {
    auto* p = static_cast<const uint8_t*>(buf);
    while (len > 0) {
        ssize_t n = write(fd, p, len);
        if (n <= 0) return false;
        p += n;
        len -= static_cast<size_t>(n);
    }
    return true;
}

// ── Minimal dependency-free JSON lookup for /data/adb/gamespace/config.json ─

std::string readFile(const char* path, size_t maxBytes = 131072) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return {};
    std::string out;
    char buf[4096];
    while (out.size() < maxBytes) {
        ssize_t n = read(fd, buf, sizeof(buf));
        if (n <= 0) break;
        out.append(buf, static_cast<size_t>(n));
    }
    close(fd);
    return out;
}

size_t skipWs(const std::string& s, size_t pos) {
    while (pos < s.size() && std::isspace(static_cast<unsigned char>(s[pos]))) ++pos;
    return pos;
}

// Finds the value substring for a key inside a flat JSON object slice [objStart, objEnd).
bool extractJsonValueInSlice(
        const std::string& json, size_t sliceStart, size_t sliceEnd,
        const std::string& key, std::string& outVal) {
    std::string needle = "\"" + key + "\"";
    size_t pos = sliceStart;
    while (pos < sliceEnd) {
        size_t found = json.find(needle, pos);
        if (found == std::string::npos || found >= sliceEnd) return false;
        size_t afterKey = skipWs(json, found + needle.size());
        if (afterKey < sliceEnd && json[afterKey] == ':') {
            size_t valStart = skipWs(json, afterKey + 1);
            if (valStart >= sliceEnd) return false;
            if (json[valStart] == '"') {
                size_t p = valStart + 1;
                std::string res;
                while (p < sliceEnd && json[p] != '"') {
                    if (json[p] == '\\' && p + 1 < sliceEnd) ++p;
                    res.push_back(json[p++]);
                }
                outVal = res;
                return true;
            } else if (json[valStart] == '{') {
                int depth = 0;
                size_t p = valStart;
                bool inStr = false;
                while (p < sliceEnd) {
                    char c = json[p];
                    if (c == '"' && (p == 0 || json[p - 1] != '\\')) inStr = !inStr;
                    else if (!inStr) {
                        if (c == '{') ++depth;
                        else if (c == '}') {
                            --depth;
                            if (depth == 0) {
                                outVal = json.substr(valStart, p - valStart + 1);
                                return true;
                            }
                        }
                    }
                    ++p;
                }
                return false;
            } else {
                size_t p = valStart;
                while (p < sliceEnd && json[p] != ',' && json[p] != '}' &&
                       !std::isspace(static_cast<unsigned char>(json[p]))) {
                    ++p;
                }
                outVal = json.substr(valStart, p - valStart);
                return true;
            }
        }
        pos = found + needle.size();
    }
    return false;
}

bool extractPerAppVal(
        const std::string& rootJson, const char* mapKey,
        const std::string& pkg, std::string& outVal) {
    std::string subObj;
    if (!extractJsonValueInSlice(rootJson, 0, rootJson.size(), mapKey, subObj)) {
        return false;
    }
    if (subObj.empty() || subObj[0] != '{') return false;
    return extractJsonValueInSlice(subObj, 0, subObj.size(), pkg, outVal);
}

int parseIntOr(const std::string& s, int defVal) {
    if (s.empty()) return defVal;
    char* end = nullptr;
    long v = std::strtol(s.c_str(), &end, 10);
    if (end == s.c_str()) return defVal;
    return static_cast<int>(v);
}

bool parseBoolOr(const std::string& s, bool defVal) {
    if (s == "true" || s == "1") return true;
    if (s == "false" || s == "0") return false;
    return defVal;
}

// ── Companion root property setter (no shell injection, pure execv) ─────────

const char* findPropBinary() {
    static const char* kCandidates[] = {
        "/data/adb/ksu/bin/resetprop",
        "/data/adb/magisk/resetprop",
        "/data/adb/ap/bin/resetprop",
        "/system/bin/setprop",
    };
    for (const char* p : kCandidates) {
        if (access(p, X_OK) == 0) return p;
    }
    return "/system/bin/setprop";
}

void setPropSync(const char* propBin, const char* key, const char* val) {
    pid_t pid = fork();
    if (pid == 0) {
        int devnull = open("/dev/null", O_RDWR);
        if (devnull >= 0) {
            dup2(devnull, STDIN_FILENO);
            dup2(devnull, STDOUT_FILENO);
            dup2(devnull, STDERR_FILENO);
            if (devnull > 2) close(devnull);
        }
        const char* argv[] = {propBin, key, val, nullptr};
        execv(propBin, const_cast<char* const*>(argv));
        _exit(127);
    } else if (pid > 0) {
        int status = 0;
        waitpid(pid, &status, 0);
    }
}

void companionHandler(int clientFd) {
    AfmeArmReply reply{};
    uint16_t pkgLen = 0;
    if (!readFull(clientFd, &pkgLen, sizeof(pkgLen)) || pkgLen == 0 || pkgLen >= 256) {
        writeFull(clientFd, &reply, sizeof(reply));
        return;
    }

    char pkgBuf[256] = {};
    if (!readFull(clientFd, pkgBuf, pkgLen)) {
        writeFull(clientFd, &reply, sizeof(reply));
        return;
    }
    pkgBuf[pkgLen] = '\0';
    std::string pkg(pkgBuf);

    // Never arm GameSpace itself or core Android system packages
    if (pkg == "com.ireddragonicy.gamespace" ||
        pkg == "android" ||
        pkg == "system_server" ||
        pkg.rfind("com.android.", 0) == 0) {
        writeFull(clientFd, &reply, sizeof(reply));
        return;
    }

    // Verify AFME libraries actually exist on device before arming
    if (access("/system/lib64/afme/libAFME_layer.so", R_OK) != 0 &&
        access("/system/lib64/afme/libVkLayer_AFME.so", R_OK) != 0) {
        writeFull(clientFd, &reply, sizeof(reply));
        return;
    }

    std::string json = readFile(kConfigPath);
    if (json.empty()) {
        writeFull(clientFd, &reply, sizeof(reply));
        return;
    }

    std::string v;
    int mult = 0;
    if (extractPerAppVal(json, "gamespace_afme_multiplier", pkg, v)) mult = parseIntOr(v, 0);

    int method = 0;
    if (extractPerAppVal(json, "gamespace_afme_method", pkg, v)) method = parseIntOr(v, 0);

    std::string factor;
    if (extractPerAppVal(json, "gamespace_afme_factor", pkg, v) && v != "auto") factor = v;

    int sgsr = 0;
    if (extractPerAppVal(json, "gamespace_sgsr_mode", pkg, v)) sgsr = parseIntOr(v, 0);

    int afTaps = 0;
    if (extractPerAppVal(json, "gamespace_gpu_af", pkg, v)) afTaps = parseIntOr(v, 0);
    if (afTaps != 2 && afTaps != 4 && afTaps != 8 && afTaps != 16) afTaps = 0;

    bool smooth = true;
    if (extractPerAppVal(json, "gamespace_smooth_motion", pkg, v)) smooth = parseBoolOr(v, true);

    int vrs = 0;
    if (extractPerAppVal(json, "gamespace_vrs_level", pkg, v)) vrs = parseIntOr(v, 0);

    int displayHz = 144;
    if (extractJsonValueInSlice(json, 0, json.size(), "display_hz", v)) {
        int hz = parseIntOr(v, 144);
        if (hz >= 30 && hz <= 240) displayHz = hz;
    }

    bool wantFg = (mult >= 2 && mult <= 4);
    bool wantSgsr = (sgsr >= 1 && sgsr <= 3);
    bool wantAf = (afTaps > 0);
    bool armed = wantFg || wantSgsr || wantAf;

    if (armed) {
        int resolvedMethod = (method == 1 || sgsr == 3) ? 1 : 0;
        const char* propBin = findPropBinary();
        char numBuf[16];

        setPropSync(propBin, "persist.sys.afme.enable", "1");
        setPropSync(propBin, "persist.sys.afme.fg", wantFg ? "1" : "0");
        if (wantFg) {
            snprintf(numBuf, sizeof(numBuf), "%d", mult);
            setPropSync(propBin, "persist.sys.afme.multiplier", numBuf);
        }
        snprintf(numBuf, sizeof(numBuf), "%d", resolvedMethod);
        setPropSync(propBin, "persist.sys.afme.method", numBuf);
        setPropSync(propBin, "persist.sys.afme.factor", factor.c_str());
        snprintf(numBuf, sizeof(numBuf), "%d", displayHz);
        setPropSync(propBin, "persist.sys.afme.display_hz", numBuf);
        setPropSync(propBin, "persist.sys.sgsr.enable", wantSgsr ? "1" : "0");
        snprintf(numBuf, sizeof(numBuf), "%d", sgsr);
        setPropSync(propBin, "persist.sys.sgsr.mode", numBuf);
        snprintf(numBuf, sizeof(numBuf), "%d", afTaps);
        setPropSync(propBin, "persist.sys.afme.af", numBuf);
        setPropSync(propBin, "persist.sys.afme.smooth_motion", smooth ? "1" : "0");
        setPropSync(propBin, "persist.sys.afme.vrs_fg", vrs > 0 ? "1" : "1");
        setPropSync(propBin, "persist.sys.afme.hud_mask", "1");
        setPropSync(propBin, "persist.sys.afme.anti_ghost", "1");

        reply.armed = 1;
        reply.fg = wantFg ? 1 : 0;
        reply.multiplier = static_cast<uint8_t>(wantFg ? mult : 0);
        reply.method = static_cast<uint8_t>(resolvedMethod);
        reply.sgsr_mode = static_cast<uint8_t>(sgsr);
        reply.af_taps = static_cast<uint8_t>(afTaps);
        reply.smooth_motion = smooth ? 1 : 0;
        reply.vrs_fg = 1;
    }

    writeFull(clientFd, &reply, sizeof(reply));
}

// ── PLT hook replacements (pure C-ABI bool & ptr — zero std::string ABI) ────

bool hook_isDebuggable(void* /*self*/) {
    return true;
}

void* hook_getAppNamespace(void* /*self*/) {
    return nullptr;
}

// ── Zygisk Module Implementation ────────────────────────────────────────────

class AfmeZygiskModule : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api* api, JNIEnv* env) override {
        api_ = api;
        env_ = env;
    }

    void preAppSpecialize(zygisk::AppSpecializeArgs* args) override {
        if (!args || !args->nice_name) {
            api_->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            return;
        }

        const char* rawName = env_->GetStringUTFChars(args->nice_name, nullptr);
        if (!rawName) {
            api_->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        std::string procName(rawName);
        env_->ReleaseStringUTFChars(args->nice_name, rawName);

        // Skip helper subprocesses (e.g., com.game:push, :webview)
        if (procName.empty() || procName.size() >= 255 || procName.find(':') != std::string::npos) {
            api_->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            return;
        }

        int fd = api_->connectCompanion();
        if (fd < 0) {
            api_->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            return;
        }

        uint16_t len = static_cast<uint16_t>(procName.size());
        AfmeArmReply reply{};
        bool ok = writeFull(fd, &len, sizeof(len)) &&
                  writeFull(fd, procName.data(), len) &&
                  readFull(fd, &reply, sizeof(reply));
        close(fd);

        if (!ok || !reply.armed) {
            // Unload completely — zero footprint on all non-opted-in apps
            api_->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
            return;
        }

        armed_ = true;
        reply_ = reply;
        pkgName_ = procName;
    }

    void postAppSpecialize(const zygisk::AppSpecializeArgs* /*args*/) override {
        if (!armed_) return;

        // 1. Configure Android GraphicsEnvironment via JNI (uses ROM's own libc++ std::string)
        configureGraphicsEnvJni();

        // 2. PLT-hook libEGL.so and libvulkan.so so layers load cleanly on user builds
        //    without needing PR_SET_DUMPABLE or app linker namespace restrictions.
        hookGraphicsLibrary("/system/lib64/libEGL.so");
        hookGraphicsLibrary("/system/lib64/libvulkan.so");
        api_->pltHookCommit();

        ALOGI("armed %s (fg=%u mult=%ux method=%u sgsr=%u af=%u)",
              pkgName_.c_str(), reply_.fg, reply_.multiplier,
              reply_.method, reply_.sgsr_mode, reply_.af_taps);
    }

    void preServerSpecialize(zygisk::ServerSpecializeArgs* /*args*/) override {
        api_->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
    }

private:
    void configureGraphicsEnvJni() {
        jclass cls = env_->FindClass("android/os/GraphicsEnvironment");
        if (!cls) {
            env_->ExceptionClear();
            ALOGW("GraphicsEnvironment class not found");
            return;
        }

        jmethodID mSetLayerPaths = env_->GetStaticMethodID(
            cls, "setLayerPaths", "(Ljava/lang/ClassLoader;Ljava/lang/String;)V");
        jmethodID mSetDebugLayers = env_->GetStaticMethodID(
            cls, "setDebugLayers", "(Ljava/lang/String;)V");
        jmethodID mSetDebugLayersGLES = env_->GetStaticMethodID(
            cls, "setDebugLayersGLES", "(Ljava/lang/String;)V");

        if (mSetLayerPaths) {
            jstring jPath = env_->NewStringUTF(kAfmeLayerDir);
            env_->CallStaticVoidMethod(cls, mSetLayerPaths, nullptr, jPath);
            env_->DeleteLocalRef(jPath);
            if (env_->ExceptionCheck()) env_->ExceptionClear();
        }
        if (mSetDebugLayers) {
            jstring jVk = env_->NewStringUTF(kAfmeVkLayer);
            env_->CallStaticVoidMethod(cls, mSetDebugLayers, jVk);
            env_->DeleteLocalRef(jVk);
            if (env_->ExceptionCheck()) env_->ExceptionClear();
        }
        if (mSetDebugLayersGLES) {
            jstring jGles = env_->NewStringUTF(kAfmeGlesLayer);
            env_->CallStaticVoidMethod(cls, mSetDebugLayersGLES, jGles);
            env_->DeleteLocalRef(jGles);
            if (env_->ExceptionCheck()) env_->ExceptionClear();
        }

        env_->DeleteLocalRef(cls);
    }

    void hookGraphicsLibrary(const char* path) {
        dev_t dev = 0;
        ino_t ino = 0;
        bool found = false;

        if (FILE* fp = fopen("/proc/self/maps", "r")) {
            char line[512];
            const char* base = strrchr(path, '/');
            const char* suffix = base ? base : path;
            size_t suffixLen = strlen(suffix);
            while (fgets(line, sizeof(line), fp)) {
                unsigned int maj = 0, min = 0;
                unsigned long long parsedIno = 0;
                char mappedPath[256] = {};
                if (sscanf(line, "%*x-%*x %*4s %*x %x:%x %llu %255s",
                           &maj, &min, &parsedIno, mappedPath) == 4) {
                    size_t mlen = strlen(mappedPath);
                    if (mlen >= suffixLen &&
                        strcmp(mappedPath + mlen - suffixLen, suffix) == 0) {
                        dev = makedev(maj, min);
                        ino = static_cast<ino_t>(parsedIno);
                        found = true;
                        break;
                    }
                }
            }
            fclose(fp);
        }

        if (!found) {
            struct stat st{};
            if (stat(path, &st) != 0) return;
            dev = st.st_dev;
            ino = st.st_ino;
        }

        api_->pltHookRegister(
            dev, ino,
            "_ZN7android11GraphicsEnv12isDebuggableEv",
            reinterpret_cast<void*>(hook_isDebuggable), nullptr);

        api_->pltHookRegister(
            dev, ino,
            "_ZN7android11GraphicsEnv15getAppNamespaceEv",
            reinterpret_cast<void*>(hook_getAppNamespace), nullptr);
    }

    zygisk::Api* api_ = nullptr;
    JNIEnv* env_ = nullptr;
    bool armed_ = false;
    AfmeArmReply reply_{};
    std::string pkgName_;
};

} // namespace

REGISTER_ZYGISK_MODULE(AfmeZygiskModule)
REGISTER_ZYGISK_COMPANION(companionHandler)
