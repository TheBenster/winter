#include "../../runtime/frameworks/seamless_interiors.hpp"
#include <cassert>
#include <iostream>

namespace machlator {
void log_msg(LogLevel,const char*,const char*,...) {}
namespace loader {
SymbolResolver::~SymbolResolver() = default;
void* SymbolResolver::resolve(const std::string&, const std::string&, bool, ImportUse) { return nullptr; }
}
}

using namespace machlator::frameworks::cabins;
using P=void*;
using H=uintptr_t;
namespace {
Session* s;
int player, manager, cabin, child, operation, array;
int holds, loads, moves, attached, lightingReads, lightingWrites;
int sceneIds[]={0,1}, maps;
uint8_t yes=1, no=0;
float scale=1;
bool active, floorSafe, complete, blocked;
Vec position;
Rotation facing;
std::string label;
P invoke(P m,P self,P* args,P*) {
    if (m==s->timeScale) return &scale;
    if (m==s->player) return &player;
    if (m==s->manager) return &manager;
    if (m==s->alive) return &yes;
    if (m==s->pos) return &position;
    if (m==s->rotation) return &facing;
    if (m==s->goCtor) { assert(self==&cabin); return nullptr; }
    if (m==s->setActive) {
        assert(self==&cabin);
        active=*static_cast<uint8_t*>(args[0]);
    } else if (m==s->getScene) {
        assert(s->layer<2);
        return &sceneIds[s->layer];
    }
    else if (m==s->loaded) return complete && loads>*static_cast<int*>(self) ? &yes : &no;
    else if (m==s->getMaps) { ++lightingReads; return &maps; }
    else if (m==s->putMaps) { ++lightingWrites; assert(args[0]==&maps); }
    else if (m==s->loadScene) {
        assert(!active && *static_cast<int*>(args[1])==1);
        assert(!attached && lightingReads==1 && !lightingWrites);
        assert(loads<2 && "DLC01 must not block cabin entry");
        assert(label==std::string(s->chosen->scene)+(loads==0 ? "" : "_SANDBOX"));
        if (s->loadWithRelease) {
            assert(*static_cast<int*>(args[2])==0 && *static_cast<uint8_t*>(args[3])==1);
            assert(*static_cast<int*>(args[4])==100);
        }
        ++loads;
        return &operation;
    } else if (m==s->stateDone) {
        assert(!s->getScene && self==&operation);
        return complete ? &yes : &no;
    } else if (m==s->sceneResult) return &operation;
    else if (m==s->resultScene) return &sceneIds[s->layer];
    else if (m==s->roots) {
        assert(loads==2 && lightingReads==2 && lightingWrites==1);
        assert(self==&sceneIds[attached]);
        return &array;
    }
    else if (m==s->arrayItem) { assert(self==&array); return &child; }
    else if (m==s->goTransform) return self;
    else if (m==s->setParent) {
        assert(!active && self==&child && args[0]==&cabin && !*static_cast<uint8_t*>(args[1]));
        ++attached;
    } else if (m==s->place) {
        assert(self==&cabin && static_cast<Vec*>(args[0])->y==s->chosen->origin.y+lift.y);
    } else if (m==s->raycast || m==s->layerRay || m==s->groundRay) {
        if (m==s->layerRay) assert(*static_cast<int*>(args[3])==-5);
        if (m==s->groundRay) {
            assert(*static_cast<int*>(args[3])==-5 && *static_cast<int*>(args[4])==1);
        }
        if (active) return floorSafe ? &yes : &no;
        Vec origin=*static_cast<Vec*>(args[0]), dir=*static_cast<Vec*>(args[1]);
        if (dir.y>0) return blocked ? &yes : &no;
        float ground=lakeCabinD.leave.y, length=*static_cast<float*>(args[2]);
        return floorSafe && origin.y>=ground && origin.y-length<=ground ? &yes : &no;
    } else if (m==s->teleport) {
        assert(self==&manager && (!active || attached==2));
        position=*static_cast<Vec*>(args[0]);
        facing=*static_cast<Rotation*>(args[1]);
        ++moves;
    } else assert(false);
    return nullptr;
}
void bind(Session& t) {
    s=&t;
    t.bound=true;
    t.api.runtime_invoke=invoke;
    t.api.object_unbox=[](P p){return p;};
    t.object_new=[](P)->P{return &cabin;};
    t.gchandle_new=[](P p,bool){++holds;return reinterpret_cast<H>(p);};
    t.gchandle_get_target=[](H h){return reinterpret_cast<P>(h);};
    t.gchandle_free=[](H){--holds;};
    t.string_new=[](const char* text)->P{label=text;return &label;};
    t.array_length=[](P)->uintptr_t{return 1;};
    for (auto* m : {&t.timeScale,&t.player,&t.manager,&t.alive,&t.pos,&t.rotation,&t.goCtor,&t.setActive,
                    &t.getScene,&t.loaded,&t.loadScene,&t.stateDone,&t.roots,&t.arrayItem,
                    &t.getMaps,&t.putMaps,&t.sceneResult,&t.resultScene,
                    &t.goTransform,&t.setParent,&t.place,&t.raycast,&t.teleport}) *m=m;
    position=lake[6].leave;
    assert(!holds);
    active=blocked=false;
    loads=moves=attached=lightingReads=lightingWrites=0;
    floorSafe=complete=true;
    prompt=Hidden; tap=Hidden;
}
void run(int scenario) {
    machlator::loader::SymbolResolver symbols;
    Session session;
    bind(session);
    if (scenario==2) session.getScene=nullptr; // stripped non-generic scene lookup
    int now=0;
    auto step=[&](bool region=true){now+=500; return session.step(now,region,true,symbols);};
    step(false);
    assert(action(Enter+6)==Hidden);
    step();
    assert(action(Enter+6)==Enter+6);
    position=lake[0].leave;
    step(); // stale tap near a different building
    assert(!loads);
    position=lake[6].leave;
    step();
    action(Enter+6);
    step();
    assert(loads==1 && action(Enter+6)==Loading && !moves);
    if (scenario==1) {
        step();
        complete=false;
        step();
        now+=22000;
        assert(step().find("Survival layer timeout")!=std::string::npos);
        assert(!attached && lightingWrites==1);
    } else if (scenario==3) {
        step(); step();
        assert(session.stage==Session::Assembling);
        --loads; // last scene disappeared before the assembly tick
        assert(step().find("lost cabin scene")!=std::string::npos);
        assert(lightingWrites==1 && !attached);
    } else {
        step(); step();
        assert(loads==2 && !attached && !active && !moves && !lightingWrites);
        step();
        assert(loads==2 && attached==2 && active && !moves);
        if (scenario==2) floorSafe=false;
        step();
        if (scenario==0) {
            assert(moves==1 && position.y>100 && action(Leave)==Leave);
            step();
            assert(moves==2 && position.y<30 && !active);
            step(); action(Enter+6); step(); step();
            assert(loads==2 && moves==3 && position.y>100);
            position.y-=10; // automatic return if the floor fails
            step();
            assert(position.y<30 && !active && moves==4);
            step(false);
        }
    }
    assert(session.stage==Session::Finished && !active && holds==0 && prompt==Hidden);
    if (scenario) assert(!moves);
}
void survivalCabinWithoutDlc(const Cabin& dest) {
    // Build 16 on the S25 Ultra used the five-argument loader and SceneManager.
    // Only the base and Survival scenes appeared, 284 and 416 ms after Enter.
    machlator::loader::SymbolResolver symbols;
    Session session;
    bind(session);
    position=dest.leave;
    session.loadWithRelease=true;
    auto tick=[&](int ms){ return session.step(ms,true,true,symbols); };
    tick(0);
    action(Enter+int(&dest-lake));
    tick(500);
    assert(session.chosen==&dest && label==dest.scene);
    complete=false;
    tick(630);
    assert(loads==1 && !attached && !moves);
    complete=true;
    tick(784);
    assert(loads==2 && !attached && !moves);
    tick(916);
    assert(session.stage==Session::Assembling && loads==2 && !moves);
    tick(1050);
    assert(active && attached==2 && !moves);
    tick(1550);
    assert(session.stage==Session::Inside && prompt==Leave && moves==1);
    tick(21500); // past the previous DLC timeout
    assert(session.stage==Session::Inside && loads==2 && lightingWrites==1);
    action(Leave);
    tick(21600);
    assert(!active && moves==2 && nearDoor(position)==&dest);
    session.step(22000,false,true,symbols);
    assert(!holds);
}
void travelTests() {
    machlator::loader::SymbolResolver symbols;
    Session session;
    bind(session);
    int now=0;
    auto step=[&](bool region=true,bool focus=true){ now+=500; return session.step(now,region,focus,symbols); };
    Vec start=position={1000,30,100};
    Rotation initial=facing=yaw(0.75f);
    step(false);
    assert(action(Travel)==Hidden);
    step();
    assert(action(Travel)==Travel);
    step(true,false); // lose focus while a tap is pending
    step();
    assert(!moves && action(Travel)==Travel);
    position=lake[1].leave;
    step(); // travel tap is stale by the time the game receives it
    assert(!moves && !loads && prompt==Enter+1);
    position=start;
    step();
    floorSafe=false;
    action(Travel); step();
    assert(!moves && !session.hasBookmark);
    floorSafe=true;
    blocked=true;
    action(Travel); step();
    assert(!moves && !session.hasBookmark);
    blocked=false;
    action(Travel); step();
    assert(moves==1 && nearDoor(position)==&lakeCabinD);
    position.y-=3;
    step(); // failed landing
    assert(moves==2 && dot(position-start,position-start)==0 && !session.hasBookmark);
    session.groundRay=&session.groundRay;
    step(); action(Travel); step(); step();
    assert(nearDoor(position)==&lakeCabinD && position.y>lakeCabinD.leave.y);
    assert(action(Travel)==((Enter+6)|CanReturn) && tap==Hidden);
    action(Enter+6); step();
    for (int i=0;i<4;++i) step();
    assert(active && action(Return)==Leave && tap==Hidden);
    action(Leave); step(); step();
    assert(!active && nearDoor(position)==&lakeCabinD);
    position.x+=10;
    step();
    assert(action(Return)==CanReturn);
    step();
    assert(moves==6 && !session.hasBookmark && dot(position-start,position-start)==0);
    assert(initial.y==facing.y && initial.w==facing.w);
    step(); action(Travel); step();
    assert(session.hasBookmark);
    step(false);
    assert(moves==7 && !session.hasBookmark && prompt==Hidden && !holds);
}
void travelWithoutRoomLoader() {
    machlator::loader::SymbolResolver symbols;
    Session session;
    bind(session);
    session.roomFailure="Addressables";
    session.raycast=nullptr;
    position={1000,30,100};
    int now=0;
    auto step=[&](){ now+=500; return session.step(now,true,true,symbols); };
    step(); action(Travel);
    assert(step().find("ground check missing")!=std::string::npos && !moves);
    session.layerRay=&session.layerRay;
    action(Travel); step(); step();
    assert(moves==1 && nearDoor(position)==&lakeCabinD);
    action(Enter+6);
    assert(step().find("Addressables")!=std::string::npos && !loads);
    action(Return); step();
    assert(moves==2 && !session.hasBookmark && position.x==1000);
}
}

int main() {
    assert(!nearDoor({}));
    for (const auto& c : lake) {
        survivalCabinWithoutDlc(c);
        assert(nearDoor(c.leave)==&c && !nearDoor(c.enter+lift));
        Vec n=forward(c.orientation()), r=right(n);
        Vec eye=c.origin+lift+Vec{0,1.6f,0};
        Pane pane{eye+n*2+r*0.3f,n,1,1};
        Matrix lens{};
        float nearClip=0;
        assert(project(pane,eye,lens,nearClip));
        assert(nearClip>2 && nearClip<3);
        for (float side : {-1.f,1.f}) {
            Vec v=pane.center+r*(side*0.5f)-eye;
            float x=dot(v,r)*lens.a[0]/dot(v,n)-lens.a[8];
            assert(std::abs(x-side)<0.001f);
        }
        assert(!project(pane,pane.center+n,lens,nearClip));
    }
    run(0); run(1); run(2); run(3);
    travelTests();
    travelWithoutRoomLoader();
    std::cout<<"Cabin travel, return, entry, exit, projection and failure tests passed\n";
}
