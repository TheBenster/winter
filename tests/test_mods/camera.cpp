#include "../../runtime/frameworks/camera_test.hpp"
#include <cassert>
#include <iostream>

namespace machlator { void log_msg(LogLevel,const char*,const char*,...) {} }
using namespace machlator::frameworks::camera_test;

struct Fake {
    const char* failure = nullptr;
    bool playing = true, allocated = false, lost = false, setupFails = false;
    bool updates = true, withFormat = true;
    int starts = 0, stops = 0;
    uint32_t count = 0;
    bool ready() { return playing; }
    bool start() {
        ++starts;
        allocated = true;
        if (setupFails) failure = "Create";
        return !setupFails;
    }
    bool healthy() { return allocated && !lost; }
    uint32_t updateCount() { return updates ? count : 0; }
    void stop() { ++stops; allocated = false; }
};

struct Run {
    Fake rig;
    Trial<Fake> trial;
    Sample s{1000,0,0,0};
    std::string step(bool outside = true, bool focused = true) {
        s.ms += 1000;
        s.frames += rig.allocated ? 40 : 60;
        s.draws += rig.allocated ? 8000 : 6000;
        s.busyNs += 600000000;
        if (rig.allocated) rig.count += 40;
        return trial.tick(rig,s,outside,focused);
    }
    std::string advance(int seconds) {
        std::string msg;
        while (seconds-- > 0) msg = step();
        return msg;
    }
};

int main() {
    Run r;
    assert(!r.step(false).empty());
    for (int i = 0; i < 20; ++i) assert(r.step(false).empty());
    r.rig.playing = false;
    r.advance(20);
    assert(r.rig.starts == 0);
    r.rig.playing = true;
    assert(r.advance(11).find("1/2") != std::string::npos);
    assert(!r.rig.allocated);
    r.advance(15);
    assert(r.rig.allocated);
    assert(r.advance(5).find("2/2") != std::string::npos);
    auto msg = r.advance(15);
    assert(msg.find("60.0 to 40.0 FPS") != std::string::npos);
    assert(msg.find("100 to 200 draws/frame") != std::string::npos);
    assert(msg.find("unverified") == std::string::npos);
    assert(r.trial.extra.busyMsPerFrame == 15.0);
    r.advance(60);
    assert(!r.rig.allocated && r.rig.stops == 1 && r.rig.starts == 1);
    Run unknown;
    unknown.rig.updates = false;
    assert(unknown.advance(46).find("unverified") != std::string::npos);
    for (int i = 0; i < 5; ++i) {
        Run interrupted;
        interrupted.advance(33);
        assert(interrupted.rig.allocated);
        if (i == 2) interrupted.rig.playing = false;
        if (i == 3) interrupted.rig.lost = true;
        if (i == 4) interrupted.s.ms += 5000;
        assert(interrupted.step(i != 0,i != 1).find("stopped") != std::string::npos);
        interrupted.advance(20);
        assert(interrupted.rig.stops == 1 && !interrupted.rig.allocated);
    }
    Run broken;
    broken.rig.setupFails = true;
    assert(broken.advance(26).find("Create") != std::string::npos);
    assert(!broken.rig.allocated && broken.rig.stops == 1);
    Rate rate;
    assert(!rate.measure({0,5,0,0},{1000,5,0,0}));
    assert(!rate.measure({0,10,0,0},{1000,1,0,0}));
    std::cout << "Camera trial tests passed\n";
}
