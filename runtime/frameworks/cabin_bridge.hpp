#pragma once
#include "camera_test.hpp"
#include "cabin_geometry.hpp"
#include <string_view>
#include <vector>

// Game-thread adapter for Unity 2021+ IL2CPP. No addresses, generated bindings,
// or managed array layout assumptions. Value-type receivers are unboxed.
namespace machlator::frameworks::cabins {
struct Bridge : camera_test::Camera {
    using U8 = uint8_t;
    using Str = std::string_view;
    P core{}, sys{}, game{}, physics{}, addressables{};
    P player{}, manager{}, teleport{}, pos{}, rotation{}, place{}, goTransform{}, getName{},
      getComponent{}, children{}, arrayItem{}, getScene{}, loaded{}, roots{}, loadScene{},
      stateDone{}, stateStatus{}, sceneResult{}, resultScene{}, getMaps{}, putMaps{}, getProbes{}, putProbes{}, synchronize{},
      raycast{}, layerRay{}, groundRay{}, rendererType{}, bounds{}, material{}, rendererEnabled{}, objectOf{},
      indoorType{}, indoorEnter{}, indoorExit{}, colliderType{}, playerObject{};
    const char* (*class_name)(P){};
    uintptr_t (*array_length)(P){};
    bool loadWithRelease = false;
    U8 on=1, off=0;

    P unity(const char* n) { return api.class_from_name(core,"UnityEngine",n); }
    P systemType(const char* n) { return api.class_from_name(sys,"System",n); }
    P sceneClass(const char* n) { return api.class_from_name(core,"UnityEngine.SceneManagement",n); }
    P physicsClass(const char* n) { return physics ? api.class_from_name(physics,"UnityEngine",n) : nullptr; }
    P gameClass(const char* n) { return api.class_from_name(game,"",n); }
    P typeObject(P klass) { return klass ? api.type_get_object(api.class_get_type(klass)) : nullptr; }

    P arrayMethod(P owner,const char* name,bool isStatic,std::initializer_list<P> args = {}) {
        if (!owner) return nullptr;
        P it=nullptr;
        while (P m=api.class_get_methods(owner,&it)) {
            if (strcmp(api.method_get_name(m),name) || !api.matches(m,isStatic,29)) continue; // SZARRAY
            P candidate=method(owner,name,isStatic,api.class_from_type(api.method_get_return_type(m)),args);
            if (candidate) return candidate;
        }
        return nullptr;
    }
    bool findLoad() {
        P a = addressables ? api.class_from_name(addressables,"UnityEngine.AddressableAssets","Addressables") : nullptr;
        if (!a) return fail("Addressables");
        P iter=nullptr;
        while (P m = api.class_get_methods(a,&iter)) {
            if (strcmp(api.method_get_name(m),"LoadSceneAsync") || !api.matches(m,true,21)) continue;
            auto count=api.method_get_param_count(m);
            if (count!=4 && count!=5) continue;
            auto arg=[&](int i){return api.class_from_type(api.method_get_param(m,i));};
            if (arg(0)!=systemType("Object") || arg(1)!=sceneClass("LoadSceneMode") ||
                arg(count-2)!=systemType("Boolean") || arg(count-1)!=systemType("Int32")) continue;
            if (count==5 && (!arg(2) || strcmp(class_name(arg(2)),"SceneReleaseMode"))) continue;
            P op=api.class_from_type(api.method_get_return_type(m));
            if (!op || strcmp(class_name(op),"AsyncOperationHandle`1")) continue;
            loadScene=m;
            loadWithRelease=count==5;
            stateDone=method(op,"get_IsDone",false,systemType("Boolean"));
            sceneResult=api.class_get_method_from_name(op,"get_Result",0);
            resultScene=nullptr;
            if (sceneResult && api.matches(sceneResult,false,17) && !api.method_get_param_count(sceneResult)) {
                P instance=api.class_from_type(api.method_get_return_type(sceneResult));
                resultScene=method(instance,"get_Scene",false,sceneClass("Scene"));
            }
            stateStatus=nullptr;
            P status=api.class_get_method_from_name(op,"get_Status",0);
            if (status && api.matches(status,false,17) && !api.method_get_param_count(status)) stateStatus=status;
            if (!loadWithRelease) break;
        }
        return loadScene || fail("Addressables.LoadSceneAsync(object, additive)");
    }
    bool resolve(loader::SymbolResolver& symbols) {
        if (!bind(symbols)) return false;
        size_t count=0;
        P* all=api.domain_get_assemblies(api.domain_get(),&count);
        for (size_t i=0; all && i<count; ++i) {
            P img=api.assembly_get_image(all[i]);
            const char* s=img ? api.image_get_name(img) : nullptr;
            if (!s) continue;
            Str n=s;
            if (n=="UnityEngine.CoreModule.dll") core=img;
            if (n=="mscorlib.dll") sys=img;
            if (n=="Assembly-CSharp.dll") game=img;
            if (n=="UnityEngine.PhysicsModule.dll") physics=img;
            if (n=="Unity.Addressables.dll") addressables=img;
        }
        if (!core || !sys || !game) return fail("game assemblies");
        P tr=unity("Transform"), v=unity("Vector3"), q=unity("Quaternion"), none=systemType("Void"),
          gm=gameClass("GameManager"), pm=gameClass("PlayerManager"), phys=physicsClass("Physics"),
          flag=systemType("Boolean"), real=systemType("Single");
#define REQUIRED(slot,owner,name,...) if (!(slot=method(owner,name,__VA_ARGS__))) return fail(name)
        REQUIRED(player,gm,"GetPlayerTransform",true,tr);
        REQUIRED(manager,gm,"GetPlayerManagerComponent",true,pm);
        REQUIRED(teleport,pm,"TeleportPlayer",false,none,{v,q});
        REQUIRED(pos,tr,"get_position",false,v);
        REQUIRED(rotation,tr,"get_rotation",false,q);
        synchronize=method(phys,"SyncTransforms",true,none);
        raycast=method(phys,"Raycast",true,flag,{v,v,real});
        layerRay=method(phys,"Raycast",true,flag,{v,v,real,systemType("Int32")});
        groundRay=method(phys,"Raycast",true,flag,{v,v,real,systemType("Int32"),physicsClass("QueryTriggerInteraction")});
        MLR_LOGI("WinterMods","SI: outdoor travel, Physics.Raycast arity %d",groundRay?5:layerRay?4:raycast?3:0);
        return true;
    }

    // A stripped room loader should not prevent outdoor travel or the trip back.
    bool resolveRoom(loader::SymbolResolver& symbols) {
#define EXPORT(slot,name) slot=reinterpret_cast<decltype(slot)>(symbols.resolve("","_il2cpp_" #name,true)); if (!slot) return fail(#name)
        EXPORT(class_name,class_get_name);
        EXPORT(array_length,array_length);
#undef EXPORT
        P tr=unity("Transform"), v=unity("Vector3"), q=unity("Quaternion"), none=systemType("Void"),
          gm=gameClass("GameManager"), sm=sceneClass("SceneManager"), scene=sceneClass("Scene"),
          str=systemType("String"), flag=systemType("Boolean"), type=systemType("Type"), lm=unity("LightmapSettings");
        REQUIRED(place,tr,"SetPositionAndRotation",false,none,{v,q});
        REQUIRED(goTransform,go,"get_transform",false,tr);
        REQUIRED(getName,unity("Object"),"get_name",false,str);
        getScene=method(sm,"GetSceneByName",true,scene,{str});
        REQUIRED(loaded,scene,"get_isLoaded",false,flag);
        REQUIRED(arrayItem,systemType("Array"),"GetValue",false,systemType("Object"),{systemType("Int32")});
        roots=arrayMethod(scene,"GetRootGameObjects",false);
        if (!roots) return fail("Scene.GetRootGameObjects");
        if (!findLoad()) return false;
        if (!getScene && !(resultScene && stateDone)) return fail("scene lookup");
        getMaps=arrayMethod(lm,"get_lightmaps",true);
        if (getMaps) putMaps=method(lm,"set_lightmaps",true,none,{api.class_from_type(api.method_get_return_type(getMaps))});
        getProbes=method(lm,"get_lightProbes",true,unity("LightProbes"));
        putProbes=method(lm,"set_lightProbes",true,none,{unity("LightProbes")});
        getComponent=method(go,"GetComponent",false,unity("Component"),{type});
        children=arrayMethod(go,"GetComponentsInChildren",false,{type,flag});
        objectOf=method(unity("Component"),"get_gameObject",false,go);
        rendererType=unity("Renderer");
        bounds=method(rendererType,"get_bounds",false,unity("Bounds"));
        material=method(rendererType,"get_sharedMaterial",false,unity("Material"));
        rendererEnabled=method(rendererType,"set_enabled",false,none,{flag});
        indoorType=gameClass("IndoorSpaceTrigger");
        colliderType=physicsClass("Collider");
        indoorEnter=method(indoorType,"OnTriggerEnter",false,none,{colliderType});
        indoorExit=method(indoorType,"OnTriggerExit",false,none,{colliderType});
        playerObject=method(gm,"GetPlayerObject",true,go);
#undef REQUIRED
        MLR_LOGI("WinterMods","SI: additive load %d args, roots ready, lightmaps %d, raycast %d, renderers %d",
                 loadWithRelease?5:4,int(getMaps&&putMaps),int(groundRay||layerRay||raycast),int(children!=nullptr));
        return true;
    }
    void drop(Handle& h) { if (h) gchandle_free(h); h=0; }
    P element(P a,int index) { return call(arrayItem,a,{&index}); }
    std::string name(P obj) {
        P s=obj ? call(getName,obj) : nullptr;
        if (!s) return {};
        auto p=api.string_chars(s);
        auto n=std::min(200,api.string_length(s));
        return n>0 ? std::string(p,p+n) : std::string();
    }
    P make(const char* label) {
        P obj=object_new(go);
        if (!obj) { fail("GameObject"); return nullptr; }
        if (named) call(goCtor,obj,{string_new(label)}); else call(goCtor,obj);
        return failure ? nullptr : obj;
    }
    // Prefer the non-generic Unity lookup. The generic handle's accessors can
    // have metadata even when there is no usable AOT invoker for this instance.
    // Keep the boxed Scene alive until all layers have finished integrating.
    P loadedScene(P key,P completed=nullptr) {
        P box=nullptr;
        if (getScene) box=call(getScene,nullptr,{key});
        else if (completed && stateDone && resultScene) {
            P result=call(sceneResult,completed);
            P instance=result ? api.object_unbox(result) : nullptr;
            if (!instance) { fail("missing SceneInstance"); return nullptr; }
            box=call(resultScene,instance);
        }
        P s=box ? api.object_unbox(box) : nullptr;
        return s && value<U8>(loaded,s) ? box : nullptr;
    }
    bool move(Vec position,Rotation facing) {
        P pm=call(manager);
        if (!valid(pm)) return fail("player unavailable");
        call(teleport,pm,{&position,&facing});
        return !failure;
    }
    P startScene(P key) {
        int additive=1,priority=100,releaseMode=0;
        if (!loadWithRelease) return call(loadScene,nullptr,{key,&additive,&on,&priority});
        return call(loadScene,nullptr,{key,&additive,&releaseMode,&on,&priority});
    }
    // Restore outdoor lighting even if a later layer failed. Unity appends a
    // loaded scene's maps. Keep that suffix and put the outdoor prefix back.
    Handle maps{}, probes{};
    void captureLighting() {
        if (getMaps && putMaps) if (P p=call(getMaps)) hold(maps,p);
        if (getProbes && putProbes) if (P p=call(getProbes)) hold(probes,p);
    }
    void restoreLighting() {
        auto previous=failure;
        failure=nullptr;
        if (P old=get(maps)) {
            P current=call(getMaps);
            if (!current || array_length(current)<=array_length(old)) call(putMaps,nullptr,{old});
            else {
                P copyArray=method(systemType("Array"),"Copy",true,systemType("Void"),
                                   {systemType("Array"),systemType("Array"),systemType("Int32")});
                int n=int(array_length(old));
                if (copyArray) {
                    call(copyArray,nullptr,{old,current,&n});
                    call(putMaps,nullptr,{current});
                }
            }
        }
        if (P old=get(probes)) call(putProbes,nullptr,{old});
        drop(maps); drop(probes);
        if (previous) failure=previous;
    }
};
} // namespace machlator::frameworks::cabins
