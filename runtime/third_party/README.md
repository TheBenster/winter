# runtime/third_party: code from other projects

| Folder | What it is | Where it comes from | Licence |
|---|---|---|---|
| `fsr3/` | AMD FSR 3.1 shaders (GLSL): the upscaler (the "FSR 3.1" choice of the game's MetalFX upscaler), frame interpolation and optical flow (the "FSR 3.1" frame generation). Shaders only: `tools/build_fsr3_shaders.py` compiles them to SPIR-V (`runtime/graphics/metal/shaders/fsr3_*.spv.inc`, `fsr3fi_*.spv.inc`, `fsr3of_*.spv.inc`), which is compiled into `libmachlator.so`; the host code is our own (`metal_runtime_mtlfx.inl`, `mtlfx::fsr3`; `metal_runtime_mtlfx_fsrfg.inl`, `mtlfx::fsrfg`) | AMD FidelityFX SDK 1.1.4 (FSR 3.1.4), `sdk/include/FidelityFX/gpu` and `sdk/src/backends/vk/shaders/{fsr3upscaler,frameinterpolation,opticalflow}` | MIT (`fsr3/LICENSE.txt`) |

## Changes from the original sources

- `fsr3/`: only shader files are taken (the GLSL ones of the upscaler, frame interpolation and optical flow; no HLSL,
  no debug view pass, no host library). Frame interpolation and optical flow (2026-12-08), changes marked "Machlator":
  - `fsr3/gpu/frameinterpolation/ffx_frameinterpolation_callbacks_glsl.h`: the game's depth and motion vectors are
    `texture2DArray`, read with coordinates clamped to the render size; standard depth is flipped by specialization
    constant 0; non-finite motion becomes 0; the sampler moved from binding 1000 to 20; the output image has a fixed
    format (`FFX_FRAMEINTERPOLATION_OUTPUT_FORMAT`: rgba8 or rgba16f, one permutation of the two storing passes each)
    instead of AMD's unformatted one; its three accessors swap red and blue when the constant buffer's spare word
    (AMD's `_pad1`) is set, for a frame that is then copied as raw bytes into a BGRA texture; `rw_mlr_ui_mask` (`r8ui`,
    binding 11 of `ffx_frameinterpolation_pass.glsl`) holds per-pixel static UI confidence across frames;
  - `fsr3/gpu/frameinterpolation/ffx_frameinterpolation_common.h`, `ffx_frameinterpolation.h` and
    `ffx_frameinterpolation_inpainting.h`: optional shader-side UI stabilization flag
    (`FFX_FRAMEINTERPOLATION_DISPATCH_MLR_UI_GUARD` in `dispatchFlags`, off by default) — prevents 3D disocclusion and
    post-reset warm-up from overriding clean optical-flow matches, pins stationary HUD pixels/strokes against moving 3D
    motion vectors via `rw_mlr_ui_mask`, and tightens anti-aliased glyph edges when combined with `HUDLess`;
  - `fsr3/gpu/opticalflow/ffx_opticalflow_compute_optical_flow_v5.h` and
    `fsr3/passes/ffx_opticalflow_compute_optical_flow_advanced_pass_v5.glsl`: `BlockSad64` and
    `SadMapMinReduction256` reduce over the work group through one shared word and atomics instead of subgroup (wave)
    operations (AMD's code is right only where a subgroup holds 32 or 64 invocations; phones differ), and the pass no
    longer defines `FFX_WAVE` or requires `GL_KHR_shader_subgroup_basic`.

  The upscaler's one changed file is
  `fsr3/gpu/fsr3upscaler/ffx_fsr3upscaler_callbacks_glsl.h` (changes marked "Machlator"):
  - colour, depth and motion vectors are `texture2DArray` (the game's textures only have 2D-array views), read with
    coordinates clamped to the render size;
  - standard (non-reversed) depth is flipped by specialization constant 0;
  - NaN/Inf in colour and motion vectors become 0, and colour is clamped to 65000;
  - the output is an `image2DArray`, written only inside the output size;
  - the two samplers moved from bindings 1000/1001 to 13/14;
  - the luma history is declared `rgba16f`, which matches its allocation.

`THIRD_PARTY_NOTICES.md` in the repository root lists every third-party component.
