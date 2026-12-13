#pragma once

#include <cstdint>

// Frame clock of games that present from a CVDisplayLink callback (Unity's macOS player: UNITY_DISPLAYLINK_BLIT, on by
// default). 0.3.75, The Long Dark: "stutter while the camera turns", 57-59 fps with the GPU and the CPU far from full.
//
// How such a game works (UnityPlayer.dylib 6000.0.60, callback +0x1039700): the render thread draws a frame into a
// proxy texture and marks it ready when it commits. Each display link tick looks at the mark; a ready frame is blitted
// into a drawable and presented, and only then does the main thread start its next frame, with the tick's time as the
// frame's time. So a frame that is ready just after a tick waits for a whole further tick.
//
// What went wrong here (Odin 3, 120 Hz panel, the game sees 60 Hz):
// 1. The tick came from a timer of its own (60.0 Hz, any phase), and the present went out whenever the GPU got to the
//    blit, 1-13 ms after the tick. Frames of one tick distance were on screen for 1, 2, 3 or 4 refreshes (15-25 % of
//    them not 2).
// 2. Main thread + render thread of a frame have to fit between two ticks. ADPF was told the busiest thread's CPU time
//    only (10 of 16.7 ms), so the cores ran at 1.2-1.4 of 4.3 GHz and the chain missed ticks, 33 ms on screen each.
//
// Now: ticks lie on the panel's own refreshes (phase and period measured from VK_GOOGLE_display_timing's actual
// present times), a frame taken at tick T is asked to be on screen at T + m refreshes (m follows what the GPU needs),
// a tick that found no frame looks again every half millisecond for a third of its distance (a frame found then still
// makes its slot: nothing is seen on screen), then one refresh later, and ADPF gets the length of the tick-to-commit
// chain.
//
// adb shell setprop debug.mlr.tick <n>, read once a second: bit 0 lock + slots, bit 1 early repeat after a miss, bit 2
// ADPF from the chain, bit 3 the tick's ideal time for the game's clock, bit 4 the half-millisecond looks, bit 5 the
// present rides on the tick's own command buffer (metal: tick_present). Unset = all. 0 = the timer of up to 0.3.74.
namespace machlator::gfx::present_clock {

enum Feature : uint32_t { kLock = 1, kRepeat = 2, kChainHint = 4, kIdealTime = 8, kGrace = 16, kMerge = 32, kAll = 63 };

// --- display link thread ---------------------------------------------------------------------------------------------
struct Tick {
    int64_t time_ns = 0;    // CLOCK_MONOTONIC
    int64_t wake_ns = 0;    // when to call the callback: time_ns, or later in the same tick (look > 0)
    int64_t period_ns = 0;  // the regular distance between ticks
    bool locked = false;    // on the panel's refreshes
    uint32_t look = 0;      // how often this tick has looked for a frame before
    bool exact = false;     // the game gets time_ns itself as the tick's host time, not the time the thread woke up
};
// The next tick after the one before (time_ns 0 = first). `nominal_ns`: the period of the refresh rate the game was told.
Tick next_tick(const Tick& before, int64_t nominal_ns);
void begin_tick(const Tick& t);
void end_tick();

// --- any thread ------------------------------------------------------------------------------------------------------
int64_t current_tick();  // the tick whose callback runs on this thread, 0 = none
void note_drawable();    // this thread took a drawable
bool merge_presents();   // kMerge
bool presents_from_ticks();  // the display link callback has been presenting the game's frames
// CLOCK_MONOTONIC now minus the tick's time on the tick's thread, else 0. Unity does not take the host time it is given
// as the frame's time but reads clock_gettime_nsec_np at the end of the callback (UnityPlayer +0x104d100): with looks
// and waits for a drawable that is up to 6 ms off the time the frame is shown for.
int64_t ideal_time_skew();
// The frame rate limit (its period, 0 = none) goes into the tick distance. True: the ticks pace the game, no sleep.
bool take_limit(int64_t period_ns);
void note_game_commit(int64_t now_ns);  // a command buffer without a present was committed outside a tick

// --- presents (one at a time: the caller holds the queue lock) ----------------------------------------------------------
// When the frame of `tick_ns` is to be on screen, as a desiredPresentTime; 0 = as soon as possible.
int64_t slot_for(int64_t tick_ns, int64_t call_ns);
// A frame was on screen at `actual_ns`. `desired_ns`: what slot_for said for it.
void note_shown(int64_t actual_ns, int64_t cycle_ns, int64_t tick_ns, int64_t desired_ns, int64_t call_ns, bool consecutive);

// --- ADPF --------------------------------------------------------------------------------------------------------------
// The last frame's tick-to-commit time and the tick distance; false when no ticks pace the game.
bool chain(int64_t now_ns, int64_t& chain_ns, int64_t& period_ns);

}  // namespace machlator::gfx::present_clock
