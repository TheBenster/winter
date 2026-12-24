cmake_minimum_required(VERSION 3.22.1)
project(machlator LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(RUNTIME_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../runtime")

# CPU baseline of every library below, the same as ARCH_FLAGS in tools/build_apk.py (docs/runtime-audit.md, 3.8): LSE
# atomics (ldadd / cas / swp) and LDAPR inline instead of the NDK's ARMv8.0 outline helpers (__aarch64_ldadd8_acq_rel
# ...). The game binary itself needs ARMv8.5. add_compile_options reaches C, C++ and asm of the targets declared after it.
add_compile_options(-march=armv8.2-a+lse+rcpc)

# The source lists of the add_library() calls below are the single description of
# what goes into the native libraries: tools/build_apk.py (the build that produces every APK) reads them from this
# file. Keep one source per line, either "${RUNTIME_DIR}/<path>" or a path relative to android-app/.
add_library(machlator SHARED
    src/main/cpp/jni_bridge.cpp
    "${RUNTIME_DIR}/core/logger.cpp"
    "${RUNTIME_DIR}/core/device_info.cpp"
    "${RUNTIME_DIR}/core/trampoline_pool.cpp"
    "${RUNTIME_DIR}/loader/macho_parser.cpp"
    "${RUNTIME_DIR}/loader/symbol_resolver.cpp"
    "${RUNTIME_DIR}/loader/tls_manager.cpp"
    "${RUNTIME_DIR}/loader/macho_mapper.cpp"
    "${RUNTIME_DIR}/loader/macho_unwind.cpp"
    "${RUNTIME_DIR}/loader/dyld_compat.cpp"
    "${RUNTIME_DIR}/darwin/darwin_errno_fs.cpp"
    "${RUNTIME_DIR}/darwin/darwin_memory.cpp"
    "${RUNTIME_DIR}/darwin/darwin_threads.cpp"
    "${RUNTIME_DIR}/darwin/darwin_sync.cpp"
    "${RUNTIME_DIR}/darwin/darwin_dispatch.cpp"
    "${RUNTIME_DIR}/darwin/darwin_sysctl_env.cpp"
    "${RUNTIME_DIR}/darwin/gog_services.cpp"
    "${RUNTIME_DIR}/darwin/darwin_signals.cpp"
    "${RUNTIME_DIR}/darwin/darwin_crt.cpp"
    "${RUNTIME_DIR}/darwin/darwin_tsd.cpp"
    "${RUNTIME_DIR}/darwin/darwin_mach_host.cpp"
    "${RUNTIME_DIR}/darwin/darwin_commoncrypto.cpp"
    "${RUNTIME_DIR}/darwin/darwin_libsystem_ext.cpp"
    "${RUNTIME_DIR}/darwin/libcxx_bridge.cpp"
    "${RUNTIME_DIR}/objc/objc_runtime.cpp"
    "${RUNTIME_DIR}/frameworks/frameworks_core.cpp"
    "${RUNTIME_DIR}/frameworks/frameworks_ext.cpp"
    "${RUNTIME_DIR}/frameworks/darwin_compat_shims.cpp"
    "${RUNTIME_DIR}/frameworks/steam_bridge.cpp"
    "${RUNTIME_DIR}/frameworks/host_net_util.cpp"
    "${RUNTIME_DIR}/frameworks/carbon_keylayout.cpp"
    "${RUNTIME_DIR}/frameworks/core_haptics.cpp"
    "${RUNTIME_DIR}/frameworks/iokit_hid.cpp"
    "${RUNTIME_DIR}/frameworks/av_media.cpp"
    "${RUNTIME_DIR}/frameworks/av_objects.cpp"
    "${RUNTIME_DIR}/darwin/darwin_libarchive.cpp"
    "${RUNTIME_DIR}/frameworks/discord_stub.cpp"
    "${RUNTIME_DIR}/frameworks/steam_offline_stub.cpp"
    "${RUNTIME_DIR}/audio/audio_shim.cpp"
    "${RUNTIME_DIR}/graphics/vulkan/vk_context.cpp"
    "${RUNTIME_DIR}/graphics/vulkan/gpu_allocator.cpp"
    "${RUNTIME_DIR}/graphics/vulkan/vk_dispatch.cpp"
    "${RUNTIME_DIR}/graphics/vulkan/vk_driver_loader.cpp"
    "${RUNTIME_DIR}/graphics/vulkan/gpu_turbo.cpp"
    "${RUNTIME_DIR}/graphics/vulkan/mali_counters.cpp"
    "${RUNTIME_DIR}/graphics/vulkan/perf_hint.cpp"
    "${RUNTIME_DIR}/graphics/present_clock.cpp"
    "${RUNTIME_DIR}/graphics/framegen/lsfg_host.cpp"
    "${RUNTIME_DIR}/graphics/nn/nn_vk.cpp"
    "${RUNTIME_DIR}/graphics/metal/metal_shaders.cpp"
    "${RUNTIME_DIR}/graphics/metal/metal_tess.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_decode.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_layout.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_const_hoist.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_rt_link.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_lower.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_lower_interface.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_lower_memory.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_lower_cfg.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_lower_ops.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_lower_textures.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_lower_builtins.cpp"
    "${RUNTIME_DIR}/graphics/metal/spirv_relaxed.cpp"
    "${RUNTIME_DIR}/graphics/metal/air_cfg_struct.cpp"
    "${RUNTIME_DIR}/graphics/metal/msl_preprocess.cpp"
    "${RUNTIME_DIR}/graphics/metal/msl_lexer.cpp"
    "${RUNTIME_DIR}/graphics/metal/msl_parser.cpp"
    "${RUNTIME_DIR}/graphics/metal/msl_to_air.cpp"
    "${RUNTIME_DIR}/graphics/metal/constexpr_sampler.cpp"
    "${RUNTIME_DIR}/graphics/metal/compile_governor.cpp"
    "${RUNTIME_DIR}/graphics/metal/metal_runtime.cpp"
    "${RUNTIME_DIR}/game/game_runner.cpp"
    "${RUNTIME_DIR}/game/program_image.cpp"
    "${RUNTIME_DIR}/game/game_profile.cpp"
    "${RUNTIME_DIR}/game/runner_markers.cpp"
    "${RUNTIME_DIR}/game/verified_patch.cpp"
    "${RUNTIME_DIR}/game/cpu_compat.cpp"
    "${RUNTIME_DIR}/vfs/net_crypto.cpp"
    "${RUNTIME_DIR}/vfs/net_client.cpp"
    "${RUNTIME_DIR}/vfs/net_cache.cpp"
    "${RUNTIME_DIR}/vfs/net_vfs.cpp"
    "${RUNTIME_DIR}/engines/unity/unity_frame_rate.cpp"
)

target_include_directories(machlator PRIVATE "${RUNTIME_DIR}")
# Nothing interposes the runtime's exported symbols (the guest binds through SymbolResolver, not ELF lookup), so
# calls between them may be direct and inlined. No (Thin)LTO: top-level asm (objc_msgSend) references
# mlr_objc_imp_cache / mlr_objc_lookup_imp by name, and LTO may internalize and rename such symbols.
target_compile_options(machlator PRIVATE -fno-semantic-interposition)
# Lock discipline checked at build time (runtime/core/thread_annotations.hpp).
target_compile_options(machlator PRIVATE -Wthread-safety -D_LIBCPP_ENABLE_THREAD_SAFETY_ANNOTATIONS)
# No vulkan: entry points are loaded at run time (runtime/graphics/vulkan/vk_dispatch.hpp).
target_link_libraries(machlator PRIVATE android dl aaudio mediandk log)

# Custom Vulkan driver hook (see docs/custom_drivers.md): -z global, no libc++.
add_library(mlr_vkhook SHARED "${RUNTIME_DIR}/graphics/vulkan/vk_driver_hook.cpp")
target_include_directories(mlr_vkhook PRIVATE "${RUNTIME_DIR}")
target_compile_options(mlr_vkhook PRIVATE -fno-exceptions -fno-rtti -fvisibility=hidden -fvisibility-inlines-hidden)
target_link_options(mlr_vkhook PRIVATE -nostdlib++ -Wl,-z,global)
target_link_libraries(mlr_vkhook PRIVATE dl log)

foreach(plugin scene windows)
    add_library(winter_${plugin} SHARED "${RUNTIME_DIR}/../mods/${plugin}.cpp")
    target_compile_options(winter_${plugin} PRIVATE -fno-exceptions -fno-rtti)
    target_link_options(winter_${plugin} PRIVATE -nostdlib++ -Wl,-z,max-page-size=16384)
endforeach()
