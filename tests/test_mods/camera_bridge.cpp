// Exercise the actual bridge against fake IL2CPP calls. Only the disposable camera
// may receive writes and it must have an offscreen target before becoming active.
#include "../../runtime/frameworks/camera_test.hpp"
#include <cassert>
#include <iostream>
using namespace machlator::frameworks::camera_test;
using P = void*;
using H = Camera::Handle;

static int player, playerTransform, extraTransform, cameraType, gameObject, camera, texture;
static int ctor, active, add, transform, parent, copy, depth, target, readTarget, enable,
    isActive, rtCtor, create, created, release, destroy, alive;
static P buffer, failAt;
static bool running, enabled, released;
static int handles, destroyed;
static uint8_t yes = 1;
static P invoke(P method,P self,P* args,P* error) {
    assert(self != &player || method == &transform);
    assert(self != &playerTransform);
    if (method == failAt) { *error = &player; return nullptr; }
    if (method == &alive) return &yes;
    if (method == &transform) return self == &player ? &playerTransform : &extraTransform;
    if (method == &active) {
        assert(self == &gameObject);
        running = *static_cast<uint8_t*>(args[0]);
        if (running) assert(buffer == &texture && enabled);
    } else if (method == &add) {
        assert(!running && self == &gameObject && args[0] == &cameraType);
        return &camera;
    } else if (method == &parent) {
        assert(self == &extraTransform && args[0] == &playerTransform && !*static_cast<uint8_t*>(args[1]));
    } else if (method == &copy) {
        assert(self == &camera && args[0] == &player);
    } else if (method == &rtCtor) {
        assert(self == &texture && *static_cast<int*>(args[0]) == 640 && *static_cast<int*>(args[1]) == 360);
    } else if (method == &target) {
        assert(self == &camera && !running);
        buffer = args[0];
    } else if (method == &readTarget) return buffer;
    else if (method == &create || method == &created || method == &isActive) return &yes;
    else if (method == &enable) {
        assert(self == &camera);
        enabled = *static_cast<uint8_t*>(args[0]);
    } else if (method == &release) {
        assert(self == &texture && !enabled && !buffer);
        released = true;
    } else if (method == &destroy) {
        assert(!running && (args[0] == &texture || args[0] == &gameObject));
        ++destroyed;
    } else assert(method == &depth || method == &ctor);
    return nullptr;
}

int main() {
    for (P fault : {static_cast<P>(nullptr),static_cast<P>(&create),static_cast<P>(&created)}) {
        failAt = fault;
        released = false;
        destroyed = 0;
        Camera c;
        c.api.runtime_invoke = invoke;
        c.api.method_get_name = [](P){ return "managed exception"; };
        c.api.type_get_object = c.api.object_unbox = c.object_new = [](P p){ return p; };
        c.gchandle_new = [](P p,bool){ ++handles; return reinterpret_cast<H>(p); };
        c.gchandle_get_target = [](H h){ return reinterpret_cast<P>(h); };
        c.gchandle_free = [](H){ --handles; };
        c.go = &gameObject; c.rt = &texture; c.cameraType = &cameraType;
        c.goCtor = &ctor; c.setActive = &active; c.add = &add; c.transform = &transform;
        c.setParent = &parent; c.copy = &copy; c.setDepth = &depth; c.setTarget = &target;
        c.target = &readTarget; c.enable = &enable; c.active = &isActive;
        c.rtCtor = &rtCtor; c.create = &create; c.created = &created; c.release = &release;
        c.alive = &alive; c.destroy = &destroy;
        assert(c.hold(c.source,&player));
        assert(c.start() == !fault);
        assert(handles == 4);
        c.stop();
        assert(!running && !enabled && !buffer && released && destroyed == 2 && !handles);
        assert(bool(c.failure) == bool(fault));
    }
    std::cout << "Camera bridge tests passed\n";
}
