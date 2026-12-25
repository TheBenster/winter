#pragma once
#include "../../mods/loader.hpp"
#include "pause_save.hpp"
#include "seamless_interiors.hpp"
#include "../graphics/metal/metal_api.hpp"
#include <mutex>

namespace machlator::frameworks::mods {
inline std::atomic<unsigned> requested{0};
inline std::mutex lock;
inline std::string pending;
inline void publish(const std::string& message) {
    if (message.empty()) return;
    MLR_LOGI("WinterMods", "%s", message.c_str());
    std::lock_guard guard(lock);
    pending = message;
}

// Resolve a small subset of IL2CPP independently of the pause menu. No game methods
// are invoked. Only metadata and the checked static scene name are exposed to plugins.
struct Snapshot {
    using P = void*;
    pause_save::Api api;
    unsigned caps = 0;
    bool init(loader::SymbolResolver& symbols) {
        auto lookup = [&](const char* name) { return symbols.resolve("",name,true); };
#define BIND(name) api.name = reinterpret_cast<decltype(api.name)>(lookup("_il2cpp_" #name)); if (!api.name) { publish("Missing IL2CPP: " #name); return false; }
        BIND(domain_get)
        BIND(thread_current)
        BIND(domain_get_assemblies)
        BIND(assembly_get_image)
        BIND(image_get_name)
        BIND(class_from_name)
        BIND(class_get_method_from_name)
        BIND(class_get_field_from_name)
        BIND(field_get_flags)
        BIND(field_get_type)
        BIND(type_get_type)
        BIND(field_static_get_value)
        BIND(string_length)
        BIND(string_chars)
#undef BIND
        if (!api.thread_current()) { publish("Unity thread unavailable"); return false; }
        P domain = api.domain_get();
        if (!domain) { publish("Unity domain unavailable"); return false; }
        size_t count = 0;
        P* all = api.domain_get_assemblies(domain,&count);
        for (size_t i = 0; all && i < count; ++i) {
            P image = api.assembly_get_image(all[i]);
            const char* name = image ? api.image_get_name(image) : nullptr;
            if (!name) continue;
            if (!strcmp(name,"Assembly-CSharp.dll")) {
                P manager = api.class_from_name(image,"","GameManager");
                P field = manager ? api.class_get_field_from_name(manager,"m_ActiveScene") : nullptr;
                if (field && (api.field_get_flags(field)&0x10) && api.type_get_type(api.field_get_type(field)) == 14)
                    api.scene = field;
            }
            if (!strcmp(name,"UnityEngine.CoreModule.dll")) {
                P camera = api.class_from_name(image,"UnityEngine","Camera");
                P shader = api.class_from_name(image,"UnityEngine","Shader");
                if (camera && api.class_get_method_from_name(camera,"Render",0)) caps |= CameraRender;
                if (camera && api.class_get_method_from_name(camera,"set_targetTexture",1)) caps |= RenderTarget;
                if (shader && api.class_get_method_from_name(shader,"Find",1)) caps |= ShaderFind;
            }
        }
        if (lookup("_il2cpp_runtime_invoke") && lookup("_il2cpp_thread_attach") &&
            lookup("_il2cpp_class_get_methods")) caps |= Interop;
        MLR_LOGI("WinterMods","Scene field %s, capabilities %u",api.scene ? "found":"missing",caps);
        return true;
    }
};

// This opt-in test runs in the host. The plugin ABI stays read-only.
inline bool cameraTrial(Snapshot& snapshot, const std::string& scene, int64_t time) {
    static camera_test::Trial<camera_test::Camera> trial;
    static camera_test::Camera rig;
    static bool bound = false;
    if (!snapshot.api.scene) {
        publish("Camera test: scene unavailable");
        return false;
    }
    bool outside = scene == "LakeRegion";
    gfx::metal::MetalPerfStats stats{};
    gfx::metal::get_perf_stats(stats);
    bool focused = pause_save::foreground && !stats.surface_lost;
    if (outside && focused && !bound)
        bound = rig.bind(*pause_save::symbols);
    publish(trial.tick(rig,{time,stats.total_frames,stats.total_draws,stats.gpu_queue_busy_ns},outside,focused));
    return trial.phase != decltype(trial)::Finished;
}

inline void tick() {
    auto mask = requested.load(std::memory_order_relaxed);
    if (!mask || !pause_save::symbols || !pthread_equal(pthread_self(),pause_save::mainThread)) return;
    static int64_t next = 0;
    static Snapshot snapshot;
    static cabins::Session cabin;
    static winter_mods::Loader loader;
    static bool initialized = false, inside = false;
    auto time = pause_save::now();
    if (inside || time < next) return;
    inside = true;
    struct Exit { ~Exit() { inside = false; } } exit;
    next = time + ((mask & 8u) ? (cabin.stage==cabins::Session::Inside ? 67 : 125) : (mask & 4u) ? 500 : 1500);
    if (!initialized) {
        if (!snapshot.init(*pause_save::symbols)) { requested = 0; return; }
        initialized = true;
        MLR_LOGI("WinterMods","Enabled mask %u",mask);
    }
    if (!snapshot.api.thread_current()) return;
    std::string scene;
    if ((mask & 13u) && snapshot.api.scene) {
        for (auto ch : snapshot.api.activeScene()) scene += ch >= 32 && ch < 127 ? char(ch) : '?';
    }
    auto result = loader.tick(mask,{1,scene.c_str(),snapshot.caps});
    if ((mask & 1) && !snapshot.api.scene) {
        result += "\nScene name unavailable";
        mask &= ~1u;
    }
    publish(result);
    if ((mask & 4u) && !cameraTrial(snapshot,scene,time)) mask &= ~4u;
    if (mask & 8u) {
        if (!snapshot.api.scene) { publish("Seamless Interiors: scene unavailable"); mask &= ~8u; }
        else {
            publish(cabin.step(time,scene=="LakeRegion",pause_save::foreground,*pause_save::symbols));
            if (cabin.stage==cabins::Session::Finished) mask &= ~8u;
        }
    }
    // The metadata probe runs only once.
    requested = mask & ~2u;
}
}
