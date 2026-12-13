#pragma once

#include <dirent.h>
#include <sys/stat.h>

#include <cstdint>
#include <string>
#include <vector>

#include <strings.h>

// The add-ons of The Long Dark, and which of them lie beside the game. Steam puts each one's files into tld_dlc next to
// tld.app; the game opens an add-on it is told of, so it is only told of one whose files are there.
namespace machlator::frameworks {

struct TldAddOn {
    uint32_t app_id;
    const char* name;
    const char* file;  // a file of one of the folders in tld_dlc (any folder, any case) ...
    const char* dir;   // ... or the folder itself, with an .app in it
};

inline constexpr TldAddOn kTldAddOns[] = {
    {2091330, "Tales from the Far Territory", "DLC01.hash", nullptr},
    {4922630, "Iron Road", "DLC02.hash", nullptr},
    {2095000, "WINTERMUTE", nullptr, "wintermute"},
    {2095000, "WINTERMUTE", nullptr, "episode5"},
};

/** The folder that holds tld.app, from the one that holds the running .app: the story's own lie in tld_dlc/<part>. */
inline std::string tld_root(const std::string& app_parent) {
    const size_t slash = app_parent.find_last_of('/');
    if (slash == std::string::npos) return app_parent;
    const std::string up = app_parent.substr(0, slash);
    const size_t s = up.find_last_of('/');
    return s != std::string::npos && ::strcasecmp(up.c_str() + s + 1, "tld_dlc") == 0 ? up.substr(0, s) : app_parent;
}

/** The add-ons whose files are there, each once. [app_parent]: the folder that holds the running .app. */
inline std::vector<const TldAddOn*> tld_add_ons(const std::string& app_parent) {
    const auto names = [](const std::string& dir) {
        std::vector<std::string> out;
        if (DIR* d = ::opendir(dir.c_str())) {
            while (const dirent* e = ::readdir(d)) {
                if (e->d_name[0] != '.') out.emplace_back(e->d_name);
            }
            ::closedir(d);
        }
        return out;
    };
    const std::string root = tld_root(app_parent);
    std::vector<std::pair<std::string, std::vector<std::string>>> folders;  // of tld_dlc, with what is in them
    for (const std::string& n : names(root)) {
        if (::strcasecmp(n.c_str(), "tld_dlc") != 0) continue;
        for (const std::string& f : names(root + "/" + n)) folders.emplace_back(f, names(root + "/" + n + "/" + f));
    }
    const auto there = [&](const TldAddOn& a) {
        for (const auto& [folder, files] : folders) {
            if (a.dir && ::strcasecmp(folder.c_str(), a.dir) != 0) continue;
            for (const std::string& f : files) {
                if (a.file ? ::strcasecmp(f.c_str(), a.file) == 0
                           : f.size() > 4 && ::strcasecmp(f.c_str() + f.size() - 4, ".app") == 0) return true;
            }
        }
        return false;
    };
    std::vector<const TldAddOn*> out;
    for (const TldAddOn& a : kTldAddOns) {
        bool listed = false;
        for (const TldAddOn* o : out) listed |= o->app_id == a.app_id;
        if (!listed && there(a)) out.push_back(&a);
    }
    return out;
}

}  // namespace machlator::frameworks
