#pragma once
#include "cabin_bridge.hpp"

namespace machlator::frameworks::cabins {
// One reusable pane and one manually rendered camera. Only the most central
// visible opening receives the live view. Never write to a shared game material.
struct Window : Bridge {
    P render{}, nearPlane{}, projection{}, occlusion{}, shaderFind{}, makeMaterial{},
      textureSetter{}, materialSetter{}, primitive{}, scale{}, colliderEnabled{}, visible{};
    Handle sheet{}, paint{};
    struct Glass { Pane pane; Handle renderer{}; };
    std::vector<Glass> glass;
    int showing=-1;
    bool available=false;
    int64_t nextFrame=0;

    bool prepare(const Bridge& b) {
        // Copy only the immutable bindings before the session owns any managed objects.
        static_cast<Bridge&>(*this)=b;
        P none=systemType("Void"), flag=systemType("Boolean"), cam=unity("Camera"), mat=unity("Material");
        render=method(cam,"Render",false,none);
        nearPlane=method(cam,"set_nearClipPlane",false,none,{systemType("Single")});
        projection=method(cam,"set_projectionMatrix",false,none,{unity("Matrix4x4")});
        occlusion=method(cam,"set_useOcclusionCulling",false,none,{flag});
        shaderFind=method(unity("Shader"),"Find",true,unity("Shader"),{systemType("String")});
        makeMaterial=method(mat,".ctor",false,none,{unity("Shader")});
        textureSetter=method(mat,"set_mainTexture",false,none,{unity("Texture")});
        materialSetter=method(rendererType,"set_sharedMaterial",false,none,{mat});
        primitive=method(go,"CreatePrimitive",true,go,{unity("PrimitiveType")});
        scale=method(unity("Transform"),"set_localScale",false,none,{unity("Vector3")});
        colliderEnabled=method(colliderType,"set_enabled",false,none,{flag});
        visible=method(rendererType,"get_enabled",false,flag);
        available=render && nearPlane && projection && shaderFind && makeMaterial && textureSetter &&
            materialSetter && getComponent && children && objectOf && bounds && material &&
            rendererEnabled && visible && colliderEnabled && primitive && scale;
        if (!available) MLR_LOGW("WinterMods","SI: window API unavailable (render %d, quad %d, material %d, renderer %d)",
            !!render,!!primitive,!!makeMaterial,!!children);
        return available;
    }

    void locate(const Cabin& cabin,P room) {
        if (!available) return;
        P all=call(children,room,{typeObject(rendererType),&on});
        if (!all) return;
        int n=int(array_length(all));
        for (int i=0; i<n && i<4000 && glass.size()<24 && !failure; ++i) {
            P r=element(all,i);
            if (!r || !value<U8>(visible,r)) continue;
            std::string obj=name(call(objectOf,r));
            std::string surface=name(call(material,r));
            bool pane=surface.starts_with("STR_WindowGlassMix") || surface.starts_with("GLB_GlassWindow");
            bool backing=obj.find("InteriorWindow")!=std::string::npos || obj.find("WindowCabin")!=std::string::npos ||
                         surface.starts_with("GLB_GlowExt");
            if (!pane && !backing) continue;
            Pane p=paneFor(cabin,value<Box>(bounds,r));
            if (!plausible(p)) continue;
            bool duplicate=false;
            for (auto& g : glass) {
                Vec d=p.center-g.pane.center;
                if (dot(d,d)<0.16f) {
                    if (pane) {
                        drop(g.renderer);
                        hold(g.renderer,r);
                        g.pane=p;
                    }
                    duplicate=true;
                    break;
                }
            }
            if (duplicate) continue;
            Handle h{};
            if (hold(h,r)) glass.push_back({p,h});
        }
        MLR_LOGI("WinterMods","SI: %zu windows in %d renderers",glass.size(),n);
    }

    bool build() {
        if (!ready() || !start(true)) return false;
        P shader=call(shaderFind,nullptr,{string_new("Unlit/Texture")});
        if (!valid(shader)) return fail("Unlit/Texture shader");
        P mat=object_new(unity("Material"));
        if (!hold(paint,mat)) return false;
        call(makeMaterial,mat,{shader});
        call(textureSetter,mat,{get(texture)});
        int quad=5; // PrimitiveType.Quad
        P obj=call(primitive,nullptr,{&quad});
        if (!hold(sheet,obj)) return false;
        call(setActive,obj,{&off});
        P collider=call(getComponent,obj,{typeObject(colliderType)});
        if (collider) call(colliderEnabled,collider,{&off});
        P mesh=call(getComponent,obj,{typeObject(rendererType)});
        if (!mesh) return fail("quad renderer");
        call(materialSetter,mesh,{mat});
        call(occlusion,get(camera),{&off});
        return !failure;
    }
    void hide() {
        if (showing<0) return;
        auto previous=failure;
        failure=nullptr;
        if (P obj=get(sheet); valid(obj)) call(setActive,obj,{&off});
        P r=get(glass[showing].renderer);
        if (valid(r)) call(rendererEnabled,r,{&on});
        showing=-1;
        if (previous) failure=previous;
    }
    void draw(int64_t now) {
        if (!available || failure || glass.empty() || now<nextFrame) return;
        nextFrame=now+67;
        P main=call(mainCamera);
        if (!valid(main)) { hide(); return; }
        P playerView=call(transform,main);
        if (!playerView) { hide(); return; }
        Vec eye=value<Vec>(pos,playerView), look=forward(value<Rotation>(rotation,playerView));
        int best=-1;
        float score=0.76f;
        for (size_t i=0; i<glass.size(); ++i) {
            auto& g=glass[i];
            Vec v=g.pane.center-eye;
            if (dot(v,g.pane.normal)<0.06f) continue;
            float s=dot(v,look)/std::sqrt(dot(v,v));
            if (s>score) { score=s; best=int(i); }
        }
        if (best!=showing) hide();
        if (best<0) return;
        const Pane& p=glass[best].pane;
        Matrix lens;
        float clip{};
        if (!project(p,eye,lens,clip)) { hide(); return; }
        if (!sheet && !build()) { fail("window creation"); return; }
        P obj=get(sheet), cam=get(camera), r=get(glass[best].renderer);
        if (!valid(obj) || !valid(cam) || !valid(r) || call(target,cam)!=get(texture)) {
            fail("window objects lost"); return;
        }
        Vec outside=eye-lift;
        Rotation facing=face(p.normal);
        P view=call(transform,cam), plane=call(goTransform,obj);
        if (!view || !plane) { fail("window transform"); return; }
        call(place,view,{&outside,&facing});
        call(nearPlane,cam,{&clip});
        call(projection,cam,{&lens});
        // Disabled camera: Render once here. It never runs in Unity's automatic pass.
        call(render,cam);
        if (failure || best==showing) return;
        Vec center=p.center-p.normal*0.04f;
        Vec size{p.width,p.height,1};
        call(place,plane,{&center,&facing});
        call(scale,plane,{&size});
        showing=best;
        call(rendererEnabled,r,{&off});
        call(setActive,obj,{&on});
        MLR_LOGI("WinterMods","SI: live pane %d, %.2f x %.2f metres",best,p.width,p.height);
    }
    void close() {
        hide();
        failure=nullptr;
        for (auto* handle : {&sheet,&paint}) {
            if (P p=get(*handle); valid(p)) call(destroy,nullptr,{p});
            drop(*handle);
            failure=nullptr;
        }
        stop();
        for (auto& g : glass) drop(g.renderer);
        glass.clear();
    }
};
} // namespace machlator::frameworks::cabins
