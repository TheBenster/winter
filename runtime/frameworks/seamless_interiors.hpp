#pragma once
#include "cabin_windows.hpp"
#include <iterator>

namespace machlator::frameworks::cabins {
// Only integers cross the UI boundary. Unity objects stay on the game thread.
// Include the door index in the request so a stale tap can't open a different room.
enum Action { Hidden=0, Leave=1, Loading=2, Travel=3, Return=4, Enter=10, CanReturn=256 };
inline std::atomic<int> prompt{Hidden}, tap{Hidden};
inline int action(int command) {
    int offered=prompt.load();
    int primary=offered & ~CanReturn;
    if ((command==Return && (offered & CanReturn)) ||
        (command==primary && (primary==Leave || primary==Travel || primary>=Enter))) {
        int empty=Hidden;
        tap.compare_exchange_strong(empty,command);
    }
    return offered;
}

struct Session : Bridge {
    Window window;
    enum Stage { Outside, BringingIn, Assembling, Landing, Inside, Finished };
    Stage stage=Outside;
    const Cabin* chosen=nullptr;
    Handle room{}, trigger{}, key{}, operation{};
    // Survival cabins can open without a DLC01 scene. Do not start a load
    // that could complete after the room has been moved above the region.
    static constexpr const char* layerSuffixes[]={"","_SANDBOX"};
    static constexpr int layerCount=std::size(layerSuffixes);
    Handle scenes[layerCount]{};
    int layer=0;
    int64_t deadline=0, next=0;
    bool readyRoom=false, announced=false, bound=false, enteredSpace=false;
    Vec returnPoint{};
    Rotation returnFacing{};
    // This bookmark is independent of the door's exterior return point. Keep
    // it across entry/exit, but never across a region change or a new launch.
    bool hasBookmark=false;
    Vec bookmark{}, arrival{};
    Rotation bookmarkFacing{};
    int64_t watchUntil=0;
    const char* roomFailure=nullptr;

    bool hit(Vec origin, Vec direction, float length) {
        int layers=-5; // Physics.DefaultRaycastLayers
        if (groundRay) {
            int ignoreTriggers=1; // QueryTriggerInteraction.Ignore
            return value<U8>(groundRay,nullptr,{&origin,&direction,&length,&layers,&ignoreTriggers});
        }
        if (layerRay) return value<U8>(layerRay,nullptr,{&origin,&direction,&length,&layers});
        return raycast && value<U8>(raycast,nullptr,{&origin,&direction,&length});
    }
    bool landingPoint(const Cabin& c, Vec& result) {
        // Try the approach first, then the mod's authored exterior spawn.
        // Boolean raycasts avoid assumptions about the layout of RaycastHit.
        Vec outward=forward(face(c.leave-c.origin));
        Vec down{0,-1,0}, up{0,1,0};
        call(synchronize);
        for (float distance : {1.6f,0.8f,0.f}) {
            Vec origin=c.leave+outward*distance+up*0.65f;
            float lo=0, hi=2.5f;
            if (!hit(origin,down,hi)) continue;
            for (int i=0;i<6;++i) {
                float mid=(lo+hi)*0.5f;
                if (hit(origin,down,mid)) hi=mid;
                else lo=mid;
            }
            Vec candidate=origin+down*lo+up*0.18f;
            if (nearDoor(candidate)!=&c || hit(candidate,up,1.8f)) continue;
            // Verify support on both sides of the player to avoid step edges.
            Vec side=right(outward)*0.24f;
            if (!hit(candidate+side,down,0.6f) || !hit(candidate-side,down,0.6f)) continue;
            result=candidate;
            return !failure;
        }
        return false;
    }
    std::string travel(Vec p,P tr,int64_t now) {
        const Cabin& dest=chosen ? *chosen : lakeCabinD;
        if (!groundRay && !layerRay && !raycast) return "Cabin travel unavailable: ground check missing";
        Vec landing;
        if (!landingPoint(dest,landing)) {
            MLR_LOGW("WinterMods","SI: travel cancelled at %s (%s)",dest.id,
                     failure ? failure : "no safe ground");
            failure=nullptr;
            return "No clear landing by the cabin. Try again after the lake loads.";
        }
        Rotation facing=value<Rotation>(rotation,tr);
        if (failure || !move(landing,face(dest.origin-landing))) {
            failure=nullptr;
            return "Cabin travel unavailable";
        }
        bookmark=p;
        bookmarkFacing=facing;
        hasBookmark=true;
        arrival=landing;
        watchUntil=now+3000;
        prompt=Hidden;
        MLR_LOGI("WinterMods","SI: travelled to %s exterior",dest.id);
        return std::string("Arrived outside ")+dest.scene;
    }
    std::string goBack(bool rescue) {
        if (!move(bookmark,bookmarkFacing)) {
            failure=nullptr;
            watchUntil=0;
            return "Could not return. Try Return again.";
        }
        hasBookmark=false;
        watchUntil=0;
        prompt=Hidden;
        return rescue ? "Landing failed. Returned to start." : "Returned to start";
    }

    void releaseOperation() {
        drop(key); drop(operation);
    }
    bool requestLayer(int64_t now) {
        std::string scene=std::string(chosen->scene)+layerSuffixes[layer];
        MLR_LOGI("WinterMods","SI: checking %s via %s",scene.c_str(),getScene?"SceneManager":"Addressables");
        P label=string_new(scene.c_str());
        if (!hold(key,label)) return false;
        // Never take ownership of a scene loaded by a normal door.
        if (getScene && loadedScene(label)) return fail("interior already loaded");
        if (failure) return false;
        MLR_LOGI("WinterMods","SI: calling LoadSceneAsync for %s",scene.c_str());
        P op=startScene(label);
        if (!hold(operation,op)) return false;
        deadline=now+20000;
        MLR_LOGI("WinterMods","SI: requested additive scene %s",scene.c_str());
        return true;
    }

    // Parent only roots returned by the requested interior scene. The outdoor
    // scene remains active. This follows InteriorTemplates and Environment.cs.
    bool collect(int index,P objects) {
        P master=get(room);
        if (!valid(master)) return fail("lost cabin");
        P anchor=call(goTransform,master);
        if (!anchor) return fail("cabin transform");
        auto n=array_length(objects);
        if ((!index && !n) || n>8192) return fail("unexpected scene roots");
        MLR_LOGI("WinterMods","SI: attaching layer %d, %zu roots",index,size_t(n));
        int moved=0;
        for (int i=0; i<int(n) && !failure; ++i) {
            P obj=element(objects,i);
            if (!valid(obj) || obj==master) continue;
            P t=call(goTransform,obj);
            if (!t) return fail("root transform");
            call(setParent,t,{anchor,&off});
            ++moved;
        }
        if (!index && !moved) return fail("empty cabin");
        return !failure;
    }

    // Same collider-less indoor space approach as VanillaView.cs. If stripped,
    // leave the game's environment alone instead of changing regional weather.
    void indoor(bool entering) {
        if (!indoorEnter || !indoorExit || !getComponent || !playerObject || (!entering && !enteredSpace)) return;
        P obj=call(playerObject);
        P collider=obj ? call(getComponent,obj,{typeObject(colliderType)}) : nullptr;
        if (!collider) return;
        if (!trigger && entering) {
            P host=get(room);
            if (!valid(host)) return;
            P space=call(add,host,{typeObject(indoorType)});
            if (space) hold(trigger,space);
        }
        if (P space=get(trigger); valid(space)) {
            call(entering ? indoorEnter : indoorExit,space,{collider});
            if (!failure) enteredSpace=entering;
        }
        if (failure) {
            MLR_LOGW("WinterMods","SI: indoor trigger unavailable: %s",failure);
            failure=nullptr;
        }
    }

    void activate(int64_t now) {
        MLR_LOGI("WinterMods","SI: activating %s",chosen->id);
        P master=get(room);
        if (!valid(master)) { fail("cabin lost"); return; }
        P tr=call(goTransform,master);
        if (!tr) { fail("master transform"); return; }
        Vec at=chosen->origin+lift;
        Rotation q=chosen->orientation();
        call(place,tr,{&at,&q});
        call(setActive,master,{&on});
        call(synchronize);
        stage=Landing;
        deadline=now+450; // give the physics world a few fixed steps
    }
    void loading(int64_t now) {
        if (now>deadline) {
            MLR_LOGW("WinterMods","SI: timed out loading %s%s",chosen->scene,layerSuffixes[layer]);
            fail(layer==0 ? "cabin load timeout" : "Survival layer timeout");
            return;
        }
        P data=nullptr;
        bool failed=false;
        if (!getScene) {
            P op=get(operation);
            data=op ? api.object_unbox(op) : nullptr;
            if (!data) { fail("scene handle"); return; }
            if (!value<U8>(stateDone,data)) return;
            failed=stateStatus && value<int>(stateStatus,data)==2;
        }
        if (!failed) {
            P scene=loadedScene(get(key),data);
            if (!scene || !hold(scenes[layer],scene)) return;
            MLR_LOGI("WinterMods","SI: layer %d loaded",layer);
        } else if (!layer) { fail("Lake cabin load"); return; }
        else MLR_LOGW("WinterMods","SI: optional layer %d unavailable",layer);
        releaseOperation();
        if (failure) return;
        ++layer;
        if (layer<layerCount) requestLayer(now);
        else stage=Assembling;
    }
    void assemble(int64_t now) {
        // InteriorTemplates merges lighting once after all loads. Moving roots
        // earlier disables objects while the other layers are still initializing.
        MLR_LOGI("WinterMods","SI: restoring exterior lighting");
        restoreLighting();
        if (failure) return;
        // Validate every loaded scene before any SetParent calls. A scene
        // can disappear between activation and this tick.
        for (auto& h : scenes) {
            if (!h) continue;
            P box=get(h);
            P scene=box ? api.object_unbox(box) : nullptr;
            if (!scene || !value<U8>(loaded,scene)) { fail("lost cabin scene"); return; }
        }
        for (int i=0;i<layerCount;++i) {
            if (!scenes[i]) continue;
            MLR_LOGI("WinterMods","SI: reading roots for layer %d",i);
            P box=get(scenes[i]);
            P scene=box ? api.object_unbox(box) : nullptr;
            P objects=scene ? call(roots,scene) : nullptr;
            if (!objects) { fail("missing cabin roots"); return; }
            if (!collect(i,objects)) return;
            drop(scenes[i]);
        }
        activate(now);
    }
    bool land(Vec playerPos) {
        if (nearDoor(playerPos)!=chosen) return fail("moved away from door");
        Vec spawn=chosen->enter+lift;
        MLR_LOGI("WinterMods","SI: checking entrance floor");
        if (groundRay || layerRay || raycast) {
            Vec origin=spawn+Vec{0,0.4f,0}, down{0,-1,0};
            if (!hit(origin,down,3.5f)) return fail("no floor at entrance");
        }
        if (!readyRoom) {
            MLR_LOGI("WinterMods","SI: scanning window renderers");
            window.locate(*chosen,get(room));
        }
        readyRoom=true;
        MLR_LOGI("WinterMods","SI: positioning player inside");
        if (!move(spawn,face(chosen->origin-chosen->enter))) return false;
        stage=Inside;
        MLR_LOGI("WinterMods","SI: applying indoor environment");
        indoor(true);
        MLR_LOGI("WinterMods","SI: entered %s in LakeRegion, indoor trigger %d",chosen->id,int(enteredSpace));
        return true;
    }
    bool leave() {
        indoor(false);
        if (!move(returnPoint,returnFacing)) return false;
        window.hide();
        if (P obj=get(room); valid(obj)) call(setActive,obj,{&off});
        stage=Outside;
        MLR_LOGI("WinterMods","SI: returned to exterior of %s",chosen->id);
        return true;
    }
    std::string finish(bool stillInRegion) {
        prompt=Hidden; tap=Hidden;
        const char* reason=failure;
        failure=nullptr;
        if (stage==Inside && stillInRegion && !leave()) {
            // Keep the floor and an exit available if Unity refused the return.
            failure=nullptr;
            prompt=Leave;
            window.available=false;
            return "Cabin exit blocked. Try Leave cabin again.";
        }
        if (stillInRegion) restoreLighting();
        else { drop(maps); drop(probes); }
        if (stillInRegion && hasBookmark) {
            failure=nullptr;
            goBack(false);
        }
        hasBookmark=false;
        releaseOperation();
        for (auto& scene : scenes) drop(scene);
        if (bound) window.close();
        if (P obj=get(room); valid(obj)) call(setActive,obj,{&off});
        drop(room); drop(trigger);
        stage=Finished;
        if (reason) return std::string("Seamless Interiors stopped: ")+reason;
        return "Seamless Interiors ended with the region";
    }
    std::string step(int64_t now, bool region, bool focus, loader::SymbolResolver& symbols) {
        if (stage==Finished || now<next) return {};
        next=now+(stage==Inside ? 65 : stage==Outside ? 250 : 100);
        if (!region) {
            prompt=Hidden; tap=Hidden;
            hasBookmark=false;
            watchUntil=0;
            if (chosen) return finish(false);
            if (!announced) { announced=true; return "Seamless Interiors: temporary save copy. Visit Mystery Lake."; }
            return {};
        }
        if (!bound) {
            if (!resolve(symbols)) return finish(true);
            bound=true;
            if (resolveRoom(symbols)) window.prepare(*this);
            else {
                roomFailure=failure;
                failure=nullptr;
                MLR_LOGW("WinterMods","SI: outdoor travel only: %s",roomFailure);
            }
            return "Seamless Interiors: tap Travel to cabin or walk to a door";
        }
        int request=tap.exchange(Hidden);
        if (!focus || !(value<float>(timeScale)>0)) {
            prompt=Hidden;
            if (failure) return finish(true);
            return {};
        }
        if (stage==BringingIn || stage==Assembling) {
            prompt=Loading;
            if (stage==BringingIn) loading(now);
            else assemble(now);
            if (failure) return finish(true);
            return {};
        }
        P tr=call(player);
        if (!valid(tr)) {
            prompt=Hidden;
            if (failure) return finish(true);
            return {};
        }
        Vec p=value<Vec>(pos,tr);
        if (failure) return finish(true);
        if (stage==Inside) {
            prompt=Leave;
            Vec offset=p-(chosen->origin+lift);
            bool escaped=offset.y < -1.0f || dot(offset,offset)>225 || !valid(get(room));
            if (request==Leave || escaped) {
                if (!leave()) { failure=nullptr; return "Use Leave cabin again"; }
                prompt=Hidden;
                return escaped ? "Returned outside for safety" : "Mystery Lake";
            }
            window.draw(now);
            if (window.failure && window.available) {
                MLR_LOGW("WinterMods","SI: live pane disabled: %s",window.failure);
                window.close();
                window.available=false;
                return "Cabin active. Live glass unavailable.";
            }
            return {};
        }
        if (stage==Landing) {
            prompt=Loading;
            if (now<deadline) return {};
            if (!land(p)) return finish(true);
            prompt=Leave;
            return window.glass.empty() ? "Cabin active. No live panes found." : "Cabin · Mystery Lake";
        }
        const Cabin* door=nearDoor(p);
        if (hasBookmark && now<watchUntil && p.y<arrival.y-1.8f) return goBack(true);
        if (hasBookmark && request==Return) return goBack(false);
        int actionId=door && (!chosen || chosen==door) ? Enter+int(door-lake) : (hasBookmark ? Hidden : Travel);
        prompt=actionId | (hasBookmark ? CanReturn : 0);
        if (!actionId || request!=actionId) return {};
        if (actionId==Travel) return travel(p,tr,now);
        if (roomFailure) return std::string("Cabin entry unavailable: ")+roomFailure;
        watchUntil=0;
        chosen=door;
        returnPoint=p;
        returnFacing=face(p-door->origin);
        prompt=Loading;
        MLR_LOGI("WinterMods","SI: Enter tapped for %s",chosen->id);
        if (readyRoom) activate(now);
        else {
            P master=make("Winter_LakeCabin");
            if (!hold(room,master)) return finish(true);
            call(setActive,master,{&off});
            stage=BringingIn;
            MLR_LOGI("WinterMods","SI: capturing outdoor lighting");
            captureLighting();
            if (failure || !requestLayer(now)) return finish(true);
        }
        if (failure) return finish(true);
        return readyRoom ? "" : std::string("Opening ")+chosen->scene+" in Mystery Lake";
    }
};
} // namespace machlator::frameworks::cabins
