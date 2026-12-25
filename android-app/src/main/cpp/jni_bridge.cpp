#include <android/native_window_jni.h>
#include <jni.h>
#include <pthread.h>

#include <algorithm>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>

#include "core/device_info.hpp"
#include "core/logger.hpp"
#include "darwin/darwin_crt.hpp"
#include "frameworks/frameworks_core.hpp"
#include "frameworks/host_net.hpp"
#include "game/game_runner.hpp"
#include "graphics/framegen/lsfg_host.hpp"  // set_display_hz
#include "graphics/metal/compile_governor.hpp"
#include "graphics/metal/metal_api.hpp"
#include "graphics/vulkan/gpu_turbo.hpp"
#include "graphics/vulkan/perf_hint.hpp"
#include "graphics/vulkan/vk_context.hpp"

#include <vector>

namespace {

std::string jstring_to_std(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* utf = env->GetStringUTFChars(s, nullptr);
    if (!utf) return {};
    std::string out(utf);
    env->ReleaseStringUTFChars(s, utf);
    return out;
}

// What answers the game's Discord and Steam libraries (before nativeRunGame).
bool g_discord_stub = true;
bool g_steam_offline_stub = false;
// The rumble motors for CoreHaptics: MachlatorJni.vibrate(left, right, durationMs), called from the runtime's haptics
// mixer thread (attached to the VM once; that thread lives as long as the process).
JavaVM* g_vm = nullptr;
jclass g_jni_class = nullptr;
jmethodID g_vibrate = nullptr;

// Attaches the calling thread to the VM under the name it already has. ART renames an attached thread to the name
// in JavaVMAttachArgs (or to "Thread-N" without one), and the kernel name stays after the detach. Until 0.2.60 the
// network bridge attached as "mlr-net": the game thread that made the first SecTrust call (Resident Evil Village's
// GameThread, log machlator_20261209_161635) was named mlr-net for the rest of the run, so the CPU reports blamed the
// network for the game's own work (41% of a core) and ADPF lost the thread it hints by the name GameThread.
jint attach_keeping_name(JNIEnv** env) {
    char name[16] = {};
    if (::pthread_getname_np(::pthread_self(), name, sizeof(name)) != 0) name[0] = 0;
    JavaVMAttachArgs args{JNI_VERSION_1_6, name[0] ? name : nullptr, nullptr};
    const jint r = g_vm->AttachCurrentThread(env, &args);
    // ART may still have renamed it (an empty name, or a VM that names attached threads itself): put it back.
    if (r == JNI_OK && name[0]) {
        char now[16] = {};
        if (::pthread_getname_np(::pthread_self(), now, sizeof(now)) == 0 && std::strcmp(now, name) != 0) {
            ::pthread_setname_np(::pthread_self(), name);
        }
    }
    return r;
}

// A thread attached here for good (the haptics caller, called often) is detached when it exits: ART aborts the
// process when an attached thread ends without DetachCurrentThread. Until 2026-12-09 only the mixer thread was
// expected here, but any game thread that plays a haptic pattern reaches this.
void detach_at_thread_exit(void*) {
    if (g_vm) g_vm->DetachCurrentThread();
}
bool attach_until_thread_exit(JNIEnv** env) {
    static pthread_key_t s_key;
    static const bool s_key_ok = ::pthread_key_create(&s_key, &detach_at_thread_exit) == 0;
    if (!s_key_ok) return false;  // never stay attached without a way to detach
    if (attach_keeping_name(env) != JNI_OK) return false;
    ::pthread_setspecific(s_key, reinterpret_cast<void*>(1));  // non-null: the destructor runs at thread exit
    return true;
}

void haptics_to_vibrator(int left, int right, int duration_ms) {
    if (!g_vm || !g_jni_class || !g_vibrate) return;
    JNIEnv* env = nullptr;
    if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (!attach_until_thread_exit(&env)) return;
    }
    env->CallStaticVoidMethod(g_jni_class, g_vibrate, static_cast<jint>(left), static_cast<jint>(right),
                              static_cast<jint>(duration_ms));
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// A link the game asks the system to open (-[NSWorkspace openURL:]) -> MachlatorJni.openUrl(url): the phone's browser.
// Called on whatever game thread asked; a thread that is not attached to the VM is attached for the call and detached
// after it (an attached thread may not exit).
jmethodID g_open_url = nullptr;

bool open_url_in_browser(const char* url);  // below: it needs run_on_jni_stack

// --- The game's network (runtime/frameworks/host_net.hpp) -> HostNet.kt ---------------------------------------------
// Called on the runtime's connection threads and on the game's own network threads (SecTrust): a thread that is not
// attached to the VM is attached for the call and detached after it (an attached thread may not exit).
jclass g_hostnet_cls = nullptr;
jmethodID g_hostnet_perform = nullptr;
jmethodID g_hostnet_verify = nullptr;
jfieldID g_res_status = nullptr, g_res_url = nullptr, g_res_names = nullptr, g_res_values = nullptr,
         g_res_body = nullptr, g_res_error = nullptr, g_res_message = nullptr;

class VmThread {
public:
    VmThread() {
        if (!g_vm) return;
        if (g_vm->GetEnv(reinterpret_cast<void**>(&env_), JNI_VERSION_1_6) == JNI_OK) return;
        // Under the thread's own name: a game thread must not come out of a network call renamed (attach_keeping_name).
        if (attach_keeping_name(&env_) == JNI_OK) {
            attached_ = true;
        } else {
            env_ = nullptr;
        }
    }
    ~VmThread() {
        if (attached_) g_vm->DetachCurrentThread();
    }
    JNIEnv* env() const { return env_; }

private:
    JNIEnv* env_ = nullptr;
    bool attached_ = false;
};

jbyteArray to_bytes(JNIEnv* env, const void* p, size_t n) {
    jbyteArray a = env->NewByteArray(static_cast<jsize>(n));
    if (a && n) env->SetByteArrayRegion(a, 0, static_cast<jsize>(n), static_cast<const jbyte*>(p));
    return a;
}
jbyteArray to_bytes(JNIEnv* env, const std::string& s) { return to_bytes(env, s.data(), s.size()); }
jobjectArray to_byte_arrays(JNIEnv* env, const std::vector<std::vector<uint8_t>>& list) {
    jclass ba = env->FindClass("[B");
    jobjectArray a = env->NewObjectArray(static_cast<jsize>(list.size()), ba, nullptr);
    for (size_t i = 0; a && i < list.size(); ++i) {
        jbyteArray b = to_bytes(env, list[i].data(), list[i].size());
        env->SetObjectArrayElement(a, static_cast<jsize>(i), b);
        env->DeleteLocalRef(b);
    }
    return a;
}
std::string string_field(JNIEnv* env, jobject o, jfieldID f) {
    auto s = static_cast<jstring>(env->GetObjectField(o, f));
    std::string out = jstring_to_std(env, s);
    if (s) env->DeleteLocalRef(s);
    return out;
}

bool on_pthread_stack() {
    pthread_attr_t attr;
    if (::pthread_getattr_np(::pthread_self(), &attr) != 0) return false;
    void* base = nullptr;
    size_t size = 0;
    const int rc = ::pthread_attr_getstack(&attr, &base, &size);
    ::pthread_attr_destroy(&attr);
    if (rc != 0 || !base || size <= (128u << 10)) return false;
    const uintptr_t sp = reinterpret_cast<uintptr_t>(__builtin_frame_address(0));
    const uintptr_t lo = reinterpret_cast<uintptr_t>(base);
    return sp >= lo + (128u << 10) && sp < lo + size;
}

// Guest main() runs on an mmap'd 64 MiB stack (mlr_call_on_stack), outside the JVM thread's OS stack bounds.
// Calling into ART directly from that stack triggers an immediate StackOverflowError before Kotlin's try/catch runs.
template <typename Fn>
void run_on_jni_stack(Fn&& fn) {
    if (on_pthread_stack()) {
        fn();
        return;
    }
    std::thread([&] { fn(); }).join();
}

std::string take_jni_exception(JNIEnv* env) {
    jthrowable exc = env->ExceptionOccurred();
    if (!exc) return {};
    env->ExceptionClear();
    jclass cls = env->GetObjectClass(exc);
    jmethodID mid = cls ? env->GetMethodID(cls, "toString", "()Ljava/lang/String;") : nullptr;
    auto msg = mid ? static_cast<jstring>(env->CallObjectMethod(exc, mid)) : nullptr;
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        msg = nullptr;
    }
    std::string out = msg ? jstring_to_std(env, msg) : std::string();
    if (msg) env->DeleteLocalRef(msg);
    if (cls) env->DeleteLocalRef(cls);
    env->DeleteLocalRef(exc);
    return out;
}

// The game's main thread runs on the runtime's own stack, where a call into ART fails at once (run_on_jni_stack):
// until 0.3.8 a link opened from there did nothing, and the reason was not logged.
bool open_url_in_browser(const char* url) {
    if (!g_vm || !g_jni_class || !g_open_url || !url) return false;
    bool ok = false;
    run_on_jni_stack([&] {
        VmThread vm;
        JNIEnv* env = vm.env();
        if (!env) return;
        if (jstring s = env->NewStringUTF(url)) {
            ok = env->CallStaticBooleanMethod(g_jni_class, g_open_url, s) == JNI_TRUE;
            if (!env->ExceptionCheck()) env->DeleteLocalRef(s);
        }
        if (env->ExceptionCheck()) {
            const std::string exc = take_jni_exception(env);
            MLR_LOGW("MLR_FW", "openURL: exception: %s", exc.c_str());
            ok = false;
        }
    });
    return ok;
}

// A macOS program the game asked to start in its place (darwin::commit_app_launch, at the end of the game's process)
// -> MachlatorJni.launchApp(bundle, args): the app starts that bundle as the next game run (fork addition, 2026-12-12).
jmethodID g_launch_app = nullptr;
bool launch_app_after_exit(const std::string& bundle, const std::vector<std::string>& args) {
    if (!g_vm || !g_jni_class || !g_launch_app) return false;
    bool ok = false;
    run_on_jni_stack([&] {
        VmThread vm;
        JNIEnv* env = vm.env();
        if (!env || env->PushLocalFrame(16 + static_cast<jint>(args.size())) != 0) return;
        jclass str_cls = env->FindClass("java/lang/String");
        jobjectArray arr = str_cls ? env->NewObjectArray(static_cast<jsize>(args.size()), str_cls, nullptr) : nullptr;
        for (size_t i = 0; arr && i < args.size(); ++i) {
            env->SetObjectArrayElement(arr, static_cast<jsize>(i), env->NewStringUTF(args[i].c_str()));
        }
        jstring b = env->NewStringUTF(bundle.c_str());
        if (arr && b) ok = env->CallStaticBooleanMethod(g_jni_class, g_launch_app, b, arr) == JNI_TRUE;
        if (env->ExceptionCheck()) {
            const std::string exc = take_jni_exception(env);
            MLR_LOGW("MLR_FW", "launchApp: exception: %s", exc.c_str());
            ok = false;
        }
        env->PopLocalFrame(nullptr);
    });
    return ok;
}

void host_http_impl(const machlator::frameworks::HostHttpRequest& req, machlator::frameworks::HostHttpResponse& resp) {
    VmThread vm;
    JNIEnv* env = vm.env();
    if (!env || !g_hostnet_perform) {
        resp.error = -1009;
        resp.message = "the network bridge is not available";
        return;
    }
    if (env->PushLocalFrame(64) != 0) {
        env->ExceptionClear();
        resp.error = -1;
        resp.message = "out of JNI references";
        return;
    }
    std::vector<std::vector<uint8_t>> names, values;
    for (const auto& [k, v] : req.headers) {
        names.emplace_back(k.begin(), k.end());
        values.emplace_back(v.begin(), v.end());
    }
    jobject r = env->CallStaticObjectMethod(
        g_hostnet_cls, g_hostnet_perform, to_bytes(env, req.method), to_bytes(env, req.url), to_byte_arrays(env, names),
        to_byte_arrays(env, values), req.body.empty() ? nullptr : to_bytes(env, req.body.data(), req.body.size()),
        static_cast<jint>(req.timeout_ms));
    if (env->ExceptionCheck() || !r) {
        const std::string exc = take_jni_exception(env);
        if (!exc.empty()) MLR_LOGW("MLR_NET", "HostNet.perform exception: %s", exc.c_str());
        resp.error = -1;
        resp.message = exc.empty() ? "the network bridge failed" : exc;
        env->PopLocalFrame(nullptr);
        return;
    }
    resp.status = env->GetIntField(r, g_res_status);
    resp.error = env->GetIntField(r, g_res_error);
    resp.url = string_field(env, r, g_res_url);
    resp.message = string_field(env, r, g_res_message);
    auto hn = static_cast<jobjectArray>(env->GetObjectField(r, g_res_names));
    auto hv = static_cast<jobjectArray>(env->GetObjectField(r, g_res_values));
    const jsize count = hn && hv ? std::min(env->GetArrayLength(hn), env->GetArrayLength(hv)) : 0;
    for (jsize i = 0; i < count; ++i) {
        auto k = static_cast<jstring>(env->GetObjectArrayElement(hn, i));
        auto v = static_cast<jstring>(env->GetObjectArrayElement(hv, i));
        resp.headers.emplace_back(jstring_to_std(env, k), jstring_to_std(env, v));
        env->DeleteLocalRef(k);
        env->DeleteLocalRef(v);
    }
    if (auto body = static_cast<jbyteArray>(env->GetObjectField(r, g_res_body))) {
        const jsize n = env->GetArrayLength(body);
        resp.body.resize(static_cast<size_t>(n));
        if (n) env->GetByteArrayRegion(body, 0, n, reinterpret_cast<jbyte*>(resp.body.data()));
    }
    env->PopLocalFrame(nullptr);
}

void host_http(const machlator::frameworks::HostHttpRequest& req, machlator::frameworks::HostHttpResponse& resp) {
    run_on_jni_stack([&] { host_http_impl(req, resp); });
}

bool host_trust_impl(const machlator::frameworks::HostTrustQuery& q, std::string& why) {
    VmThread vm;
    JNIEnv* env = vm.env();
    if (!env || !g_hostnet_verify) {
        why = "the certificate check bridge is not available";
        return false;
    }
    if (env->PushLocalFrame(32) != 0) {
        env->ExceptionClear();
        why = "out of JNI references";
        return false;
    }
    auto r = static_cast<jstring>(env->CallStaticObjectMethod(
        g_hostnet_cls, g_hostnet_verify, to_byte_arrays(env, q.chain), to_bytes(env, q.host),
        to_byte_arrays(env, q.anchors), static_cast<jboolean>(q.anchors_only)));
    bool ok = false;
    if (env->ExceptionCheck()) {
        const std::string exc = take_jni_exception(env);
        if (!exc.empty()) MLR_LOGW("MLR_NET", "HostNet.verifyChain exception: %s", exc.c_str());
        why = exc.empty() ? "the certificate check failed" : exc;
    } else if (r) {
        why = jstring_to_std(env, r);
        if (!why.empty() && why[0] == '+') {  // trusted: "+<leaf subject> | issued by <issuer> | root <anchor>"
            why.erase(0, 1);
            ok = true;
        }
    } else {
        why = "trusted";
        ok = true;
    }
    env->PopLocalFrame(nullptr);
    return ok;
}

bool host_trust(const machlator::frameworks::HostTrustQuery& q, std::string& why) {
    bool ok = false;
    run_on_jni_stack([&] { ok = host_trust_impl(q, why); });
    return ok;
}

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetHostNet(JNIEnv* env, jclass /*clazz*/, jboolean on) {
    if (on != JNI_TRUE) {
        machlator::frameworks::set_host_net(nullptr, nullptr);
        return;
    }
    if (!g_vm) env->GetJavaVM(&g_vm);
    if (!g_hostnet_cls) {
        // Looked up here, on a thread of the app's class loader: threads attached later see only the system classes.
        jclass c = env->FindClass("com/K1rAQu/Machlator/HostNet");
        jclass rc = env->FindClass("com/K1rAQu/Machlator/HostNet$Result");
        if (c && rc) {
            g_hostnet_perform = env->GetStaticMethodID(
                c, "perform", "([B[B[[B[[B[BI)Lcom/K1rAQu/Machlator/HostNet$Result;");
            g_hostnet_verify = env->GetStaticMethodID(c, "verifyChain", "([[B[B[[BZ)Ljava/lang/String;");
            g_res_status = env->GetFieldID(rc, "status", "I");
            g_res_url = env->GetFieldID(rc, "url", "Ljava/lang/String;");
            g_res_names = env->GetFieldID(rc, "names", "[Ljava/lang/String;");
            g_res_values = env->GetFieldID(rc, "values", "[Ljava/lang/String;");
            g_res_body = env->GetFieldID(rc, "body", "[B");
            g_res_error = env->GetFieldID(rc, "error", "I");
            g_res_message = env->GetFieldID(rc, "message", "Ljava/lang/String;");
        }
        if (env->ExceptionCheck() || !g_hostnet_perform || !g_hostnet_verify || !g_res_message) {
            env->ExceptionClear();
            g_hostnet_perform = nullptr;
            g_hostnet_verify = nullptr;
            MLR_LOGE("MLR_NET", "HostNet not found: the game gets no network");
            machlator::frameworks::set_host_net(nullptr, nullptr);
            return;
        }
        g_hostnet_cls = static_cast<jclass>(env->NewGlobalRef(c));
    }
    machlator::frameworks::set_host_net(&host_http, &host_trust);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetDiscordStub(JNIEnv* /*env*/, jclass /*clazz*/, jboolean on) {
    g_discord_stub = (on == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetSteamOfflineStub(JNIEnv* /*env*/, jclass /*clazz*/, jboolean on) {
    g_steam_offline_stub = (on == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetVibrator(JNIEnv* env, jclass clazz, jboolean present) {
    if (present != JNI_TRUE) {
        machlator::frameworks::set_haptics_sink(nullptr);
        return;
    }
    if (!g_vm) env->GetJavaVM(&g_vm);
    if (!g_jni_class) g_jni_class = static_cast<jclass>(env->NewGlobalRef(clazz));
    if (!g_vibrate) g_vibrate = env->GetStaticMethodID(g_jni_class, "vibrate", "(III)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    machlator::frameworks::set_haptics_sink(g_vibrate ? &haptics_to_vibrator : nullptr);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetUrlOpener(JNIEnv* env, jclass clazz, jboolean present) {
    if (present != JNI_TRUE) {
        machlator::frameworks::set_open_url_sink(nullptr);
        return;
    }
    if (!g_vm) env->GetJavaVM(&g_vm);
    if (!g_jni_class) g_jni_class = static_cast<jclass>(env->NewGlobalRef(clazz));
    if (!g_open_url) g_open_url = env->GetStaticMethodID(g_jni_class, "openUrl", "(Ljava/lang/String;)Z");
    if (env->ExceptionCheck()) env->ExceptionClear();
    machlator::frameworks::set_open_url_sink(g_open_url ? &open_url_in_browser : nullptr);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetAppLauncher(JNIEnv* env, jclass clazz, jboolean present) {
    if (present != JNI_TRUE) {
        machlator::darwin::set_app_launch_sink(nullptr);
        return;
    }
    if (!g_vm) env->GetJavaVM(&g_vm);
    if (!g_jni_class) g_jni_class = static_cast<jclass>(env->NewGlobalRef(clazz));
    if (!g_launch_app) g_launch_app = env->GetStaticMethodID(g_jni_class, "launchApp", "(Ljava/lang/String;[Ljava/lang/String;)Z");
    if (env->ExceptionCheck()) env->ExceptionClear();
    machlator::darwin::set_app_launch_sink(g_launch_app ? &launch_app_after_exit : nullptr);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeRunGame(
    JNIEnv* env,
    jclass /*clazz*/,
    jobject surface,
    jint width,
    jint height,
    jstring game_root,
    jstring data_dir,
    jstring log_path,
    jstring vk_driver_dir,
    jstring vk_driver_lib,
    jint gpu_turbo,
    jfloat display_hz,
    jstring app_bundle_dir,
    jstring exe_path,
    jstring bundle_id) {
    ANativeWindow* window = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;

    machlator::game::RunnerConfig cfg;
    cfg.app_bundle_dir = jstring_to_std(env, app_bundle_dir);
    cfg.exe_path = jstring_to_std(env, exe_path);
    cfg.bundle_id = jstring_to_std(env, bundle_id);
    cfg.game_root = jstring_to_std(env, game_root);
    cfg.data_dir = jstring_to_std(env, data_dir);
    cfg.log_file_path = jstring_to_std(env, log_path);
    cfg.window = window;
    cfg.width = width > 0 ? static_cast<uint32_t>(width) : 1920;
    cfg.height = height > 0 ? static_cast<uint32_t>(height) : 1080;
    cfg.redirect_stdio_to_log = true;
    cfg.vk_driver_dir = jstring_to_std(env, vk_driver_dir);
    cfg.vk_driver_lib = jstring_to_std(env, vk_driver_lib);
    cfg.gpu_turbo = (gpu_turbo >= machlator::gfx::vk::kGpuTurboOff && gpu_turbo <= machlator::gfx::vk::kGpuTurboKeepAwake)
                        ? static_cast<int>(gpu_turbo)
                        : machlator::gfx::vk::kGpuTurboOff;
    cfg.pso_warmup = true;
    cfg.discord_stub = g_discord_stub;
    cfg.steam_offline_stub = g_steam_offline_stub;
    cfg.display_hz = display_hz;

    // The phone's language and region (java.util.Locale.getDefault(), a BCP 47 tag such as "ru-RU") for the game's
    // NSLocale / CFLocale: the runtime reads it from MACHLATOR_LOCALE and knows nothing of Java.
    if (jclass locale_cls = env->FindClass("java/util/Locale")) {
        jmethodID get_default = env->GetStaticMethodID(locale_cls, "getDefault", "()Ljava/util/Locale;");
        jmethodID to_tag = env->GetMethodID(locale_cls, "toLanguageTag", "()Ljava/lang/String;");
        jobject loc = get_default ? env->CallStaticObjectMethod(locale_cls, get_default) : nullptr;
        auto tag = (loc && to_tag) ? static_cast<jstring>(env->CallObjectMethod(loc, to_tag)) : nullptr;
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (tag) setenv("MACHLATOR_LOCALE", jstring_to_std(env, tag).c_str(), 1);
    }

    int ret = machlator::game::run_game(cfg);

    if (window) {
        ANativeWindow_release(window);
    }
    return static_cast<jint>(ret);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeGetPerfStats(
    JNIEnv* env,
    jclass /*clazz*/,
    jlongArray out_stats) {
    const jsize n = out_stats ? env->GetArrayLength(out_stats) : 0;
    if (n < 4) return;
    machlator::gfx::metal::MetalPerfStats ps{};
    machlator::gfx::metal::get_perf_stats(ps);
    jlong vals[7] = {
        static_cast<jlong>(ps.fps_x10),
        static_cast<jlong>(ps.total_frames),
        static_cast<jlong>(ps.draws_per_sec),
        static_cast<jlong>(ps.gpu_busy_ns),        // [3] cumulative GPU busy time from timestamps, ns
        static_cast<jlong>(ps.generated_frames),   // [4] frames added by frame generation (cumulative)
        static_cast<jlong>(ps.gpu_fault_stubs),    // [5] shaders running as stubs after GPU faults
        static_cast<jlong>(ps.gpu_queue_busy_ns),  // [6] cumulative GPU busy time seen from the CPU, ns (always)
    };
    env->SetLongArrayRegion(out_stats, 0, n < 7 ? n : 7, vals);
}

// On-screen controller -> virtual GCController (runtime/frameworks). Sticks: -1..1 with +y up.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetGamepadState(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jint buttons,
    jfloat lx,
    jfloat ly,
    jfloat rx,
    jfloat ry,
    jfloat lt,
    jfloat rt) {
    machlator::frameworks::VirtualGamepadState st;
    st.buttons = static_cast<uint32_t>(buttons);
    st.lx = lx;
    st.ly = ly;
    st.rx = rx;
    st.ry = ry;
    st.lt = lt;
    st.rt = rt;
    machlator::frameworks::set_virtual_gamepad_state(st);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetAppFocused(JNIEnv* /*env*/, jclass /*clazz*/, jboolean focused) {
    machlator::frameworks::set_app_focused(focused == JNI_TRUE);
    // In the background the process may be killed at any time: write out what the pipeline cache gained.
    if (focused != JNI_TRUE) {
        machlator::gfx::metal::on_app_background();
    }
}

// Android onTrimMemory: the runtime gives back GPU memory it holds without using (docs/runtime-audit.md V1).
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeTrimMemory(JNIEnv* /*env*/, jclass /*clazz*/, jint level) {
    machlator::gfx::metal::on_memory_trim(static_cast<int>(level));
}

// The player quits: the game is asked to end (frameworks::request_app_quit); nativeQuitState() is 2 when it has.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeRequestQuit(JNIEnv* /*env*/, jclass /*clazz*/) {
    machlator::frameworks::request_app_quit();
}
extern "C" JNIEXPORT jint JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeQuitState(JNIEnv* /*env*/, jclass /*clazz*/) {
    return static_cast<jint>(machlator::frameworks::app_quit_state());
}

// Orderly exit (Back twice, or the game returned): pipeline cache and log reach the disk before the launcher ends
// the process. Blocks for the duration of the cache write; call it off the UI thread.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeShutdown(JNIEnv* /*env*/, jclass /*clazz*/) {
    machlator::gfx::metal::shutdown_flush();
}

// The present-time spatial upscaler of a game without a MetalFX upscaler: 0 = bilinear, 1 = AMD FSR 1, 2 = SGSR 1;
// sharpness in percent. Before or while the game runs.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetPresentUpscaler(JNIEnv* /*env*/, jclass /*clazz*/, jint mode,
                                                                 jint sharpness_pct) {
    machlator::gfx::metal::set_present_upscaler(mode >= 1 && mode <= 2 ? static_cast<uint32_t>(mode) : 0u,
                                                static_cast<float>(sharpness_pct) / 100.0f);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetFpsLimit(JNIEnv* /*env*/, jclass /*clazz*/, jint fps) {
    machlator::gfx::metal::set_fps_limit(fps > 0 ? static_cast<uint32_t>(fps) : 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetThermalGuard(JNIEnv* /*env*/, jclass /*clazz*/, jboolean on) {
    machlator::gfx::metal::set_thermal_guard(on == JNI_TRUE);
}

// Shader compiling: 0 fast, 1 balanced, 2 quiet (gfx::metal::compile_gov); before nativeRunGame.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetCompileMode(JNIEnv* /*env*/, jclass /*clazz*/, jint mode) {
    machlator::gfx::metal::compile_gov::set_mode(mode);
}

// The hottest CPU sensor (GameActivity, every 2 s): the compile governor slows the background compiles by it.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetCpuTemp(JNIEnv* /*env*/, jclass /*clazz*/, jfloat celsius) {
    machlator::gfx::metal::compile_gov::set_cpu_temp(celsius);
}

// Arguments for the program of the next start (game::set_store_args); before nativeRunGame.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetStoreArgs(JNIEnv* env, jclass /*clazz*/, jobjectArray args) {
    std::vector<std::string> out;
    const jsize n = args ? env->GetArrayLength(args) : 0;
    for (jsize i = 0; i < n; ++i) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(args, i));
        out.push_back(jstring_to_std(env, s));
        if (s) env->DeleteLocalRef(s);
    }
    machlator::game::set_store_args(std::move(out));
}

// Low latency without frame generation (gfx::metal::set_low_latency); before or while the game runs.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetLowLatency(JNIEnv* /*env*/, jclass /*clazz*/, jboolean on) {
    machlator::gfx::metal::set_low_latency(on == JNI_TRUE);
}

// ADPF performance hint session (gfx::vk::perf_hint): 0 = off, 1 = on, 2 = on + prefer power efficiency.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetAdpf(JNIEnv* /*env*/, jclass /*clazz*/, jint mode) {
    machlator::gfx::vk::perf_hint::configure(mode > 0, mode == 2);
}

// out[0] = stage (gfx::metal::StartupStage), out[1] = done, out[2] = total (0 for stages without a count).
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeGetStartupProgress(JNIEnv* env, jclass /*clazz*/, jintArray out) {
    if (!out || env->GetArrayLength(out) < 3) return;
    int stage = 0;
    uint32_t done = 0, total = 0;
    machlator::gfx::metal::get_startup_progress(stage, done, total);
    // [3]: the compile governor's heat level (0 cool .. 4 hot) when the array has room for it.
    const jint vals[4] = {stage, static_cast<jint>(done), static_cast<jint>(total),
                          machlator::gfx::metal::compile_gov::level()};
    env->SetIntArrayRegion(out, 0, env->GetArrayLength(out) >= 4 ? 4 : 3, vals);
}

// Ends a PSO warm-up that runs (gfx::metal::stop_warmup).
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeStopWarmup(JNIEnv* /*env*/, jclass /*clazz*/, jboolean cancel) {
    machlator::gfx::metal::stop_warmup(cancel == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeLogLine(JNIEnv* env, jclass /*clazz*/, jstring text) {
    MLR_LOGI("MLR_UI", "%s", jstring_to_std(env, text).c_str());
}

// The display's refresh rate changed while the game runs (the activity polls Display.refreshRate): frame pacing
// (game frame generation, its battery saver, LSFG) follows it. The rate the game itself is told does not change.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetDisplayRate(JNIEnv* /*env*/, jclass /*clazz*/, jfloat hz) {
    machlator::gfx::framegen::set_display_hz(hz);
}

// The SoC's marketing name from the launcher's table (SocNames.kt): the log's device line and the CPU name the game
// reads (sysctl machdep.cpu.brand_string). Called before nativeRunGame.
extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSetSocName(JNIEnv* env, jclass /*clazz*/, jstring name) {
    machlator::device::set_soc_brand(jstring_to_std(env, name).c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSurfaceLost(JNIEnv* /*env*/, jclass /*clazz*/) {
    machlator::gfx::metal::surface_lost();
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeSurfaceAvailable(JNIEnv* env, jclass /*clazz*/, jobject surface) {
    ANativeWindow* window = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
    // Ownership of the acquired window passes to the Metal layer.
    if (window) machlator::gfx::metal::surface_available(window);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeCursorMode(JNIEnv*, jclass) {
    return machlator::frameworks::cursor_mode();
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeTouchButton(JNIEnv*, jclass, jint code, jboolean down) {
    using namespace machlator::frameworks;
    if (code < 0) push_mouse_button(-1 - code, down);
    else push_key(static_cast<uint16_t>(code), down);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeTouchMotion(JNIEnv*, jclass, jint kind, jfloat x, jfloat y) {
    using namespace machlator::frameworks;
    switch (kind) {
        case 0: push_mouse_move_relative(x, y); break;
        case 1: push_mouse_move_absolute(x, y); break;
        case 2: push_mouse_scroll(x, y); break;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativePauseSaveStatus(JNIEnv*, jclass, jboolean active) {
    return machlator::frameworks::pause_save_status(active);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeRequestPauseSave(JNIEnv*, jclass) {
    return machlator::frameworks::request_pause_save();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeCabinAction(JNIEnv*, jclass, jboolean pressed) {
    return machlator::frameworks::cabin_action(pressed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeEnableMods(JNIEnv*, jclass, jint mask) {
    machlator::frameworks::enable_winter_mods(mask);
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_K1rAQu_Machlator_MachlatorJni_nativeModMessage(JNIEnv* env, jclass) {
    auto text = machlator::frameworks::take_mod_message();
    return text.empty() ? nullptr : env->NewStringUTF(text.c_str());
}
