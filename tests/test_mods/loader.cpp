#include "../../mods/loader.hpp"
#include <cassert>
#include <iostream>
int main() {
    winter_mods::Loader l;
    WinterFrame f{1,"LakeRegion",CameraRender | ShaderFind};
    assert(l.tick(0,f).empty());
    assert(!l.plugins[0].attempted && !l.plugins[1].attempted);
    assert(l.tick(1,f) == "Scene: LakeRegion");
    assert(!l.plugins[1].attempted);
    assert(l.tick(1,f).empty());
    f.scene = "CampOffice";
    auto msg = l.tick(3,f);
    assert(msg.find("Scene: CampOffice") != std::string::npos);
    assert(msg.find("Camera.Render yes | targetTexture no | Shader.Find yes | interop exports no") != std::string::npos);
    assert(l.tick(3,f).empty());
    winter_mods::Plugin missing{"missing.so",1};
    assert(missing.run(f).starts_with("Cannot load"));
    assert(missing.run(f).empty());
    std::cout << msg << "\nLoader tests passed\n";
}
