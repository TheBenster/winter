# Experimental Winter plugins

Open **More → Mods** before launching Survival. Plugins start disabled. Safe Mode skips
all plugins and preserves their switches. WINTERMUTE always skips them. The APK contains
the only two libraries the loader can open. It does not execute downloads or DLLs.

* **Scene names** shows the internal scene ID when it changes, if the Mac game exposes
  GameManager.m_ActiveScene as a static string. MainMenu, Boot and Empty are ignored.
* **Window diagnostics** checks for Camera.Render, Camera.set_targetTexture, Shader.Find
  and a small set of IL2CPP exports. Results appear briefly on the HUD and in the game
  log under WinterMods. A positive answer means the names were found. It does not test
  a camera render, load an exterior scene, or verify .NET compatibility.

Before a modded launch Winter archives existing saves in a separate rotation of three
ZIPs. A backup error cancels launch. With no saves there is nothing to back up.
Select a timestamp on the Mods page to restore through the normal confirmation dialog.
Export your saves outside the app before testing or uninstalling.

## Seamless Interiors

Winter Experimental has an early native adaptation of
[Seamless Interiors by karsontr13](https://github.com/karsontr13/TLD-Seamless-Interiors/tree/c3e8eb5).
The game supplies the scene files at runtime.

1. Leave Safe Mode off and enable **Seamless Interiors**. No diagnostic switches are needed.
2. Launch Survival and load an outdoor Mystery Lake save. If you start inside, leave normally.
3. Tap **Travel to cabin** at the top of the screen to go to LakeCabinD. If you already
   visited a different cabin this session, travel goes there. Travel is available outdoors in
   Mystery Lake. It checks for ground and overhead clearance before moving you.
4. If you are already at a supported cabin, you can skip travel. Use **Enter cabin**. The regular
   game interaction still requests a vanilla scene transition. Stay by the door while it opens.
5. Use **Leave cabin** to step outside. Tap **Return** to go back to the location where
   you tapped Travel. Leaving the region or ending the session clears that location.

**Your progress in this mode ends when you quit.** Winter creates a separate HOME from
the pre-launch backup. Manual save is hidden and game autosaves remain in the copy.
The switch clears at launch. The next cabin session replaces the temporary copy.
Outside this mode, Survival uses its usual saves.

The first cabin you select stays loaded for the visit to LakeRegion. Supported door
positions are the three LakeCabinA entries and LakeCabinB, D, E and F. Winter loads
the base room and its Survival (`_SANDBOX`) scene alongside the region. It skips the
optional `_DLC01` scene, so items exclusive to that layer will be absent. The room sits 80 metres above its
exterior. One camera draws the most central pane in view at up to 15 Hz and 480 × 270.
The thermal guard stays in effect. No other scene is loaded for the view.

This build does not reproduce the desktop mod's save synchronization, environmental
patches, full glass geometry, or door interception. Lighting, weather, loot, collision
and window alignment still need checking in the game. If the game lacks an expected
method, the HUD and the WinterMods log report the failure. An unavailable window
renderer leaves the room usable with its original glass. After quitting, **More →
Share log** provides the runtime log.

## Camera test

In Winter Experimental, leave Safe Mode off and turn on **More → Mods → Camera test**.
The switch resets on your next modded Survival launch. The other switches can stay off.
Use a test save outdoors at Mystery Lake (`LakeRegion`). If you start inside a cabin,
walk outside. When prompted, hold the view still for about 45 seconds. Keep the game
in the foreground and avoid opening menus or changing scenes.

After a 10-second settling period, Winter measures 15 seconds of normal play. It then
starts a second camera with a 640 × 360 offscreen texture, allows five seconds to warm
up and measures another 15 seconds. The HUD shows normal and second-camera FPS and
draw calls per frame. **Texture unverified** means Unity did not expose a changing
texture counter. The FPS comparison alone cannot prove a second view rendered.
The test does not show a window, load an interior, or change how saves are made.

After quitting, **More → Share log** includes the results or the reason the test
stopped under `WinterMods`. The log also reports GPU queue busy time per game frame.
This short test cannot predict sustained heat or battery use.

The test runs in the host on the Unity thread. Its camera setup draws on
[karsontr13's Seamless Interiors](https://github.com/karsontr13/TLD-Seamless-Interiors/blob/c3e8eb5/Core/WindowView/WindowPortals.cs)
with the author's permission. No managed DLL is required for this test.

## Testing

Run `sh tests/test_mods/run.sh` on Linux to build and load both shared libraries against
synthetic frames and exercise the camera trial and cleanup with simulated Unity calls.
On device, start with just Window diagnostics enabled. Check More →
Share log for WinterMods. Next try Scene names on a disposable Survival save, enter a
building and check for a scene change. After quitting, enable Safe Mode and repeat to
verify no plugins load. Local backups do not protect against uninstalling the app.

## Interface

The game thread resolves metadata after the first frame. Each packaged Android plugin
exports winter_update_v1 from winter_plugin.h and receives borrowed, read-only data.
The loader stays in the isolated game process and keeps successful handles open until
exit. This interface is native code with the game's permissions. It is not a sandbox.

Seamless Interiors 2.7.0 requires managed MelonLoader and Harmony support. Winter's
Mach-O parser accepts the macOS ARM64 MelonLoader 0.7.5 bootstrap and the .NET 6.0.36
host libraries, but this does not run their initializers or provide the Apple framework
dependencies. There is no managed plugin host here. Do not copy mod DLLs into the APK.
