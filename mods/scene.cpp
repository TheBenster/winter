#include "winter_plugin.h"
#include <stdio.h>
#include <string.h>
WINTER_PLUGIN(const WinterFrame* f, char* message, size_t size) {
    static char last[257]{};
    if (f->version != 1 || !f->scene[0] || !strcmp(last, f->scene)) return;
    snprintf(last, sizeof(last), "%s", f->scene);
    snprintf(message, size, "Scene: %s", last);
}
