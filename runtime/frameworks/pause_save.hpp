#pragma once

#include "../core/logger.hpp"
#include "../loader/symbol_resolver.hpp"
#include <atomic>
#include <chrono>
#include <cstring>
#include <string>

namespace machlator::frameworks::pause_save {

// Resolve by metadata only. No offsets, game files or managed object pointers persist across ticks.
struct Api {
    using P = void*;
#define WINTER_API(X) \
    X(P, thread_current, ()) \
    X(P, domain_get, ()) \
    X(P*, domain_get_assemblies, (P, size_t*)) \
    X(P, assembly_get_image, (P)) \
    X(const char*, image_get_name, (P)) \
    X(P, class_from_name, (P,const char*,const char*)) \
    X(P, class_get_method_from_name, (P,const char*,int)) \
    X(P, class_get_methods, (P,P*)) \
    X(P, class_get_field_from_name, (P,const char*)) \
    X(int, field_get_flags, (P)) \
    X(P, field_get_type, (P)) \
    X(void, field_static_get_value, (P,P)) \
    X(P, class_get_type, (P)) \
    X(P, type_get_object, (P)) \
    X(int, type_get_type, (P)) \
    X(const char*, method_get_name, (P)) \
    X(uint32_t, method_get_flags, (P,uint32_t*)) \
    X(bool, method_is_generic, (P)) \
    X(uint32_t, method_get_param_count, (P)) \
    X(P, method_get_param, (P,uint32_t)) \
    X(P, method_get_return_type, (P)) \
    X(P, class_from_type, (P)) \
    X(P, runtime_invoke, (P,P,P*,P*)) \
    X(P, object_unbox, (P)) \
    X(int32_t, string_length, (P)) \
    X(const char16_t*, string_chars, (P))
#define DECLARE(ret,name,args) ret (*name) args = nullptr;
    WINTER_API(DECLARE)
#undef DECLARE
    bool load(loader::SymbolResolver& resolver) {
#define LOAD(ret,name,args) \
        name = reinterpret_cast<decltype(name)>(resolver.resolve("", "_il2cpp_" #name, true)); \
        if (!name) return missing(#name);
        WINTER_API(LOAD)
#undef LOAD
#undef WINTER_API
        return true;
    }

    static bool missing(const char* name) {
        MLR_LOGW("WinterSave", "Manual save unavailable: %s", name);
        return false;
    }

    P save{}, scene{}, enabled{}, done{}, find{}, panelType{};
    bool matches(P m, bool isStatic, int result) {
        uint32_t impl = 0;
        return m && !method_is_generic(m) && bool(method_get_flags(m,&impl) & 0x10) == isStatic &&
               type_get_type(method_get_return_type(m)) == result;
    }
    bool bind() {
        P domain = domain_get();
        if (!domain) return missing("domain");
        size_t count = 0;
        P* all = domain_get_assemblies(domain,&count);
        P manager = nullptr, panel = nullptr, object = nullptr, type = nullptr;
        for (size_t i = 0; all && i < count; ++i) {
            P image = assembly_get_image(all[i]);
            if (!image) continue;
            const char* name = image_get_name(image);
            if (!name) continue;
            if (!strcmp(name,"Assembly-CSharp.dll")) {
                manager = class_from_name(image,"","GameManager");
                panel = class_from_name(image,"","Panel_PauseMenu");
            } else if (!strcmp(name,"UnityEngine.CoreModule.dll")) {
                object = class_from_name(image,"UnityEngine","Object");
            } else if (!strcmp(name,"mscorlib.dll")) {
                type = class_from_name(image,"System","Type");
            }
        }
        if (!manager || !panel || !object || !type) return missing("game or Unity classes");
        // IL2CPP_TYPE_VOID = 1, BOOLEAN = 2, STRING = 14, CLASS = 18.
        scene = class_get_field_from_name(manager,"m_ActiveScene");
        if (!scene || !(field_get_flags(scene) & 0x10) || type_get_type(field_get_type(scene)) != 14)
            return missing("static string m_ActiveScene");
        save = class_get_method_from_name(manager,"SaveGameAndDisplayHUDMessage",0);
        if (!matches(save,true,1)) return missing("SaveGameAndDisplayHUDMessage()");
        enabled = class_get_method_from_name(panel,"IsEnabled",0);
        done = class_get_method_from_name(panel,"OnDone",0);
        if (!matches(enabled,false,2) || !matches(done,false,1)) return missing("pause panel methods");
        panelType = class_get_type(panel);
        P iter = nullptr;
        while (P m = class_get_methods(object,&iter)) {
            if (!strcmp(method_get_name(m),"FindObjectOfType") && matches(m,true,18) &&
                method_get_param_count(m) == 1 && class_from_type(method_get_param(m,0)) == type &&
                class_from_type(method_get_return_type(m)) == object) {
                find = m;
                break;
            }
        }
        return (find && panelType) || missing("FindObjectOfType(Type)");
    }

    std::u16string activeScene() {
        P str = nullptr;
        field_static_get_value(scene,&str);
        int n = str ? string_length(str) : 0;
        if (n <= 0 || n > 256) return {};
        std::u16string s(string_chars(str),n);
        if (s == u"MainMenu" || s == u"Boot" || s == u"Empty") return {};
        return s;
    }
    P paused(P& error) {
        P arg = type_get_object(panelType);
        if (!arg) return nullptr;
        P panel = runtime_invoke(find,nullptr,&arg,&error);
        if (!panel || error) return nullptr;
        P result = runtime_invoke(enabled,panel,nullptr,&error);
        if (!result || error) return nullptr;
        auto* flag = static_cast<uint8_t*>(object_unbox(result));
        return flag && *flag ? panel : nullptr;
    }
};

using Clock = std::chrono::steady_clock;
inline int64_t now() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now().time_since_epoch()).count();
}
enum State { Idle, Ready, Requested, Unavailable, Failed, Dispatched, Busy };
inline std::atomic<int> state{Idle};
inline std::atomic<int64_t> until{0}, deadline{0};
inline std::atomic<bool> foreground{false};
inline loader::SymbolResolver* symbols = nullptr;
inline pthread_t mainThread{};
inline Api api;

inline void probe() {
    if (foreground && state == Idle) until = now() + 3000;
}
inline void focus(bool active) {
    foreground = active;
    if (!active) {
        until = 0;
        int current = state;
        while ((current == Requested || current == Ready) && !state.compare_exchange_weak(current,Idle)) {}
    }
}
inline bool request() {
    int expected = Ready;
    deadline = now() + 1500;
    return foreground && state.compare_exchange_strong(expected,Requested);
}

inline void process(int current, std::u16string& presented) {
    auto scene = api.activeScene();
    void* error = nullptr;
    auto panel = scene.empty() ? nullptr : api.paused(error);
    if (error) { Api::missing("pause query exception"); state = Unavailable; return; }
    if (current != Requested) {
        if (foreground && panel && current == Idle) {
            presented = scene;
            state.compare_exchange_strong(current,Ready);
        } else if (current == Ready && (!foreground || !panel || scene != presented)) {
            state.compare_exchange_strong(current,Idle);
        }
        return;
    }
    if (!state.compare_exchange_strong(current,Busy)) return;
    until = 0;
    if (!foreground || !panel || scene != presented || now() > deadline) { state = Failed; return; }
    api.runtime_invoke(api.done,panel,nullptr,&error);
    if (!error && foreground && api.activeScene() == scene)
        api.runtime_invoke(api.save,nullptr,nullptr,&error);
    else { state = Failed; return; }
    state = error ? Failed : Dispatched;
    MLR_LOGI("WinterSave","Save invocation returned, exception=%d", int(error != nullptr));
}

// Only called by the game's AppKit event pump. Never invoke managed code on Android's UI thread.
inline void tick() {
    static bool bound = false, inside = false;
    static int64_t next = 0;
    static std::u16string presented;
    if (!foreground || !symbols || !pthread_equal(pthread_self(),mainThread) || inside) return;
    int current = state;
    if (current != Requested && current != Ready && (current != Idle || !until)) return;
    const auto time = now();
    if (current == Idle && time > until) { until = 0; return; }
    if (current != Requested && time < next) return;
    next = time + 400;
    inside = true;
    struct Exit { ~Exit() { inside = false; } } exit;
    if (!bound) {
        if (!api.load(*symbols) || !api.thread_current() || !api.bind()) {
            state = Unavailable;
            return;
        }
        bound = true;
        MLR_LOGI("WinterSave","Pause and save methods found");
    }
    if (!api.thread_current()) { state = Unavailable; return; }
    process(current,presented);
}
} // namespace machlator::frameworks::pause_save
