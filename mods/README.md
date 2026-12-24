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

## Testing

Run `sh tests/test_mods/run.sh` on Linux to build and load both shared libraries against
synthetic frames. On device, start with just Window diagnostics enabled. Check More →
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
