// Which add-ons the game is told of (runtime/frameworks/tld_addons.hpp), on folders made here. Run by run_addons_test.py.
#include <cstdio>
#include <cstdlib>
#include <set>

#include "../../runtime/frameworks/tld_addons.hpp"

using namespace machlator::frameworks;
static int failures = 0, checks = 0;

static void expect(const char* what, const std::string& dir, const std::set<uint32_t>& want) {
    std::multiset<uint32_t> got;
    for (const TldAddOn* a : tld_add_ons(dir)) got.insert(a->app_id);
    const bool ok = got == std::multiset<uint32_t>(want.begin(), want.end());
    ++checks;
    failures += !ok;
    std::printf("%s %s", ok ? "ok  " : "FAIL", what);
    if (!ok) for (uint32_t id : got) std::printf(" %u", id);
    std::printf("\n");
}
static void make(const std::string& file) {
    std::system(("mkdir -p \"$(dirname \"" + file + "\")\" && touch \"" + file + "\"").c_str());
}

int main(int argc, char** argv) {
    if (argc == 3) {  // a real game folder: what is found there
        for (const TldAddOn* a : tld_add_ons(argv[2])) std::printf("%u %s\n", a->app_id, a->name);
        return 0;
    }
    const std::string w = std::string(argv[1]) + "/addons";
    std::system(("rm -rf \"" + w + "\"").c_str());
    const uint32_t ft = 2091330, ir = 4922630, wm = 2095000;

    make(w + "/base/tld.app/Contents/Info.plist");
    expect("the game alone", w + "/base", {});
    expect("no such folder", w + "/none", {});

    make(w + "/ft/tld_dlc/TFTFT/DLC01.hash");
    expect("Far Territory", w + "/ft", {ft});
    make(w + "/ir/tld_dlc/Anything/dlc02.HASH");
    expect("Iron Road, another case", w + "/ir", {ir});
    make(w + "/ep/tld_dlc/episode5/tld.app/Contents/Info.plist");
    expect("episode 5 alone", w + "/ep", {wm});

    const std::string all = w + "/The Long Dark";
    make(all + "/TLD_DLC/TFTFT/DLC01.hash");
    make(all + "/TLD_DLC/IR/DLC02.hash");
    make(all + "/TLD_DLC/wintermute/tld.app/Contents/Info.plist");
    make(all + "/TLD_DLC/episode5/tld.app/Contents/Info.plist");
    expect("all of them, each once", all, {ft, ir, wm});
    expect("the same from a story part", all + "/TLD_DLC/episode5", {ft, ir, wm});

    make(w + "/half/tld_dlc/wintermute/readme.txt");
    make(w + "/half/tld_dlc/TFTFT/x.bundle");
    make(w + "/half/tld_dlc/TFTFT/._DLC01.hash");
    expect("folders without the content", w + "/half", {});
    make(w + "/DLC01.hash");
    expect("a file beside the game is no add-on", w, {});
    std::system(("rm -rf \"" + w + "\"").c_str());
    std::printf("\n%d checks, %d failed\n", checks, failures);
    return failures != 0;
}
