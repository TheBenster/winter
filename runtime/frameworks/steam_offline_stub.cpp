#include "steam_offline_stub.hpp"

#include <atomic>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <set>
#include <string>
#include <fstream>
#include <sstream>
#include <unordered_map>
#include <vector>
#include <utility>

#include "../core/logger.hpp"
#include "../darwin/darwin_abi.hpp"
#include "steam_bridge.hpp"

namespace machlator::frameworks {
namespace {

constexpr const char* kTag = "MLR_STEAMSTUB";
constexpr const char* kLib = "libsteam_api.dylib";
// Steamworks.NET's macOS plugin: steam_api.bundle/Contents/MacOS/<CFBundleExecutable>; some builds name the
// executable "steam_api" rather than libsteam_api.dylib. Both are answered here when the stub is on.
constexpr const char* kBundleExe = "steam_api";

std::atomic<uint32_t> g_app_id{305620};  // The Long Dark
bool g_stub_on = false;
std::string g_game_dir;  // the folder that holds the .app (winter_dlc.txt is looked for there)

// DLC the game is told it owns (ISteamApps::GetDLCCount / BGetDLCDataByIndex). Default: The Long Dark's
// "Tales from the Far Territory" (app 2091330). winter_dlc.txt next to the .app replaces the list (machlator_steam_dlc.txt, the name before 0.4.4, when there is none):
// one "<appid> <name>" per line, '#' starts a comment.
struct Dlc {
    uint32_t app_id;
    std::string name;
};
std::vector<Dlc> g_dlc = {{2091330, "Tales from the Far Territory"}};

void load_dlc_file() {
    if (g_game_dir.empty()) return;
    std::string path = g_game_dir + "/winter_dlc.txt";
    std::ifstream f(path);
    if (!f) {
        path = g_game_dir + "/machlator_steam_dlc.txt";
        f.open(path);
    }
    if (!f) return;
    std::vector<Dlc> list;
    std::string line;
    while (std::getline(f, line)) {
        if (const size_t h = line.find('#'); h != std::string::npos) line.resize(h);
        std::istringstream ss(line);
        uint32_t id = 0;
        if (!(ss >> id) || !id) continue;
        std::string name;
        std::getline(ss >> std::ws, name);
        while (!name.empty() && (name.back() == '\r' || name.back() == ' ')) name.pop_back();
        list.push_back({id, name});
    }
    g_dlc = std::move(list);
    MLR_LOGI(kTag, "Steam stub: DLC list from %s: %zu entr%s", path.c_str(), g_dlc.size(), g_dlc.size() == 1 ? "y" : "ies");
}
constexpr uint64_t kSteamId = 0x0110000100000001ULL;  // an individual account id in the public universe

// --- The one fake interface object ----------------------------------------------------------------------------
// Every accessor answers it. Steamworks.NET passes it back as `self` of the flat calls, which ignore it; a C++
// caller that dispatches through its vtable gets 0 from any slot.
uint64_t vtable_zero(uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t) { return 0; }
void* g_vtable[512];
struct FakeIface {
    void** vtable;
    uint64_t pad[15];
};
FakeIface g_fake{};

void* fake() { return &g_fake; }

void init_fake() {
    for (auto& e : g_vtable) e = reinterpret_cast<void*>(&vtable_zero);
    g_fake.vtable = g_vtable;
}

// First call of each named stub, logged once.
std::mutex g_log_mtx;
std::set<std::string> g_logged;
void once(const char* name, const char* what) {
    std::lock_guard lk(g_log_mtx);
    if (g_logged.insert(name).second) MLR_LOGI(kTag, "Steam stub: %s called (%s)", name, what);
}
void log_iface(const char* fn, const char* version) {
    std::lock_guard lk(g_log_mtx);
    std::string key = std::string(fn) + ":" + (version ? version : "(null)");
    if (g_logged.insert(key).second) {
        MLR_LOGI(kTag, "Steam stub: %s(%s) -> fake interface", fn, version ? version : "(null)");
    }
}

// --- Init / shutdown ------------------------------------------------------------------------------------------
bool s_init() {
    once("SteamAPI_Init", "-> true (offline stub)");
    return true;
}
bool s_init_safe() {
    once("SteamAPI_InitSafe", "-> true (offline stub)");
    return true;
}
// ESteamAPIInitResult SteamAPI_InitFlat(SteamErrMsg*) / SteamInternal_SteamAPI_Init(versions, SteamErrMsg*): 0 = OK.
int32_t s_init_flat(char* err) {
    once("SteamAPI_InitFlat", "-> k_ESteamAPIInitResult_OK");
    if (err) err[0] = 0;
    return 0;
}
int32_t s_internal_init(const char* versions, char* err) {
    once("SteamInternal_SteamAPI_Init", "-> k_ESteamAPIInitResult_OK");
    if (versions) MLR_LOGI(kTag, "Steam stub: interface versions the game expects: %.900s", versions);
    if (err) err[0] = 0;
    return 0;
}
bool s_restart_app(uint32_t appid) {
    MLR_LOGI(kTag, "Steam stub: SteamAPI_RestartAppIfNecessary(%u) -> false", appid);
    return false;
}
bool s_is_running() {
    once("SteamAPI_IsSteamRunning", "-> true");
    return true;
}
void s_void() {}
void s_void1(void*) {}
void s_void2(void*, int) {}
void s_void_ptr_u64(void*, uint64_t) {}
void s_void_pipe(int32_t) {}
int32_t s_one() { return 1; }
bool s_no_callback(int32_t, void*) { return false; }
bool s_no_call_result(int32_t, uint64_t, void*, int32_t, int32_t, bool* failed) {
    if (failed) *failed = true;
    return false;
}
bool s_gs_init(uint32_t, uint16_t, uint16_t, int) { return false; }

// --- Interfaces -----------------------------------------------------------------------------------------------
void* s_create_interface(const char* ver) {
    log_iface("SteamInternal_CreateInterface", ver);
    return fake();
}
void* s_find_user_iface(int32_t, const char* ver) {
    log_iface("SteamInternal_FindOrCreateUserInterface", ver);
    return fake();
}
void* s_find_gs_iface(int32_t, const char* ver) {
    log_iface("SteamInternal_FindOrCreateGameServerInterface", ver);
    return fake();
}
// SteamInternal_ContextInit: { void (*init)(void* ctx); uintptr_t counter; ctx }: the init runs once (it asks for
// the interfaces, all the fake object here) and the context address is returned.
void* s_context_init(void* data) {
    if (!data) return nullptr;
    auto* words = static_cast<uintptr_t*>(data);
    if (words[1] != 1) {
        words[1] = 1;
        if (words[0]) reinterpret_cast<void (*)(void*)>(words[0])(&words[2]);
    }
    return &words[2];
}
void* s_legacy_accessor() { return fake(); }
// ISteamClient::GetISteam*(self, HSteamUser, HSteamPipe, version) and GetISteamUtils(self, pipe, version).
void* s_client_get4(void*, int32_t, int32_t, const char* ver) {
    log_iface("SteamAPI_ISteamClient_GetISteam*", ver);
    return fake();
}
void* s_client_get3(void*, int32_t, const char* ver) {
    log_iface("SteamAPI_ISteamClient_GetISteamUtils", ver);
    return fake();
}
int32_t s_client_pipe(void*) { return 1; }
int32_t s_client_user(void*, int32_t, int32_t* pipe) {
    if (pipe) *pipe = 1;
    return 1;
}

// --- Flat methods the startup path reads ----------------------------------------------------------------------
bool s_true_self(void*) { return true; }
bool s_true_self_u32(void*, uint32_t) { return true; }
bool s_false_self(void*) { return false; }
const char* s_english(void*) { return "english"; }
const char* s_player_name(void*) { return "Player"; }
const char* s_country(void*) { return "US"; }
uint64_t s_steam_id(void*) { return kSteamId; }
uint64_t s_app_owner(void*) { return kSteamId; }
uint32_t s_app_id(void*) { return g_app_id.load(std::memory_order_relaxed); }
uint32_t s_zero_u32_self(void*) { return 0; }
uint8_t s_battery(void*) { return 255; }  // k_unBatteryPowerAC
int32_t s_huser_self(void*) { return 1; }
// ISteamApps::GetCurrentBetaName(self, char* name, int size): no beta branch.
bool s_beta_name(void*, char* buf, int32_t size) {
    if (buf && size > 0) buf[0] = 0;
    return false;
}
// ISteamApps::GetAppInstallDir(self, appid, char* folder, uint32 size): the game's folder is not known here.
uint32_t s_install_dir(void*, uint32_t, char* buf, uint32_t size) {
    if (buf && size > 0) buf[0] = 0;
    return 0;
}

// ISteamApps::GetDLCCount(self) / BGetDLCDataByIndex(self, index, AppId_t* app, bool* available, char* name, int size).
int32_t s_dlc_count(void*) { return static_cast<int32_t>(g_dlc.size()); }
bool s_dlc_by_index(void*, int32_t index, uint32_t* app, bool* available, char* name, int32_t size) {
    if (index < 0 || static_cast<size_t>(index) >= g_dlc.size()) return false;
    const Dlc& d = g_dlc[static_cast<size_t>(index)];
    if (app) *app = d.app_id;
    if (available) *available = true;
    if (name && size > 0) std::snprintf(name, static_cast<size_t>(size), "%s", d.name.c_str());
    MLR_LOGI(kTag, "Steam stub: BGetDLCDataByIndex(%d) -> app %u '%s', available", index, d.app_id, d.name.c_str());
    return true;
}
// ISteamApps::GetDlcDownloadProgress(self, app, uint64* downloaded, uint64* total): nothing downloading.
bool s_dlc_progress(void*, uint32_t, uint64_t* done, uint64_t* total) {
    if (done) *done = 0;
    if (total) *total = 0;
    return false;
}
// ISteamApps::BIsDlcInstalled / BIsSubscribedApp with the id logged once per app.
bool s_app_owned(void*, uint32_t app) {
    static std::mutex m;
    static std::set<uint32_t> seen;
    {
        std::lock_guard lk(m);
        if (seen.insert(app).second) MLR_LOGI(kTag, "Steam stub: app / DLC %u -> owned and installed", app);
    }
    return true;
}
uint64_t s_zero64_self(void*) { return 0; }
void s_void_self(void*) {}
int32_t s_zero_i32_self(void*) { return 0; }

struct Named {
    const char* name;  // C name, registered with '_' in front
    void* fn;
    const char* what;
};

#define F(fn) reinterpret_cast<void*>(&(fn))
const Named kNamed[] = {
    {"SteamAPI_Init", F(s_init), "true"},
    {"SteamAPI_InitSafe", F(s_init_safe), "true"},
    {"SteamAPI_InitFlat", F(s_init_flat), "OK"},
    {"SteamInternal_SteamAPI_Init", F(s_internal_init), "OK"},
    {"SteamAPI_Shutdown", F(s_void), "no-op"},
    {"SteamAPI_IsSteamRunning", F(s_is_running), "true"},
    {"SteamAPI_RestartAppIfNecessary", F(s_restart_app), "false"},
    {"SteamAPI_RunCallbacks", F(s_void), "no-op"},
    {"SteamAPI_ReleaseCurrentThreadMemory", F(s_void), "no-op"},
    {"SteamAPI_SetMiniDumpComment", F(s_void1), "no-op"},
    {"SteamAPI_WriteMiniDump", F(s_void), "no-op"},
    {"SteamAPI_SetTryCatchCallbacks", F(s_void1), "no-op"},
    {"SteamAPI_RegisterCallback", F(s_void2), "no-op"},
    {"SteamAPI_UnregisterCallback", F(s_void1), "no-op"},
    {"SteamAPI_RegisterCallResult", F(s_void_ptr_u64), "no-op"},
    {"SteamAPI_UnregisterCallResult", F(s_void_ptr_u64), "no-op"},
    {"SteamAPI_GetHSteamPipe", F(s_one), "1"},
    {"SteamAPI_GetHSteamUser", F(s_one), "1"},
    {"SteamGameServer_GetHSteamPipe", F(s_one), "1"},
    {"SteamGameServer_GetHSteamUser", F(s_one), "1"},
    {"SteamGameServer_RunCallbacks", F(s_void), "no-op"},
    {"SteamGameServer_Shutdown", F(s_void), "no-op"},
    {"SteamInternal_GameServer_Init", F(s_gs_init), "false"},
    {"SteamAPI_ManualDispatch_Init", F(s_void), "no-op"},
    {"SteamAPI_ManualDispatch_RunFrame", F(s_void_pipe), "no-op"},
    {"SteamAPI_ManualDispatch_GetNextCallback", F(s_no_callback), "no callback"},
    {"SteamAPI_ManualDispatch_FreeLastCallback", F(s_void_pipe), "no-op"},
    {"SteamAPI_ManualDispatch_GetAPICallResult", F(s_no_call_result), "failed"},
    {"SteamInternal_CreateInterface", F(s_create_interface), "fake interface"},
    {"SteamInternal_FindOrCreateUserInterface", F(s_find_user_iface), "fake interface"},
    {"SteamInternal_FindOrCreateGameServerInterface", F(s_find_gs_iface), "fake interface"},
    {"SteamInternal_ContextInit", F(s_context_init), "context"},
    {"SteamClient", F(s_legacy_accessor), "fake interface"},
    {"SteamUser", F(s_legacy_accessor), "fake interface"},
    {"SteamApps", F(s_legacy_accessor), "fake interface"},
    {"SteamUtils", F(s_legacy_accessor), "fake interface"},
    {"SteamFriends", F(s_legacy_accessor), "fake interface"},
    {"SteamUserStats", F(s_legacy_accessor), "fake interface"},
    {"SteamRemoteStorage", F(s_legacy_accessor), "fake interface"},
    {"SteamAPI_ISteamClient_CreateSteamPipe", F(s_client_pipe), "1"},
    {"SteamAPI_ISteamClient_ConnectToGlobalUser", F(s_huser_self), "1"},
    {"SteamAPI_ISteamClient_CreateLocalUser", F(s_client_user), "1"},
    {"SteamAPI_ISteamClient_GetISteamUser", F(s_client_get4), "fake interface"},
    {"SteamAPI_ISteamClient_GetISteamApps", F(s_client_get4), "fake interface"},
    {"SteamAPI_ISteamClient_GetISteamFriends", F(s_client_get4), "fake interface"},
    {"SteamAPI_ISteamClient_GetISteamUserStats", F(s_client_get4), "fake interface"},
    {"SteamAPI_ISteamClient_GetISteamRemoteStorage", F(s_client_get4), "fake interface"},
    {"SteamAPI_ISteamClient_GetISteamUtils", F(s_client_get3), "fake interface"},
    {"SteamAPI_ISteamApps_BIsSubscribed", F(s_true_self), "true"},
    {"SteamAPI_ISteamApps_BIsSubscribedApp", F(s_app_owned), "true"},
    {"SteamAPI_ISteamApps_BIsAppInstalled", F(s_app_owned), "true"},
    {"SteamAPI_ISteamApps_BIsDlcInstalled", F(s_app_owned), "true"},
    {"SteamAPI_ISteamApps_GetDLCCount", F(s_dlc_count), "DLC list size"},
    {"SteamAPI_ISteamApps_BGetDLCDataByIndex", F(s_dlc_by_index), "DLC list entry"},
    {"SteamAPI_ISteamApps_GetDlcDownloadProgress", F(s_dlc_progress), "none"},
    {"SteamAPI_ISteamApps_InstallDLC", F(s_void_ptr_u64), "no-op"},
    {"SteamAPI_ISteamApps_UninstallDLC", F(s_void_ptr_u64), "no-op"},
    // Steam Input stays off: the game then reads pads itself (IOKit HID / GameController, Machlator's virtual pad).
    {"SteamAPI_ISteamInput_Init", F(s_false_self), "false: the game reads pads through HID"},
    {"SteamAPI_ISteamInput_Shutdown", F(s_true_self), "true"},
    {"SteamAPI_ISteamInput_RunFrame", F(s_void_self), "no-op"},
    {"SteamAPI_ISteamInput_GetConnectedControllers", F(s_zero_i32_self), "0 controllers"},
    {"SteamAPI_ISteamInput_GetActionSetHandle", F(s_zero64_self), "0"},
    {"SteamAPI_ISteamInput_GetDigitalActionHandle", F(s_zero64_self), "0"},
    {"SteamAPI_ISteamInput_GetAnalogActionHandle", F(s_zero64_self), "0"},
    {"SteamAPI_ISteamController_Init", F(s_false_self), "false"},
    {"SteamAPI_ISteamController_GetConnectedControllers", F(s_zero_i32_self), "0 controllers"},
    // Stats are never received (no callbacks): false tells the game not to wait for them.
    {"SteamAPI_ISteamUserStats_RequestCurrentStats", F(s_false_self), "false (no stats offline)"},
    {"SteamAPI_ISteamApps_BIsLowViolence", F(s_false_self), "false"},
    {"SteamAPI_ISteamApps_BIsCybercafe", F(s_false_self), "false"},
    {"SteamAPI_ISteamApps_BIsVACBanned", F(s_false_self), "false"},
    {"SteamAPI_ISteamApps_BIsSubscribedFromFreeWeekend", F(s_false_self), "false"},
    {"SteamAPI_ISteamApps_BIsSubscribedFromFamilySharing", F(s_false_self), "false"},
    {"SteamAPI_ISteamApps_GetCurrentGameLanguage", F(s_english), "english"},
    {"SteamAPI_ISteamApps_GetAvailableGameLanguages", F(s_english), "english"},
    {"SteamAPI_ISteamApps_GetAppOwner", F(s_app_owner), "steam id"},
    {"SteamAPI_ISteamApps_GetAppBuildId", F(s_zero_u32_self), "0"},
    {"SteamAPI_ISteamApps_GetCurrentBetaName", F(s_beta_name), "no beta"},
    {"SteamAPI_ISteamApps_GetAppInstallDir", F(s_install_dir), "empty"},
    {"SteamAPI_ISteamUser_BLoggedOn", F(s_true_self), "true"},
    {"SteamAPI_ISteamUser_GetSteamID", F(s_steam_id), "steam id"},
    {"SteamAPI_ISteamUser_GetHSteamUser", F(s_huser_self), "1"},
    {"SteamAPI_ISteamFriends_GetPersonaName", F(s_player_name), "\"Player\""},
    {"SteamAPI_ISteamUtils_GetAppID", F(s_app_id), "app id"},
    {"SteamAPI_ISteamUtils_GetSteamUILanguage", F(s_english), "english"},
    {"SteamAPI_ISteamUtils_GetIPCountry", F(s_country), "US"},
    {"SteamAPI_ISteamUtils_IsOverlayEnabled", F(s_false_self), "false"},
    {"SteamAPI_ISteamUtils_IsSteamInBigPictureMode", F(s_false_self), "false"},
    {"SteamAPI_ISteamUtils_IsSteamRunningOnSteamDeck", F(s_false_self), "false"},
    {"SteamAPI_ISteamUtils_GetSecondsSinceAppActive", F(s_zero_u32_self), "0"},
    {"SteamAPI_ISteamUtils_GetCurrentBatteryPower", F(s_battery), "AC"},
    {"SteamAPI_ISteamRemoteStorage_IsCloudEnabledForAccount", F(s_false_self), "false"},
    {"SteamAPI_ISteamRemoteStorage_IsCloudEnabledForApp", F(s_false_self), "false"},
};
#undef F
constexpr size_t kNamedCount = sizeof(kNamed) / sizeof(kNamed[0]);

// Each named stub logs its first call through a thin per-index wrapper (the functions above have their own
// signatures; the wrapper only forwards x0..x7 and returns x0, which is what every one of them uses on arm64).
template <size_t I>
uint64_t named_entry(uint64_t a0, uint64_t a1, uint64_t a2, uint64_t a3, uint64_t a4, uint64_t a5, uint64_t a6,
                     uint64_t a7) {
    once(kNamed[I].name, kNamed[I].what);
    using Fn = uint64_t (*)(uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t);
    return reinterpret_cast<Fn>(kNamed[I].fn)(a0, a1, a2, a3, a4, a5, a6, a7);
}
template <size_t... I>
void named_entries(void** out, std::index_sequence<I...>) {
    void* const fns[] = {reinterpret_cast<void*>(&named_entry<I>)...};
    for (size_t i = 0; i < sizeof...(I); ++i) out[i] = fns[i];
}
void* g_named_entry[kNamedCount];

// --- Any other Steam name looked up with dlsym: a logging slot ------------------------------------------------
// Steamworks.NET binds a few hundred flat functions lazily; each unknown name gets its own slot, which logs the name
// on its first call and returns 0 (false / null / k_EResultFail-free zero), or the fake object for an accessor
// (SteamAPI_Steam<Iface>_vNNN, SteamAPI_SteamGameServer<Iface>_vNNN). A float return is not zeroed (s0 untouched).
constexpr size_t kSlots = 1024;
std::string g_slot_name[kSlots];
uint64_t g_slot_ret[kSlots];
std::atomic<bool> g_slot_called[kSlots];
std::unordered_map<std::string, size_t> g_slot_by_name;
std::mutex g_slot_mtx;
size_t g_slot_next = 0;

template <size_t I>
uint64_t slot_entry(uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t) {
    if (!g_slot_called[I].exchange(true, std::memory_order_relaxed)) {
        MLR_LOGW(kTag, "Steam stub: generic %s called (%s)", g_slot_name[I].c_str(),
                 g_slot_ret[I] ? "fake interface" : "returns 0");
    }
    return g_slot_ret[I];
}
template <size_t... I>
void slot_entries(void** out, std::index_sequence<I...>) {
    void* const fns[] = {reinterpret_cast<void*>(&slot_entry<I>)...};
    for (size_t i = 0; i < sizeof...(I); ++i) out[i] = fns[i];
}
void* g_slot_entry[kSlots];

bool starts_with(const char* s, const char* p) { return std::strncmp(s, p, std::strlen(p)) == 0; }

// SteamAPI_SteamApps_v008, SteamAPI_SteamGameServerStats_v001, SteamAPI_SteamNetworkingUtils_SteamAPI_v004 ...
bool is_accessor(const char* n) {
    // ISteamClient::GetISteam<Iface>(self, user, pipe, version) / GetISteamGenericInterface: old Steamworks.NET
    // (CSteamAPIContext.Init, SteamClient020) asks every interface this way and fails Init on the first null.
    if (starts_with(n, "SteamAPI_ISteamClient_GetISteam")) return true;
    if (starts_with(n, "SteamAPI_ISteamGameServer") && std::strstr(n, "_GetISteam")) return true;
    if (!starts_with(n, "SteamAPI_Steam")) return false;
    const char* v = std::strstr(n, "_v");
    if (!v) return false;
    v += 2;
    if (!std::isdigit(static_cast<unsigned char>(*v))) return false;
    while (std::isdigit(static_cast<unsigned char>(*v))) ++v;
    return *v == 0;
}

bool is_steam_name(const char* n) {
    return starts_with(n, "SteamAPI_") || starts_with(n, "SteamInternal_") || starts_with(n, "SteamGameServer") ||
           starts_with(n, "SteamClient") || starts_with(n, "Steam_");
}

void* dlsym_fallback(const char* symbol) {
    if (!symbol) return nullptr;
    const char* n = symbol[0] == '_' ? symbol + 1 : symbol;
    if (!is_steam_name(n)) return nullptr;
    std::lock_guard lk(g_slot_mtx);
    if (auto it = g_slot_by_name.find(n); it != g_slot_by_name.end()) return g_slot_entry[it->second];
    if (g_slot_next >= kSlots) {
        MLR_LOGE(kTag, "Steam stub: out of generic slots, %s stays unresolved", n);
        return nullptr;
    }
    const size_t i = g_slot_next++;
    g_slot_name[i] = n;
    g_slot_ret[i] = is_accessor(n) ? reinterpret_cast<uint64_t>(fake()) : 0;
    g_slot_by_name.emplace(n, i);
    MLR_LOGI(kTag, "Steam stub: dlsym('%s') -> generic slot %zu (%s)", n, i,
             g_slot_ret[i] ? "fake interface" : "returns 0");
    return g_slot_entry[i];
}

}  // namespace

void set_steam_offline_stub_game_dir(const std::string& dir) { g_game_dir = dir; }

void set_steam_offline_stub_app_id(uint32_t app_id) {
    if (app_id) g_app_id.store(app_id, std::memory_order_relaxed);
}

size_t register_steam_offline_stub(loader::SymbolResolver& resolver, loader::DyldRuntime& dyld, bool on) {
    if (!on) {
        MLR_LOGI(kTag, "Steam offline stub off: the offline Steam shim (no Steam client) or the Steam mode answers");
        return 0;
    }
    if (steam_bridge_enabled()) {
        MLR_LOGI(kTag, "Steam offline stub not used: the launcher's Steam mode is on (Valve's client answers)");
        return 0;
    }
    if (const char* env = std::getenv("SteamAppId")) set_steam_offline_stub_app_id(static_cast<uint32_t>(std::strtoul(env, nullptr, 10)));
    g_stub_on = true;
    load_dlc_file();
    init_fake();
    named_entries(g_named_entry, std::make_index_sequence<kNamedCount>{});
    slot_entries(g_slot_entry, std::make_index_sequence<kSlots>{});
    dyld.add_host_provided_dylib(kLib);
    dyld.add_host_provided_dylib(kBundleExe);
    for (size_t i = 0; i < kNamedCount; ++i) {
        const std::string name = std::string("_") + kNamed[i].name;
        resolver.register_host_library_symbol(kLib, name, g_named_entry[i]);
        resolver.register_host_library_symbol(kBundleExe, name, g_named_entry[i]);
    }
    darwin::set_dlsym_host_fallback(&dlsym_fallback);
    MLR_LOGI(kTag, "Steam offline stub on (%zu named symbols + %zu generic slots) for %s / %s: SteamAPI_Init -> true, "
             "interfaces -> one fake object, app id %u; no callbacks, no network", kNamedCount, kSlots, kLib,
             kBundleExe, g_app_id.load());
    for (const Dlc& d : g_dlc) MLR_LOGI(kTag, "Steam stub: DLC %u '%s' reported as owned", d.app_id, d.name.c_str());
    return kNamedCount;
}

size_t report_steam_offline_stub_unknown(const loader::SymbolResolver& resolver) {
    if (!g_stub_on) return 0;
    size_t n = 0;
    for (const char* lib : {kLib, kBundleExe}) {
        const std::string prefix = std::string(lib) + ":";
        for (const auto& s : resolver.unresolved_log()) {
            if (s.rfind(prefix, 0) != 0) continue;
            MLR_LOGW(kTag, "Steam stub: unknown bound import %s (logging trampoline, answers 0)",
                     s.c_str() + prefix.size());
            ++n;
        }
    }
    return n;
}

}  // namespace machlator::frameworks
