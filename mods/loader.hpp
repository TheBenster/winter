#pragma once
#include "winter_plugin.h"
#include <dlfcn.h>
#include <string>

namespace winter_mods {
// Only libraries bundled in the APK. Never accept a path from a launch intent or shared storage.
struct Plugin {
    const char* library;
    unsigned bit;
    WinterUpdate update = nullptr;
    bool attempted = false;

    std::string run(const WinterFrame& frame) {
        if (!attempted) {
            attempted = true;
            // Keep the handle for the lifetime of the isolated game process.
            void* handle = dlopen(library, RTLD_NOW | RTLD_LOCAL);
            if (handle) update = reinterpret_cast<WinterUpdate>(dlsym(handle,"winter_update_v1"));
            if (!update) return std::string("Cannot load ") + library;
        }
        if (!update) return {};
        char buf[320]{};
        update(&frame, buf, sizeof(buf));
        buf[sizeof(buf)-1] = 0;
        return buf;
    }
};
struct Loader {
    Plugin plugins[2] = {{"libwinter_scene.so",1},{"libwinter_windows.so",2}};
    std::string tick(unsigned mask, const WinterFrame& frame) {
        std::string result;
        for (auto& p : plugins) if (mask & p.bit) {
            auto msg = p.run(frame);
            if (msg.empty()) continue;
            if (!result.empty()) result += "\n";
            result += msg;
        }
        return result;
    }
};
}
