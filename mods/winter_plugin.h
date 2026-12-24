#pragma once
#include <stddef.h>
#include <stdint.h>

// Read-only snapshot. Borrowed strings are valid only during this synchronous call.
// Return an empty message to suppress the HUD notification.
struct WinterFrame {
    uint32_t version;
    const char* scene;
    uint32_t capabilities;
};
enum WinterCapability { CameraRender = 1, RenderTarget = 2, ShaderFind = 4, Interop = 8 };
using WinterUpdate = void (*)(const WinterFrame*, char*, size_t);
#define WINTER_PLUGIN extern "C" __attribute__((visibility("default"))) void winter_update_v1
