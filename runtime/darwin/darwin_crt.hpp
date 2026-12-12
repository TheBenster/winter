#pragma once

#include <string>
#include <vector>

#include "../loader/dyld_compat.hpp"
#include "../loader/symbol_resolver.hpp"

namespace machlator::darwin {

// Registers all Darwin libSystem.B.dylib & libc++.1.dylib compatibility symbols
// into the Mach-O SymbolResolver.
void register_darwin_symbols(
    loader::SymbolResolver& resolver,
    loader::DyldRuntime* dyld,
    const std::string& executable_path);

// The game's exit(): what it registered with atexit / __cxa_atexit is kept here, apart from the host C library's list,
// because the process also holds this runtime, the app and the Vulkan driver, whose threads go on running. The host's
// exit() would destroy their static objects under them (Valheim, log 20261210_212527: exit(0) ended in "FORTIFY:
// pthread_mutex_lock called on a destroyed mutex" and SIGABRT on ten threads). guest_exit runs the game's handlers, last
// registered first, flushes stdio, calls the hook and ends the process with _exit.
int guest_cxa_atexit(void (*func)(void*), void* arg, void* dso_handle);
[[noreturn]] void guest_exit(int code);
// exec: the old program's handlers do not run and are gone, as on macOS.
void forget_guest_exit_handlers();
// Fork diagnostics: a sampled profile of the game's heap (malloc family and malloc zones; one allocation per 256 KiB
// allocated on each thread), logged every 15 s as the call sites that hold the most sampled live bytes. On with a
// marker file "machlator_heap_prof" next to the .app (game_runner). heap_prof_alloc / heap_prof_free: the hooks, for
// allocators outside darwin_crt.cpp.
void set_heap_profile(bool on);
bool heap_profile_on();
void heap_prof_alloc(void* p, size_t n);
void heap_prof_free(void* p);
// Called right before the process ends (the runner puts the GPU's power settings back there).
void set_process_end_hook(void (*hook)());
// A macOS program the game asked to start in its place before it quits (fork addition, 2026-12-12). The Long Dark's
// Utils.QuitAndRunApplication runs "open <...>.app --args ..." with fork + execvp P/Invoked from "libc", then quits:
// its menu starts WINTERMUTE (a separate .app) this way. darwin_dlsym answers those two calls for the handle of the
// bare name "libc": fork returns 0 and the "child" execvp records the bundle; commit_app_launch, at the end of the
// process, hands it to the sink (the Android app starts that bundle as a new game run).
using AppLaunchSink = bool (*)(const std::string& bundle, const std::vector<std::string>& args);
void set_app_launch_sink(AppLaunchSink sink);
void commit_app_launch();

}  // namespace machlator::darwin
