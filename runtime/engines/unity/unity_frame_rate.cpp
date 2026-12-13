#include "unity_frame_rate.hpp"

#include <sys/system_properties.h>

#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>

#include "../../core/logger.hpp"
#include "../../frameworks/frameworks_core.hpp"
#include "../../graphics/present_clock.hpp"

namespace machlator::engines::unity_frame_rate {
namespace {

constexpr const char* kTag = "MLR_UNITY";

using AddInternalCall = void (*)(const char*, void*);
using SetInt = void (*)(int32_t);
using GetInt = int32_t (*)();
using SetLevel = void (*)(int32_t, bool);

AddInternalCall g_add = nullptr;
SetInt g_set_vsync = nullptr, g_set_cap = nullptr;
GetInt g_get_vsync = nullptr;
SetLevel g_set_level = nullptr;

// Main thread only (Unity's own rule for these calls).
int32_t g_cap = -1;        // Application.targetFrameRate as the game set it
int32_t g_wanted = -1;     // QualitySettings.vSyncCount as the game set it, -1 = not yet
int32_t g_applied = -1;    // what the engine has from us

int32_t vsync_for_cap(int32_t cap) {
    const float hz = frameworks::get_display_config().refresh_hz;
    const double told = hz >= 20.0f ? hz : 60.0;  // the refresh rate the game knows: the display link's
    if (cap <= 0 || cap >= told) return 1;
    const int32_t n = static_cast<int32_t>(std::lround(told / cap));
    return n <= 4 && std::abs(told / n - cap) <= 1.0 ? n : 0;
}

void apply(const char* why) {
    if (!g_set_vsync || !g_get_vsync) return;
    const int32_t now = g_get_vsync();
    if (g_wanted < 0) g_wanted = now;
    const int32_t n = g_wanted > 0 || !gfx::present_clock::presents_from_ticks() ? g_wanted : vsync_for_cap(g_cap);
    if (n != now) g_set_vsync(n);
    static int32_t s_cap = -2, s_wanted = -2;
    if (n != g_applied || g_cap != s_cap || g_wanted != s_wanted) {
        s_cap = g_cap;
        s_wanted = g_wanted;
        MLR_LOGI(kTag, "%s: targetFrameRate %d, vSyncCount %d -> %d display link tick(s) per frame", why, g_cap, g_wanted, n);
        g_applied = n;
    }
}

void set_vsync(int32_t n) {
    g_wanted = n;
    g_set_vsync(n);
    apply("QualitySettings.vSyncCount");
}

int32_t get_vsync() { return g_wanted >= 0 ? g_wanted : g_get_vsync(); }

void set_cap(int32_t fps) {
    g_set_cap(fps);
    g_cap = fps;
    apply("Application.targetFrameRate");
}

// A quality level brings a vSyncCount of its own.
void set_level(int32_t level, bool expensive) {
    g_set_level(level, expensive);
    if (g_get_vsync) g_wanted = g_get_vsync();
    apply("QualitySettings.SetQualityLevel");
}

void add_internal_call(const char* name, void* fn) {
    if (name && fn) {
        const char* paren = std::strchr(name, '(');
        const size_t len = paren ? static_cast<size_t>(paren - name) : std::strlen(name);
        const auto is = [&](const char* s) { return std::strlen(s) == len && std::strncmp(name, s, len) == 0; };
        if (is("UnityEngine.QualitySettings::set_vSyncCount")) {
            g_set_vsync = reinterpret_cast<SetInt>(fn);
            fn = reinterpret_cast<void*>(&set_vsync);
        } else if (is("UnityEngine.QualitySettings::get_vSyncCount")) {
            g_get_vsync = reinterpret_cast<GetInt>(fn);
            fn = reinterpret_cast<void*>(&get_vsync);
        } else if (is("UnityEngine.Application::set_targetFrameRate")) {
            g_set_cap = reinterpret_cast<SetInt>(fn);
            fn = reinterpret_cast<void*>(&set_cap);
        } else if (is("UnityEngine.QualitySettings::SetQualityLevel")) {
            g_set_level = reinterpret_cast<SetLevel>(fn);
            fn = reinterpret_cast<void*>(&set_level);
        }
    }
    g_add(name, fn);
}

}  // namespace

void* wrap_dlsym(const char* symbol, void* address) {
    if (!address || std::strcmp(symbol, "il2cpp_add_internal_call") != 0) return address;
    char v[PROP_VALUE_MAX] = {};
    if (__system_property_get("debug.mlr.unityvsync", v) > 0 && v[0] == '0') {
        MLR_LOGI(kTag, "Vertical sync on display link ticks: left to the game (debug.mlr.unityvsync)");
        return address;
    }
    g_add = reinterpret_cast<AddInternalCall>(address);
    return reinterpret_cast<void*>(&add_internal_call);
}

}  // namespace machlator::engines::unity_frame_rate
