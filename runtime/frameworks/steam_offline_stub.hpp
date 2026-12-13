#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

#include "../loader/dyld_compat.hpp"
#include "../loader/symbol_resolver.hpp"

namespace machlator::frameworks {

// Game setting "Steam offline stub" (off by default; fork addition, first user: The Long Dark, Unity 6 IL2CPP,
// Steamworks.NET). For a single-player game the player owns whose start is gated on SteamAPI_Init succeeding: the
// default offline shim (darwin_compat_shims.cpp) answers "no Steam client" and The Long Dark stops on its
// "-998 / could not load DLL" screen. With this on, libsteam_api.dylib (and a Steamworks.NET steam_api.bundle
// executable named "steam_api") is host-provided and answered as if Steam were running offline:
//   - SteamAPI_Init / InitSafe / InitFlat / SteamInternal_SteamAPI_Init succeed, IsSteamRunning is true,
//     pipe / user handles are 1;
//   - every interface accessor (SteamInternal_FindOrCreate*, CreateInterface, SteamAPI_Steam<Iface>_vNNN, the legacy
//     SteamClient() / SteamUser() ...) returns one fake object whose vtable entries all return 0;
//   - a few flat methods the startup path reads answer "subscribed, logged on, english, app id";
//   - any other Steam name the game looks up with dlsym gets a logging slot that returns 0 (or the fake object for
//     an accessor). Each answer is logged on its first call ("Steam stub: <name> called (...)").
// No callbacks are ever delivered, no network, no achievements / cloud. Off, or with the launcher's Steam mode on
// (steam_bridge.hpp), nothing changes. Register it after the other shims: it replaces the offline shim's answers.
// The folder holding the running .app: the add-ons the game is told of are found from there (tld_addons.hpp).
void set_steam_offline_stub_game_dir(const std::string& dir);
void set_steam_offline_stub_app_id(uint32_t app_id);  // 0 = keep the default (305620, The Long Dark)
size_t register_steam_offline_stub(loader::SymbolResolver& resolver, loader::DyldRuntime& dyld, bool on);

// After the game's images are bound: imports from libsteam_api.dylib bound to the logging trampoline (no stub for
// them), logged as "Steam stub: unknown bound import <name>". Returns their number.
size_t report_steam_offline_stub_unknown(const loader::SymbolResolver& resolver);

}  // namespace machlator::frameworks
