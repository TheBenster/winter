#pragma once

namespace machlator::engines::unity_frame_rate {

// Vertical sync for Unity games that show their frames at display link ticks anyway (0.3.83, The Long Dark).
//
// Unity's macOS player copies the newest finished frame to the screen at each CVDisplayLink tick (present_clock.hpp), 60
// a second here, also with QualitySettings.vSyncCount = 0. The main loop then does not wait for the ticks: it draws
// frames of its own rhythm, about 62 a second in The Long Dark (its options: vertical sync off, no frame limit), the
// ticks show 60 of them, and for every frame that is drawn and never shown the picture jumps by two steps. That is
// the stutter seen when the camera turns. With the GPU near its limit it got worse: it drew 60 frames and only 41 were
// shown. With vSyncCount >= 1 Unity starts each frame at a tick and takes the tick's time as the frame's: every frame is
// shown, once, and moves by exactly the time it is shown for.
//
// So once the ticks show the game's frames, vSyncCount = 0 becomes 1, or with an Application.targetFrameRate of half,
// a third or a quarter of the refresh rate 2, 3 or 4. The game keeps reading the values it set; other limits and a
// vSyncCount the game sets itself stay as they are. Works on the engine calls Unity registers with
// il2cpp_add_internal_call, by name, for any IL2CPP build.
//
// adb shell setprop debug.mlr.unityvsync 0 before the start leaves the game's values alone.
//
// Called with every dlsym result: wraps il2cpp_add_internal_call, returns anything else unchanged.
void* wrap_dlsym(const char* symbol, void* address);

}  // namespace machlator::engines::unity_frame_rate
