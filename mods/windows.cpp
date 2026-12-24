#include "winter_plugin.h"
#include <stdio.h>
WINTER_PLUGIN(const WinterFrame* f, char* message, size_t size) {
    static bool reported = false;
    if (f->version != 1 || reported) return;
    reported = true;
    auto seen = [&](int bit) { return f->capabilities & bit ? "yes" : "no"; };
    snprintf(message, size, "Unity APIs | Camera.Render %s | targetTexture %s | Shader.Find %s | interop exports %s",
             seen(CameraRender), seen(RenderTarget), seen(ShaderFind), seen(Interop));
}
