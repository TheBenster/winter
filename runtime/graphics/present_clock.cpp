#include "present_clock.hpp"

#include <sys/system_properties.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdlib>
#include <ctime>
#include <mutex>

#include "../core/logger.hpp"

namespace machlator::gfx::present_clock {
namespace {

constexpr const char* kTag = "MLR_TICK";

int64_t mono_ns() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1'000'000'000LL + ts.tv_nsec;
}

std::atomic<uint32_t> g_features{kAll};
bool on(Feature f) { return (g_features.load(std::memory_order_relaxed) & f) != 0; }

// Display link thread, once a second.
void poll_features(int64_t now) {
    static int64_t s_next = 0;
    if (now < s_next) return;
    s_next = now + 1'000'000'000LL;
    char v[PROP_VALUE_MAX] = {};
    const uint32_t f = __system_property_get("debug.mlr.tick", v) > 0
                           ? static_cast<uint32_t>(std::strtoul(v, nullptr, 0)) & kAll
                           : static_cast<uint32_t>(kAll);
    const uint32_t was = g_features.exchange(f, std::memory_order_relaxed);
    if (was != f) MLR_LOGI(kTag, "Display link features: %u -> %u (debug.mlr.tick)", was, f);
}

std::mutex g_mtx;  // everything below that is not atomic

// The panel's refreshes: phase + k * period. The period is measured over a long run of actual present times, because
// vkGetRefreshCycleDurationGOOGLE changes between 8.25 and 8.33 ms on a 120.00 Hz panel.
struct Grid {
    double period = 0.0;
    int64_t phase = 0;
    int64_t anchor = 0;
    int64_t cycles = 0;  // refreshes since anchor
    uint32_t samples = 0, bad = 0;

    bool valid() const { return samples >= 16; }
    void restart(int64_t at, double p) {
        period = p;
        phase = anchor = at;
        cycles = 0;
        samples = 1;
        bad = 0;
    }
    void add(int64_t at, int64_t cycle) {
        if (cycle <= 0) return;
        const double c = static_cast<double>(cycle);
        if (samples == 0 || std::abs(c - period) > 0.04 * c) return restart(at, c);
        if (at <= phase) return;
        const int64_t k = std::llround(static_cast<double>(at - phase) / period);
        if (k <= 0) return;
        const double err = static_cast<double>(at - phase) - static_cast<double>(k) * period;
        if (k > 600) return restart(at, period);  // seconds without a frame: the phase has drifted
        if (std::abs(err) > 0.2 * period) {
            if (++bad >= 8) restart(at, c);
            return;
        }
        bad = 0;
        cycles += k;
        phase += std::llround(static_cast<double>(k) * period + (samples < 16 ? 0.5 : 0.15) * err);
        if (cycles >= 60) period = static_cast<double>(at - anchor) / static_cast<double>(cycles);
        if (cycles >= 2400) {
            anchor = at;
            cycles = 0;
        }
        if (samples < 1000) ++samples;
    }
    // The refresh closest to t.
    int64_t snap(int64_t t) const {
        const double k = std::round(static_cast<double>(t - phase) / period);
        return phase + std::llround(k * period);
    }
} g_grid;

// The looks for a late frame within a tick. A look is a call of the game's callback, and only worth it when the game
// has committed something since the last one (kFreshNs: the frame is marked ready shortly after its commit). Unity
// counts callbacks without a frame: at the tenth in a row it takes the display for stuck and lets the main thread start
// another frame, which then overwrites the one not shown yet. With a look every half millisecond (0.3.76-0.3.85) a game
// at the GPU's limit drew 54 frames a second and showed 38.
constexpr int64_t kLookNs = 500'000, kGraceMaxNs = 6'000'000, kFreshNs = 700'000;

// Slots: a frame taken at tick T is due m refreshes later. m follows what the last frames needed: the time from the
// tick to the present call (the GPU's) plus the lead the compositor wants.
constexpr int kMinSlots = 1, kMaxSlots = 6;
constexpr int64_t kSlotMarginNs = 500'000;
constexpr double kLeadStartNs = 9e6;
constexpr double kStartSlotNs = 25e6;  // 3 refreshes at 120 Hz, 2 at 60 Hz (rounded)
int g_slots = 3;
int64_t g_slot_tick = 0;  // the last frame's tick
double g_lead_ns = kLeadStartNs;  // present call to the earliest refresh that can show it; learned (note_shown)
uint32_t g_shorten_after = 600;   // presents to look at before m goes down; doubled each time that was wrong
bool g_shortened = false;
uint32_t g_need_n = 0;         // presents since the last decision to shorten
uint32_t g_need_shorter = 0;   // ... of them that would have missed m - 1
uint32_t g_need_recent = 0;    // bit per present: needed more than m
std::atomic<int64_t> g_limit_ns{0};

// Ticks. Display link thread only, except the atomics.
std::atomic<int64_t> g_tick_period{0};
std::atomic<int64_t> g_last_present_tick{0};
std::atomic<int64_t> g_last_commit{0};
std::atomic<int64_t> g_chain_ns{0}, g_chain_at{0};
std::atomic<bool> g_locked{false};
thread_local int64_t t_tick = 0;
thread_local bool t_drawable = false;
thread_local uint32_t t_look = 0;
thread_local int64_t t_commit = 0;  // the game's last commit when the callback began
thread_local int64_t t_called = 0;  // when the callback began
int g_misses = 0;            // ticks without a frame since the last one with
int64_t g_first_miss = 0;
std::atomic<bool> g_tick_presenter{false};  // it did for a second at least once (loading pauses do not count)
int g_presenting = 0;        // the callback presents by itself: counts up with frames, down without
int g_skips_on_purpose = 0;  // frames that were ready before a tick that did not take them (vSyncCount 2 and up)

struct Stats {
    int64_t start = 0;
    uint64_t ticks = 0, frames = 0, waited = 0, missed = 0, repeated = 0;
    double chain_sum = 0, chain_max = 0;
    uint64_t chain_n = 0, chain_late = 0;
    uint64_t shown = 0, late = 0, pairs = 0, uneven = 0;  // uneven: on-screen distance != tick distance
    double wake_sum = 0, wake_max = 0;
    double need_sum = 0, need_max = 0;
    uint64_t need_n = 0;
} g_st;  // under g_mtx
int64_t g_shown_tick = 0, g_shown_actual = 0;

void log_locked(int64_t now) {
    if (g_st.start == 0) g_st.start = now;
    if (now - g_st.start < 10'000'000'000LL) return;
    const auto avg = [](double sum, uint64_t n) { return n ? sum / static_cast<double>(n) / 1e6 : 0.0; };
    if (g_st.frames) {
        MLR_LOGI(kTag, "Display link %.1fs: %s, tick every %.3f ms (refresh %.3f ms), woken %.2f ms late avg %.2f max | "
                 "%llu ticks, %llu with a frame (%llu after a short wait), %llu without (%llu repeated one refresh later) | tick to the frame's "
                 "last commit avg %.1f max %.1f ms, %llu of %llu over a tick | slot %d refreshes after the tick, tick to "
                 "present call avg %.1f max %.1f ms, lead %.1f ms | on screen: %llu frames, %llu late for their slot, "
                 "uneven %llu of %llu",
                 static_cast<double>(now - g_st.start) / 1e9,
                 g_locked.load(std::memory_order_relaxed) ? "locked to the panel" : "free timer",
                 static_cast<double>(g_tick_period.load(std::memory_order_relaxed)) / 1e6, g_grid.period / 1e6,
                 avg(g_st.wake_sum, g_st.ticks), g_st.wake_max / 1e6, static_cast<unsigned long long>(g_st.ticks),
                 static_cast<unsigned long long>(g_st.frames), static_cast<unsigned long long>(g_st.waited),
                 static_cast<unsigned long long>(g_st.missed - std::min(g_st.missed, g_st.waited)),
                 static_cast<unsigned long long>(g_st.repeated), avg(g_st.chain_sum, g_st.chain_n), g_st.chain_max / 1e6,
                 static_cast<unsigned long long>(g_st.chain_late), static_cast<unsigned long long>(g_st.chain_n), g_slots,
                 avg(g_st.need_sum, g_st.need_n), g_st.need_max / 1e6, g_lead_ns / 1e6,
                 static_cast<unsigned long long>(g_st.shown), static_cast<unsigned long long>(g_st.late),
                 static_cast<unsigned long long>(g_st.uneven), static_cast<unsigned long long>(g_st.pairs));
    }
    g_st = Stats{};
    g_st.start = now;
}

// After a tick without a frame (caller holds g_mtx): look again soon. Only for a callback that presents by itself, not
// for a game that skips ticks on purpose, and not for long (loading).
bool frame_is_late() { return g_misses > 0 && g_misses <= 4 && g_presenting >= 30 && g_skips_on_purpose < 3; }

}  // namespace

Tick next_tick(const Tick& before, int64_t nominal) {
    const int64_t last = before.time_ns;
    int64_t now = mono_ns();
    poll_features(now);
    Tick t;
    const int64_t want = std::max(nominal, g_limit_ns.load(std::memory_order_relaxed));
    std::unique_lock lk(g_mtx);
    if (before.locked && on(kGrace) && frame_is_late()) {
        lk.unlock();
        const int64_t until = last + std::min(kGraceMaxNs, before.period_ns * 36 / 100);
        while (now + kLookNs < until) {
            const timespec nap{0, kLookNs};
            nanosleep(&nap, nullptr);
            now = mono_ns();
            if (g_last_commit.load(std::memory_order_relaxed) > t_called - kFreshNs) {
                t = before;
                t.wake_ns = now;
                ++t.look;
                return t;
            }
        }
        lk.lock();
    }
    if (on(kLock) && g_grid.valid() && now - g_grid.phase < 5'000'000'000LL) {
        const double p = g_grid.period;
        const int64_t n = std::max<int64_t>(1, std::llround(static_cast<double>(want) / p));
        if (std::abs(static_cast<double>(n) * p - static_cast<double>(want)) < 0.04 * static_cast<double>(want)) {
            t.locked = true;
            t.period_ns = std::llround(static_cast<double>(n) * p);
            const bool repeat = on(kRepeat) && n > 1 && frame_is_late();  // one refresh later, not a whole tick
            if (repeat) ++g_st.repeated;
            const int64_t step = repeat ? std::llround(p) : t.period_ns;
            t.time_ns = g_grid.snap(last ? last + step : now + t.period_ns);
            while (t.time_ns <= now) t.time_ns += std::llround(p);
        }
    }
    if (!t.locked) {
        t.period_ns = nominal;
        t.time_ns = last ? last + nominal : now + nominal;
        if (t.time_ns < now) t.time_ns = now + nominal;
    }
    t.exact = t.locked && on(kIdealTime);
    t.wake_ns = t.time_ns;
    if (g_locked.exchange(t.locked, std::memory_order_relaxed) != t.locked) {
        MLR_LOGI(kTag, "Display link: %s, tick every %.3f ms (refresh %.3f ms)",
                 t.locked ? "locked to the panel's refreshes" : "free timer", static_cast<double>(t.period_ns) / 1e6,
                 g_grid.period / 1e6);
    }
    g_tick_period.store(t.period_ns, std::memory_order_relaxed);
    return t;
}

void begin_tick(const Tick& t) {
    t_tick = t.time_ns;
    t_drawable = false;
    t_look = t.look;
    t_commit = g_last_commit.load(std::memory_order_relaxed);
    t_called = mono_ns();
    const double late = static_cast<double>(t_called - t.wake_ns);
    if (t.look) return;
    std::lock_guard lk(g_mtx);
    ++g_st.ticks;
    g_st.wake_sum += late;
    g_st.wake_max = std::max(g_st.wake_max, late);
}

void end_tick() {
    const int64_t tick = t_tick;
    t_tick = 0;
    const int64_t now = mono_ns();
    std::lock_guard lk(g_mtx);
    if (t_drawable) {
        const int64_t prev = g_last_present_tick.exchange(tick, std::memory_order_relaxed);
        const int64_t commit = t_commit;
        const int64_t period = g_tick_period.load(std::memory_order_relaxed);
        if (prev && commit > prev && commit - prev < 250'000'000LL) {
            const int64_t c = commit - prev;
            g_chain_ns.store(c, std::memory_order_relaxed);
            g_chain_at.store(now, std::memory_order_relaxed);
            g_st.chain_sum += static_cast<double>(c);
            g_st.chain_max = std::max(g_st.chain_max, static_cast<double>(c));
            ++g_st.chain_n;
            if (c > period) ++g_st.chain_late;
            if (g_misses > 0) {
                // Ready well before the tick that did not take it: the game skips ticks itself.
                if (commit < g_first_miss - 500'000) g_skips_on_purpose = std::min(g_skips_on_purpose + 1, 8);
                else g_skips_on_purpose = std::max(g_skips_on_purpose - 1, 0);
            }
        }
        g_misses = 0;
        g_presenting = std::min(g_presenting + 1, 120);
        if (g_presenting >= 60) g_tick_presenter.store(true, std::memory_order_relaxed);
        ++g_st.frames;
        if (t_look) ++g_st.waited;
    } else if (t_look == 0) {
        if (g_misses++ == 0) g_first_miss = tick;
        g_presenting = std::max(g_presenting - 1, 0);
        ++g_st.missed;
    }
    log_locked(now);
}

int64_t current_tick() { return t_tick; }
void note_drawable() { t_drawable = true; }
bool merge_presents() { return on(kMerge); }

bool presents_from_ticks() {
    return g_tick_presenter.load(std::memory_order_relaxed);
}

int64_t ideal_time_skew() {
    if (t_tick == 0 || !on(kIdealTime) || !g_locked.load(std::memory_order_relaxed)) return 0;
    return std::max<int64_t>(mono_ns() - t_tick, 0);
}

bool take_limit(int64_t period_ns) {
    if (t_tick == 0) return false;
    g_limit_ns.store(period_ns, std::memory_order_relaxed);
    if (!g_locked.load(std::memory_order_relaxed)) return false;
    // In force from the next tick on; until then the caller may still sleep.
    return g_tick_period.load(std::memory_order_relaxed) >= period_ns - period_ns / 25;
}

void note_game_commit(int64_t now_ns) { g_last_commit.store(now_ns, std::memory_order_relaxed); }

int64_t slot_for(int64_t tick, int64_t call) {
    if (tick == 0) return 0;
    std::lock_guard lk(g_mtx);
    const double took = static_cast<double>(call - tick);
    g_st.need_sum += took;
    g_st.need_max = std::max(g_st.need_max, took);
    ++g_st.need_n;
    if (!on(kLock) || !g_grid.valid() || !g_locked.load(std::memory_order_relaxed)) return 0;
    const double p = g_grid.period;
    if (tick - g_slot_tick > 500'000'000LL) {  // loading, pause: what it needed there says nothing about the game
        g_slots = std::clamp(static_cast<int>(std::lround(kStartSlotNs / p)), kMinSlots, kMaxSlots);
        g_shorten_after = 600;
        g_shortened = false;
        g_need_n = g_need_shorter = g_need_recent = 0;
    }
    g_slot_tick = tick;
    const int need = static_cast<int>(std::ceil((took + g_lead_ns + static_cast<double>(kSlotMarginNs)) / p));
    const bool more = need > g_slots;
    g_need_recent = (g_need_recent << 1) | (more ? 1u : 0u);
    ++g_need_n;
    if (need > g_slots - 1) ++g_need_shorter;
    if (__builtin_popcount(g_need_recent) >= 3 && g_slots < kMaxSlots) {
        ++g_slots;
        if (g_shortened) g_shorten_after = std::min(g_shorten_after * 2, 2400u);
        g_shortened = false;
        g_need_recent = 0;
        g_need_n = g_need_shorter = 0;
    } else if (g_need_n >= g_shorten_after) {
        if (g_need_shorter <= g_need_n / 200 && g_slots > kMinSlots) {
            --g_slots;
            g_shortened = true;
        }
        g_need_n = g_need_shorter = 0;
    }
    const int64_t due = g_grid.snap(tick + std::llround(static_cast<double>(g_slots) * p));
    // The compositor shows a buffer at the first refresh that is not before its desired time: half a refresh early
    // keeps the prediction's jitter from moving it to the next one.
    return due - std::llround(p / 2);
}

void note_shown(int64_t actual, int64_t cycle, int64_t tick, int64_t desired, int64_t call, bool consecutive) {
    std::lock_guard lk(g_mtx);
    g_grid.add(actual, cycle);
    if (tick == 0 || g_grid.period <= 0.0) {
        g_shown_tick = 0;
        return;
    }
    const double p = g_grid.period;
    ++g_st.shown;
    if (desired != 0) {
        const double due = static_cast<double>(desired) + p / 2;
        const double lead = due - static_cast<double>(call);
        const bool late = static_cast<double>(actual) > due + p / 2;
        if (late) {
            // One late frame says little (the compositor has hiccups of its own): small steps up, about 2 % of late
            // frames hold the balance against the decay below.
            ++g_st.late;
            if (lead > g_lead_ns) g_lead_ns = std::min(g_lead_ns + 500e3, 2.5 * p);
        } else if (lead < g_lead_ns) {
            g_lead_ns = std::max(lead, g_lead_ns - 250e3);
        } else if (g_lead_ns > kLeadStartNs) {
            g_lead_ns -= 10e3;
        }
    }
    if (consecutive && g_shown_tick != 0) {
        const double off = static_cast<double>((actual - g_shown_actual) - (tick - g_shown_tick));
        ++g_st.pairs;
        if (std::abs(off) > p / 2) ++g_st.uneven;
    }
    g_shown_tick = tick;
    g_shown_actual = actual;
}

bool chain(int64_t now, int64_t& chain_ns, int64_t& period_ns) {
    if (!on(kChainHint) || !g_locked.load(std::memory_order_relaxed)) return false;
    if (now - g_chain_at.load(std::memory_order_relaxed) > 100'000'000LL) return false;
    chain_ns = g_chain_ns.load(std::memory_order_relaxed);
    period_ns = g_tick_period.load(std::memory_order_relaxed);
    return chain_ns > 0 && period_ns > 0;
}

}  // namespace machlator::gfx::present_clock
