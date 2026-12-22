// Standalone host test. Replace the managed API with a recording pause panel.
#include "../../runtime/frameworks/pause_save.hpp"
#include <cassert>
#include <iostream>
namespace machlator { void log_msg(LogLevel,const char*,const char*,...) {} }
using namespace machlator::frameworks::pause_save;
static std::u16string scene = u"LakeRegion", shown;
static int findMethod, enabledMethod, closeMethod, saveMethod, panel;
static uint8_t open = 1;
static bool throwOnClose = false;
static int calls = 0;
static void* invoke(void* m, void* self, void**, void** error) {
    if (m == &findMethod) return &panel;
    if (m == &enabledMethod) return &open;
    if (m == &closeMethod) {
        assert(self == &panel);
        if (throwOnClose) *error = &panel;
        else open = 0;
    } else {
        assert(!self && m == &saveMethod && !open);
        ++calls;
    }
    return nullptr;
}
static void offer() {
    state = Idle;
    focus(true);
    open = 1;
    process(Idle,shown);
    assert(state == Ready && request() && !request());
}
int main() {
    api.find = &findMethod;
    api.enabled = &enabledMethod;
    api.done = &closeMethod;
    api.save = &saveMethod;
    api.runtime_invoke = invoke;
    api.object_unbox = [](void* o){return o;};
    api.type_get_object = [](void*) -> void* {return &panel;};
    api.field_static_get_value = [](void*,void* p){*static_cast<void**>(p) = &scene;};
    api.string_length = [](void*){return int32_t(scene.size());};
    api.string_chars = [](void*){return scene.c_str();};
    focus(true);
    for (auto s : {u"",u"MainMenu",u"Boot",u"Empty"}) {
        scene = s;
        process(Idle,shown);
        assert(state == Idle && !request());
    }
    scene = u"LakeRegion";
    open = 0;
    process(Idle,shown);
    assert(state == Idle);
    offer(); open = 0; process(Requested,shown); assert(state == Failed);
    offer(); scene = u"Other"; process(Requested,shown); assert(state == Failed);
    offer(); deadline = 0; process(Requested,shown); assert(state == Failed);
    offer(); focus(false); process(Requested,shown); assert(state == Idle);
    offer(); throwOnClose = true; process(Requested,shown); assert(state == Failed);
    assert(calls == 0);
    offer(); throwOnClose = false; process(Requested,shown);
    assert(state == Dispatched && calls == 1 && !request());
    std::cout << "Pause save guard tests passed\n";
}
