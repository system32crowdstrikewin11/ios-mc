// SPDX-License-Identifier: GPL-3.0-or-later
// AI glue header: EGL/GLES AHardwareBuffer frame tap for app/jni/display.c (iDroid @ 7d733b6).
// Hooks into display.c:248-257 (send_showing), display.c:1105-1122 (serve kDisplayFrame).
#pragma once

#include <android/hardware_buffer.h>
#include <stdint.h>

typedef void (*BridgeReleaseFn)(uint32_t generation, uint32_t seq, int fence, int forward);

void bridge_tap_init(BridgeReleaseFn release_fn);
void bridge_tap_set_config(int active, int req_w, int req_h, int max_fps);
int bridge_tap_is_active(void);

// Submits a GPU-rendered AHardwareBuffer for offscreen GLES downscale/readback.
// Takes ownership of `fence` (may be -1). Acquires its own reference to `buffer`.
// If `own_release` is nonzero, calls `release_fn(generation, seq, -1, 0)` once readback
// finishes or if superseded by a newer frame.
void bridge_tap_submit(AHardwareBuffer* buffer, uint32_t src_w, uint32_t src_h, int fence,
                       uint32_t generation, uint32_t seq, int forward_fence, int own_release);

// Waits up to `timeout_ms` for a frame newer than `*last_seq` and copies RGBA8888 bytes
// into `dst` (capacity `dst_cap`). Returns byte length copied (>0), 0 on timeout/inactive,
// or -1 if `dst_cap` is too small (writes required width/height into out_w/out_h).
int bridge_tap_wait_frame(uint8_t* dst, int dst_cap, uint32_t* last_seq,
                          int* out_w, int* out_h, int* out_flags, int timeout_ms);
