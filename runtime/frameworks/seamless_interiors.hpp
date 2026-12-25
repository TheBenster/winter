#pragma once
#include "cabin_windows.hpp"

namespace machlator::frameworks::cabins {
// Only integers cross the UI boundary. Unity objects stay on the game thread.
// Include the door index in the request so a stale tap can't open a different room.
enum Action { Hidden=0, Leave=1, Loading=2, Enter=10 };
inline std::atomic<int> prompt{Hidden}, tap{Hidden};
inline int action(bool pressed) {
    int offered=prompt.load();
    if (pressed && (offered==Leave || offered>=Enter)) tap.store(offered);
    return offered;
}

struct Session : Bridge {
    Window window;
    enum Stage { Outside, BringingIn, Landing, Inside, Finished };
    Stage stage=Outside;
    const Cabin* chosen=nullptr;
    Handle room{}, trigger{}, key{}, operation{};
    int layer=0;
    int64_t deadline=0, next=0;
    bool readyRoom=false, announced=false, bound=false, enteredSpace=false;
    Vec returnPoint{};
    Rotation returnFacing{};

    void releaseOperation() {
        drop(key); drop(operation);
    }
    bool requestLayer(int64_t now) {
        std::string scene=chosen->scene;
        if (layer==1) scene+="_SANDBOX";
        if (layer==2) scene+="_DLC01";
        P label=string_new(scene.c_str());
        if (!hold(key,label)) return false;
        // Never take ownership of a scene loaded by a normal door.
        if (sceneRoots(label)) return fail("interior already loaded");
        if (failure) return false;
        captureLighting();
        if (failure) return false;
        P op=startScene(label);
        if (!hold(operation,op)) return false;
        deadline=now+20000;
        MLR_LOGI("WinterMods","SI: requested additive scene %s",scene.c_str());
        return true;
    }

    // Parent only roots returned by the requested interior scene. The outdoor
    // scene remains active. This follows InteriorTemplates and Environment.cs.
    bool collect(P objects) {
        P master=get(room);
        if (!valid(master)) return fail("lost cabin");
        P anchor=call(goTransform,master);
        if (!anchor) return fail("cabin transform");
        auto n=array_length(objects);
        if ((!layer && !n) || n>8192) return fail("unexpected scene roots");
        for (int i=0; i<int(n) && !failure; ++i) {
            P obj=element(objects,i);
            if (!obj || obj==master) continue;
            P t=call(goTransform,obj);
            if (!t) return fail("root transform");
            call(setParent,t,{anchor,&off});
        }
        MLR_LOGI("WinterMods","SI: layer %d, %zu roots",layer,size_t(n));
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
        if (now>deadline) { fail("interior load timeout"); return; }
        P op=get(operation);
        P data=op ? api.object_unbox(op) : nullptr;
        if (!data) { fail("scene handle"); return; }
        if (stateDone && !value<U8>(stateDone,data)) return;
        bool failed=stateStatus && value<int>(stateStatus,data)==2;
        if (!failed) {
            P objects=sceneRoots(get(key),data);
            if (!objects || !collect(objects)) return;
        } else if (!layer) { fail("Lake cabin load"); return; }
        else MLR_LOGW("WinterMods","SI: optional layer %d unavailable",layer);
        restoreLighting();
        releaseOperation();
        if (failure) return;
        ++layer;
        if (layer<3) requestLayer(now);
        else activate(now);
    }
    bool land(Vec playerPos) {
        if (nearDoor(playerPos)!=chosen) return fail("moved away from door");
        Vec spawn=chosen->enter+lift;
        if (raycast) {
            Vec origin=spawn+Vec{0,0.4f,0}, down{0,-1,0};
            float length=3.5f;
            if (!value<U8>(raycast,nullptr,{&origin,&down,&length})) return fail("no floor at entrance");
        }
        if (!readyRoom) window.locate(*chosen,get(room));
        readyRoom=true;
        if (!move(spawn,face(chosen->origin-chosen->enter))) return false;
        stage=Inside;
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
        releaseOperation();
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
            if (chosen) return finish(false);
            if (!announced) { announced=true; return "Seamless Interiors: temporary save copy. Visit Mystery Lake."; }
            return {};
        }
        if (!bound) {
            if (!resolve(symbols)) return finish(true);
            bound=true;
            window.prepare(*this);
            return "Seamless Interiors: look for Enter cabin near a lake cabin door";
        }
        int request=tap.exchange(Hidden);
        if (stage==BringingIn) {
            loading(now);
            if (failure) return finish(true);
            return {};
        }
        if (!focus || !(value<float>(timeScale)>0)) {
            prompt=Hidden;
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
        int actionId=door && (!chosen || chosen==door) ? Enter+int(door-lake) : Hidden;
        prompt=actionId;
        if (!actionId || request!=actionId) return {};
        chosen=door;
        returnPoint=p;
        returnFacing=face(p-door->origin);
        prompt=Loading;
        if (readyRoom) activate(now);
        else {
            P master=make("Winter_LakeCabin");
            if (!hold(room,master)) return finish(true);
            call(setActive,master,{&off});
            stage=BringingIn;
            if (failure || !requestLayer(now)) return finish(true);
        }
        if (failure) return finish(true);
        return readyRoom ? "" : std::string("Opening ")+chosen->scene+" in Mystery Lake";
    }
};
} // namespace machlator::frameworks::cabins
