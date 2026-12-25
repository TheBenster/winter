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
int holds, loads, moves, attached;
uint8_t yes=1, no=0;
float scale=1;
bool active, floorSafe, complete;
Vec position;
std::string label;
P invoke(P m,P self,P* args,P*) {
    if (m==s->timeScale) return &scale;
    if (m==s->player) return &player;
    if (m==s->manager) return &manager;
    if (m==s->alive) return &yes;
    if (m==s->pos) return &position;
    if (m==s->goCtor) { assert(self==&cabin); return nullptr; }
    if (m==s->setActive) {
        assert(self==&cabin);
        active=*static_cast<uint8_t*>(args[0]);
    } else if (m==s->getScene) return &label;
    else if (m==s->loaded) return loads>s->layer ? &yes : &no;
    else if (m==s->loadScene) {
        assert(!active && *static_cast<int*>(args[1])==1);
        assert(label==std::string("LakeCabinD")+(loads==1?"_SANDBOX":loads==2?"_DLC01":""));
        ++loads;
        return &operation;
    } else if (m==s->stateDone) return complete ? &yes : &no;
    else if (m==s->roots) return &array;
    else if (m==s->arrayItem) { assert(self==&array); return &child; }
    else if (m==s->goTransform) return self;
    else if (m==s->setParent) {
        assert(!active && self==&child && args[0]==&cabin && !*static_cast<uint8_t*>(args[1]));
        ++attached;
    } else if (m==s->place) {
        assert(self==&cabin && static_cast<Vec*>(args[0])->y>100);
    } else if (m==s->raycast) return floorSafe ? &yes : &no;
    else if (m==s->teleport) {
        assert(active && self==&manager && attached==3);
        position=*static_cast<Vec*>(args[0]);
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
    for (auto* m : {&t.timeScale,&t.player,&t.manager,&t.alive,&t.pos,&t.goCtor,&t.setActive,
                    &t.getScene,&t.loaded,&t.loadScene,&t.stateDone,&t.roots,&t.arrayItem,
                    &t.goTransform,&t.setParent,&t.place,&t.raycast,&t.teleport}) *m=m;
    position=lake[6].leave;
    assert(!holds);
    active=false;
    loads=moves=attached=0;
    floorSafe=complete=true;
    prompt=Hidden; tap=Hidden;
}
void run(int scenario) {
    machlator::loader::SymbolResolver symbols;
    Session session;
    bind(session);
    int now=0;
    auto step=[&](bool region=true){now+=500; return session.step(now,region,true,symbols);};
    step(false);
    assert(action(true)==Hidden);
    step();
    assert(action(true)==Enter+6);
    position=lake[0].leave;
    step(); // stale tap near a different building
    assert(!loads);
    position=lake[6].leave;
    step();
    action(true);
    step();
    assert(loads==1 && action(true)==Loading && !moves);
    if (scenario==1) {
        complete=false;
        step();
        now+=22000;
        assert(step().find("timeout")!=std::string::npos);
    } else {
        step(); step(); step();
        assert(loads==3 && attached==3 && active && !moves);
        if (scenario==2) floorSafe=false;
        step();
        if (scenario==0) {
            assert(moves==1 && position.y>100 && action(true)==Leave);
            step();
            assert(moves==2 && position.y<30 && !active);
            step(); action(true); step(); step();
            assert(loads==3 && moves==3 && position.y>100);
            position.y-=10; // automatic return if the floor fails
            step();
            assert(position.y<30 && !active && moves==4);
            step(false);
        }
    }
    assert(session.stage==Session::Finished && !active && holds==0 && prompt==Hidden);
    if (scenario) assert(!moves);
}
}

int main() {
    assert(!nearDoor({}));
    for (const auto& c : lake) {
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
    run(0); run(1); run(2);
    std::cout<<"Cabin entry, exit, projection and failure tests passed\n";
}
