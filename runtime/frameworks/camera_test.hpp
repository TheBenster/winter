#pragma once
#include "pause_save.hpp"
#include <initializer_list>

// Winter Experimental: measure a second outdoor view without loading a room or changing
// the player's camera. Inspired by karsontr13's Seamless Interiors (WindowPortals.cs).
namespace machlator::frameworks::camera_test {

struct Sample {
    int64_t ms;
    uint64_t frames, draws, busyNs;
};
struct Rate {
    double fps{}, drawsPerFrame{}, busyMsPerFrame{};
    bool measure(Sample start, Sample end) {
        if (end.ms <= start.ms || end.frames <= start.frames || end.draws < start.draws ||
            end.busyNs < start.busyNs) return false;
        double frames = double(end.frames - start.frames);
        fps = 1000.0 * frames / double(end.ms - start.ms);
        drawsPerFrame = double(end.draws - start.draws) / frames;
        busyMsPerFrame = double(end.busyNs - start.busyNs) / (1e6 * frames);
        return true;
    }
};

// Metadata lasts for this game process. Only GC handles may refer to managed objects
// between samples. Never attach a Camera component to the player's own GameObject.
struct Camera {
    using P = void*;
    using Handle = uintptr_t;
    pause_save::Api api;
    P (*object_new)(P){};
    P (*string_new)(const char*){};
    Handle (*gchandle_new)(P,bool){};
    P (*gchandle_get_target)(Handle){};
    void (*gchandle_free)(Handle){};
    Handle source{}, root{}, camera{}, texture{};
    P go{}, rt{}, cameraType{};
    P mainCamera{}, timeScale{}, alive{}, destroy{}, goCtor{}, setActive{}, add{}, transform{},
      setParent{}, copy{}, setDepth{}, setTarget{}, target{}, enable{}, active{}, rtCtor{},
      create{}, created{}, release{}, updates{}, resetView{}, resetProjection{}, resetCulling{};
    bool named{}, withFormat{};
    const char* failure = nullptr;

    // Match complete signatures, including overloads that differ only by an enum.
    P method(P owner, const char* name, bool isStatic, P result, std::initializer_list<P> args = {}) {
        if (!owner || !result) return nullptr;
        P it = nullptr;
        while (P m = api.class_get_methods(owner,&it)) {
            uint32_t flags = 0;
            if (strcmp(api.method_get_name(m),name) || api.method_is_generic(m) ||
                bool(api.method_get_flags(m,&flags) & 0x10) != isStatic ||
                api.method_get_param_count(m) != args.size() ||
                api.class_from_type(api.method_get_return_type(m)) != result) continue;
            unsigned i = 0;
            bool ok = true;
            for (P arg : args) {
                P type = api.method_get_param(m,i++);
                if (!arg || !type || api.class_from_type(type) != arg) { ok = false; break; }
            }
            if (ok) return m;
        }
        return nullptr;
    }

    bool bind(loader::SymbolResolver& symbols) {
        if (!api.load(symbols)) return fail("IL2CPP exports");
#define RESOLVE(name) name = reinterpret_cast<decltype(name)>(symbols.resolve("", "_il2cpp_" #name, true)); if (!name) return fail(#name)
        RESOLVE(object_new);
        RESOLVE(string_new);
        RESOLVE(gchandle_new);
        RESOLVE(gchandle_get_target);
        RESOLVE(gchandle_free);
#undef RESOLVE
        P domain = api.domain_get();
        if (!domain) return fail("Unity domain");
        size_t n = 0;
        P* all = api.domain_get_assemblies(domain,&n);
        P core = nullptr, sys = nullptr, manager = nullptr;
        for (size_t i = 0; all && i < n; ++i) {
            P image = api.assembly_get_image(all[i]);
            const char* name = image ? api.image_get_name(image) : nullptr;
            if (!name) continue;
            if (!strcmp(name,"UnityEngine.CoreModule.dll")) core = image;
            if (!strcmp(name,"mscorlib.dll")) sys = image;
            if (!strcmp(name,"Assembly-CSharp.dll")) manager = api.class_from_name(image,"","GameManager");
        }
        if (!core || !sys || !manager) return fail("Unity assemblies");
        auto unity = [&](const char* name) { return api.class_from_name(core,"UnityEngine",name); };
        auto systemClass = [&](const char* name) { return api.class_from_name(sys,"System",name); };
        P obj = unity("Object"), component = unity("Component"), tr = unity("Transform"),
          cam = unity("Camera"), behaviour = unity("Behaviour"), none = systemClass("Void"),
          flag = systemClass("Boolean"), integer = systemClass("Int32"), real = systemClass("Single");
        go = unity("GameObject");
        rt = unity("RenderTexture");
        if (!cam || !(cameraType = api.class_get_type(cam))) return fail("Camera type");
#define NEED(slot,owner,name,...) if (!(slot = method(owner,name,__VA_ARGS__))) return fail(name)
        NEED(mainCamera,manager,"GetMainCamera",true,cam);
        NEED(timeScale,unity("Time"),"get_timeScale",true,real);
        NEED(alive,obj,"op_Implicit",true,flag,{obj});
        NEED(destroy,obj,"Destroy",true,none,{obj});
        goCtor = method(go,".ctor",false,none,{systemClass("String")});
        named = goCtor != nullptr;
        if (!goCtor) goCtor = method(go,".ctor",false,none);
        if (!goCtor) return fail("GameObject constructor");
        NEED(setActive,go,"SetActive",false,none,{flag});
        NEED(add,go,"AddComponent",false,component,{systemClass("Type")});
        NEED(transform,component,"get_transform",false,tr);
        NEED(setParent,tr,"SetParent",false,none,{tr,flag});
        NEED(copy,cam,"CopyFrom",false,none,{cam});
        NEED(setDepth,cam,"set_depth",false,none,{real});
        NEED(setTarget,cam,"set_targetTexture",false,none,{rt});
        NEED(target,cam,"get_targetTexture",false,rt);
        NEED(enable,behaviour,"set_enabled",false,none,{flag});
        NEED(active,behaviour,"get_isActiveAndEnabled",false,flag);
        rtCtor = method(rt,".ctor",false,none,{integer,integer,integer,unity("RenderTextureFormat")});
        withFormat = rtCtor != nullptr;
        if (!rtCtor) rtCtor = method(rt,".ctor",false,none,{integer,integer,integer});
        if (!rtCtor) return fail("RenderTexture constructor");
        NEED(create,rt,"Create",false,flag);
        NEED(created,rt,"IsCreated",false,flag);
        NEED(release,rt,"Release",false,none);
#undef NEED
        updates = method(unity("Texture"),"get_updateCount",false,systemClass("UInt32"));
        resetView = method(cam,"ResetWorldToCameraMatrix",false,none);
        resetProjection = method(cam,"ResetProjectionMatrix",false,none);
        resetCulling = method(cam,"ResetCullingMatrix",false,none);
        return true;
    }

    bool fail(const char* what) {
        if (!failure) failure = what;
        return false;
    }
    P call(P m, P self = nullptr, std::initializer_list<P> args = {}) {
        if (failure || !m) return nullptr;
        P error = nullptr;
        P values[5]{};
        if (args.size() > 5) { fail("arguments"); return nullptr; }
        unsigned i = 0;
        for (P p : args) values[i++] = p;
        P result = api.runtime_invoke(m,self,args.size() ? values : nullptr,&error);
        if (error) { fail(api.method_get_name(m)); return nullptr; }
        return result;
    }
    template<class T> T value(P m, P self = nullptr, std::initializer_list<P> args = {}) {
        P box = call(m,self,args);
        P data = box ? api.object_unbox(box) : nullptr;
        if (!data) { fail("missing result"); return {}; }
        T v{};
        memcpy(&v,data,sizeof(T));
        return v;
    }
    bool valid(P p) { return p && value<uint8_t>(alive,nullptr,{p}); }
    bool hold(Handle& h, P p) {
        return (p && (h = gchandle_new(p,false))) || fail("GC handle");
    }
    P get(Handle h) { return h ? gchandle_get_target(h) : nullptr; }
    bool ready() {
        if (!(value<float>(timeScale) > 0.0f)) return false;
        P main = call(mainCamera);
        if (!valid(main)) return false;
        if (!source) return hold(source,main);
        return main == get(source) || fail("player camera changed");
    }

    bool start(bool manual = false) {
        P main = get(source);
        if (!valid(main)) return fail("no player camera");
        P name = named ? string_new(manual ? "WinterWindow" : "WinterCameraTest") : nullptr;
        if (named && !name) return fail("camera name");
        P owner = object_new(go);
        if (!hold(root,owner)) return false;
        if (named) call(goCtor,owner,{name}); else call(goCtor,owner);
        uint8_t off = 0, on = 1;
        call(setActive,owner,{&off});
        if (failure) return false;
        P type = api.type_get_object(cameraType);
        if (!type) return fail("reflection type");
        P extra = call(add,owner,{type});
        if (!hold(camera,extra)) return false;
        P child = call(transform,extra), parent = call(transform,main);
        if (!child || !parent) return fail("camera transforms");
        // The new transform starts at local identity. Unity follows the player and
        // schedules the render on every frame, independently of Winter's slow poll.
        if (!manual) call(setParent,child,{parent,&off});
        call(copy,extra,{main});
        call(resetView,extra);
        call(resetProjection,extra);
        call(resetCulling,extra);
        float depth = -50.0f;
        call(setDepth,extra,{&depth});
        if (failure) return false;
        P buffer = object_new(rt);
        if (!hold(texture,buffer)) return false;
        int width = manual ? 480 : 640, height = manual ? 270 : 360, bits = 24, format = 2; // Unity RenderTextureFormat.ARGBHalf
        if (withFormat) call(rtCtor,buffer,{&width,&height,&bits,&format});
        else call(rtCtor,buffer,{&width,&height,&bits});
        if (!value<uint8_t>(create,buffer)) return fail("texture creation");
        call(setTarget,extra,{buffer});
        if (call(target,extra) != buffer) return fail("render target");
        call(enable,extra,{manual ? &off : &on});
        call(setActive,owner,{&on});
        return manual ? !failure : healthy();
    }
    bool healthy() {
        P cam = get(camera), buffer = get(texture);
        return (valid(cam) && valid(buffer) && value<uint8_t>(active,cam) &&
                call(target,cam) == buffer && value<uint8_t>(created,buffer)) || fail("camera inactive");
    }
    uint32_t updateCount() { return updates ? value<uint32_t>(updates,get(texture)) : 0; }

    void stop() {
        // Even after a managed exception, try each cleanup independently. A scene
        // unload can have destroyed the Unity objects while their wrappers still exist.
        const char* first = failure;
        auto reset = [&] {
            if (failure && !first) first = failure;
            failure = nullptr;
        };
        uint8_t off = 0;
        P cam = get(camera), owner = get(root), buffer = get(texture);
        reset();
        if (valid(cam)) call(enable,cam,{&off});
        reset();
        if (valid(owner)) call(setActive,owner,{&off});
        reset();
        if (valid(cam)) call(setTarget,cam,{nullptr});
        reset();
        if (valid(owner)) call(destroy,nullptr,{owner});
        reset();
        if (valid(buffer)) call(release,buffer);
        reset();
        if (valid(buffer)) call(destroy,nullptr,{buffer});
        reset();
        failure = first;
        for (auto* h : {&camera,&root,&texture,&source}) {
            if (*h) gchandle_free(*h);
            *h = 0;
        }
    }
};

// One trial per opt-in. Keep a warm-up gap on both sides of camera creation so
// neither a transition nor shader creation is deliberately timed as steady play.
template<class Rig>
struct Trial {
    enum Phase { Waiting, Settle, Baseline, Warmup, Extra, Finished };
    Phase phase = Waiting;
    Sample since{};
    int64_t last = 0;
    Rate normal{}, extra{};
    uint32_t before{};
    bool announced = false;

    std::string finish(Rig& rig, const char* message) {
        phase = Finished;
        rig.stop();
        if (rig.failure) return std::string("Camera test stopped: ") + rig.failure;
        return message;
    }
    std::string tick(Rig& rig, Sample sample, bool outside, bool focused) {
        if (phase == Finished) return {};
        if (rig.failure) return finish(rig,"Camera test unavailable");
        if (phase == Waiting && (!outside || !focused)) {
            if (announced || !focused) return {};
            announced = true;
            return "Camera test: waiting for Mystery Lake outdoors";
        }
        if (!outside || !focused || (last && sample.ms - last > 4000))
            return finish(rig,"Camera test stopped: scene or focus changed");
        if (!rig.ready()) {
            if (rig.failure || phase != Waiting) return finish(rig,"Camera test stopped: paused or loading");
            last = 0;
            if (!announced) {
                announced = true;
                return "Camera test: waiting for the player camera";
            }
            return {};
        }
        last = sample.ms;
        int64_t elapsed = sample.ms - since.ms;
        if (phase == Waiting) {
            phase = Settle;
            since = sample;
            return "Camera test: face the lake and hold still";
        }
        if (phase == Settle && elapsed >= 10000) {
            phase = Baseline;
            since = sample;
            return "Camera test 1/2: normal view (15 s)";
        }
        if (phase == Baseline && elapsed >= 15000) {
            if (!normal.measure(since,sample)) return finish(rig,"Camera test: no baseline frames");
            if (!rig.start()) return finish(rig,"Camera test: setup failed");
            phase = Warmup;
            since = sample;
            return "Camera test: warming up 640x360 view";
        }
        if (phase >= Warmup && !rig.healthy()) return finish(rig,"Camera test stopped: lost camera");
        if (phase == Warmup && elapsed >= 5000) {
            phase = Extra;
            since = sample;
            before = rig.updateCount();
            if (rig.failure) return finish(rig,"Camera test: texture unavailable");
            return "Camera test 2/2: second view (15 s)";
        }
        if (phase != Extra || elapsed < 15000) return {};
        if (!extra.measure(since,sample)) return finish(rig,"Camera test: no second view frames");
        uint32_t delta = rig.updateCount() - before;
        bool counted = rig.updates && delta > 0;
        MLR_LOGI("WinterMods","Camera test LakeRegion 640x360 %s | normal/extra: %.1f/%.1f FPS, "
            "%.1f/%.1f draws/frame, %.2f/%.2f GPU queue ms/frame | texture updates %s%u",
            rig.withFormat ? "ARGBHalf" : "default",normal.fps,extra.fps,normal.drawsPerFrame,
            extra.drawsPerFrame,normal.busyMsPerFrame,extra.busyMsPerFrame,
            rig.updates ? "" : "unavailable ",delta);
        char result[160]{};
        snprintf(result,sizeof(result),"Camera test: %.1f to %.1f FPS\n%.0f to %.0f draws/frame%s",
                 normal.fps,extra.fps,normal.drawsPerFrame,extra.drawsPerFrame,
                 counted ? "" : " (texture unverified)");
        return finish(rig,result);
    }
};
} // namespace machlator::frameworks::camera_test
