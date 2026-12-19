// SPDX-License-Identifier: GPL-3.0-or-later
// Offscreen EGL + GLES 3.0 AHardwareBuffer downscaler and latest-frame mailbox.
// Verified against iDroid @ 7d733b6:
//   gpu/host/display_out.hpp:147-153 (AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE on Mali & PanVK)
//   app/jni/display.c:455-463 (release_frame), 1105-1122 (serve frame dispatch)
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include "bridge_tap.h"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <android/log.h>
#include <errno.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define BT_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "iOSMCBridge", __VA_ARGS__)
#define BT_LOGW(...) __android_log_print(ANDROID_LOG_WARN, "iOSMCBridge", __VA_ARGS__)

#ifndef EGL_NATIVE_BUFFER_ANDROID
#define EGL_NATIVE_BUFFER_ANDROID 0x3140
#endif

typedef EGLClientBuffer (*GetNativeClientBufferFn)(const AHardwareBuffer*);
typedef EGLImageKHR (*CreateImageFn)(EGLDisplay, EGLContext, EGLenum, EGLClientBuffer, const EGLint*);
typedef EGLBoolean (*DestroyImageFn)(EGLDisplay, EGLImageKHR);
typedef void (*ImageTargetTex2DFn)(GLenum, GLeglImageOES);

struct PendingFrame {
  int valid;
  AHardwareBuffer* buffer;
  uint32_t src_w, src_h;
  int fence;
  uint32_t generation, seq;
  int forward_fence;
  int own_release;
};

static pthread_mutex_t g_bt_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_bt_work_cond = PTHREAD_COND_INITIALIZER;
static pthread_cond_t g_bt_out_cond = PTHREAD_COND_INITIALIZER;

static BridgeReleaseFn g_release_fn = NULL;
static _Atomic int g_bt_active = 0;
static int g_bt_req_w = 0;
static int g_bt_req_h = 0;
static int g_bt_max_fps = 30;
static int g_bt_started = 0;

static struct PendingFrame g_pending = {0};

static uint8_t* g_out_pixels = NULL;
static int g_out_cap = 0;
static int g_out_len = 0;
static int g_out_w = 0;
static int g_out_h = 0;
static int g_out_flags = 0;
static uint32_t g_out_seq = 0;

static int64_t bt_mono_ns(void) {
  struct timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

static void drop_pending_unlocked(struct PendingFrame* f) {
  if (!f->valid) return;
  if (f->own_release && g_release_fn) {
    g_release_fn(f->generation, f->seq, f->fence, f->forward_fence);
    f->fence = -1;
  } else if (f->fence >= 0) {
    close(f->fence);
    f->fence = -1;
  }
  if (f->buffer) {
    AHardwareBuffer_release(f->buffer);
    f->buffer = NULL;
  }
  f->valid = 0;
}

static GLuint compile_shader(GLenum type, const char* src) {
  GLuint s = glCreateShader(type);
  if (!s) return 0;
  glShaderSource(s, 1, &src, NULL);
  glCompileShader(s);
  GLint ok = 0;
  glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
  if (!ok) {
    char log[256] = {0};
    glGetShaderInfoLog(s, sizeof log - 1, NULL, log);
    BT_LOGW("shader compile failed: %s", log);
    glDeleteShader(s);
    return 0;
  }
  return s;
}

static void* tap_worker_main(void* unused) {
  (void)unused;
  pthread_setname_np(pthread_self(), "mc-bridge-tap");

  EGLDisplay dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
  if (dpy == EGL_NO_DISPLAY || !eglInitialize(dpy, NULL, NULL)) {
    BT_LOGW("EGL init failed");
    return NULL;
  }
  const EGLint cfg_attrs[] = {
      EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
      EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
      EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
      EGL_NONE};
  EGLConfig cfg = NULL;
  EGLint ncfg = 0;
  if (!eglChooseConfig(dpy, cfg_attrs, &cfg, 1, &ncfg) || ncfg < 1) {
    BT_LOGW("eglChooseConfig failed");
    return NULL;
  }
  const EGLint pb_attrs[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
  EGLSurface surf = eglCreatePbufferSurface(dpy, cfg, pb_attrs);
  const EGLint ctx_attrs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
  EGLContext ctx = eglCreateContext(dpy, cfg, EGL_NO_CONTEXT, ctx_attrs);
  if (surf == EGL_NO_SURFACE || ctx == EGL_NO_CONTEXT || !eglMakeCurrent(dpy, surf, surf, ctx)) {
    BT_LOGW("EGL context/pbuffer failed");
    return NULL;
  }

  GetNativeClientBufferFn get_client_buf =
      (GetNativeClientBufferFn)eglGetProcAddress("eglGetNativeClientBufferANDROID");
  CreateImageFn create_img = (CreateImageFn)eglGetProcAddress("eglCreateImageKHR");
  DestroyImageFn destroy_img = (DestroyImageFn)eglGetProcAddress("eglDestroyImageKHR");
  ImageTargetTex2DFn tex_target = (ImageTargetTex2DFn)eglGetProcAddress("glEGLImageTargetTexture2DOES");
  if (!get_client_buf || !create_img || !destroy_img || !tex_target) {
    BT_LOGW("missing EGLImage/AHB GLES extensions");
    return NULL;
  }

  // Vertex shader maps FBO bottom (y=-1, glReadPixels row 0) to v=0 (Vulkan/AHB top),
  // so glReadPixels produces upright top-left-origin RGBA8888 without CPU row flipping.
  static const char* kVs =
      "#version 300 es\n"
      "out vec2 vUv;\n"
      "void main() {\n"
      "  vec2 p = vec2((gl_VertexID & 1) == 0 ? -1.0 : 1.0, (gl_VertexID & 2) == 0 ? -1.0 : 1.0);\n"
      "  vUv = p * 0.5 + 0.5;\n"
      "  gl_Position = vec4(p, 0.0, 1.0);\n"
      "}\n";
  static const char* kFs =
      "#version 300 es\n"
      "#extension GL_OES_EGL_image_external_essl3 : require\n"
      "precision mediump float;\n"
      "uniform samplerExternalOES uTex;\n"
      "in vec2 vUv;\n"
      "out vec4 oColor;\n"
      "void main() {\n"
      "  vec3 c = texture(uTex, vUv).rgb;\n"
      "  oColor = vec4(c, 1.0);\n"
      "}\n";

  GLuint vs = compile_shader(GL_VERTEX_SHADER, kVs);
  GLuint fs = compile_shader(GL_FRAGMENT_SHADER, kFs);
  GLuint prog = glCreateProgram();
  glAttachShader(prog, vs);
  glAttachShader(prog, fs);
  glLinkProgram(prog);
  glDeleteShader(vs);
  glDeleteShader(fs);
  GLint linked = 0;
  glGetProgramiv(prog, GL_LINK_STATUS, &linked);
  if (!linked) {
    char log[256] = {0};
    glGetProgramInfoLog(prog, sizeof log - 1, NULL, log);
    BT_LOGW("program link failed: %s", log);
    return NULL;
  }

  GLuint vao = 0, src_tex = 0, fbo = 0, fbo_tex = 0;
  glGenVertexArrays(1, &vao);
  glGenTextures(1, &src_tex);
  glBindTexture(GL_TEXTURE_EXTERNAL_OES, src_tex);
  glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
  glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
  glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
  glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
  glGenFramebuffers(1, &fbo);
  glGenTextures(1, &fbo_tex);
  glUseProgram(prog);
  glUniform1i(glGetUniformLocation(prog, "uTex"), 0);

  int fbo_w = 0, fbo_h = 0;
  uint8_t* scratch = NULL;
  int scratch_cap = 0;
  int64_t last_capture_ns = 0;
  BT_LOGI("EGL/GLES frame tap ready");

  for (;;) {
    struct PendingFrame job = {0};
    int req_w = 0, req_h = 0, max_fps = 30;
    pthread_mutex_lock(&g_bt_lock);
    while (!g_pending.valid) {
      pthread_cond_wait(&g_bt_work_cond, &g_bt_lock);
    }
    job = g_pending;
    g_pending.valid = 0;
    g_pending.buffer = NULL;
    g_pending.fence = -1;
    req_w = g_bt_req_w;
    req_h = g_bt_req_h;
    max_fps = g_bt_max_fps;
    pthread_mutex_unlock(&g_bt_lock);

    const int64_t now = bt_mono_ns();
    const int64_t min_interval_ns = max_fps > 0 ? (1000000000LL / max_fps) : 0;
    int skip = (req_w <= 0 || req_h <= 0) ||
               (min_interval_ns > 0 && last_capture_ns > 0 && (now - last_capture_ns) < (min_interval_ns * 85 / 100));

    if (!skip && job.fence >= 0) {
      struct pollfd p = {.fd = job.fence, .events = POLLIN, .revents = 0};
      int r;
      do r = poll(&p, 1, 150);
      while (r < 0 && errno == EINTR);
      close(job.fence);
      job.fence = -1;
      if (r <= 0 || !(p.revents & POLLIN)) skip = 1;
    } else if (job.fence >= 0) {
      close(job.fence);
      job.fence = -1;
    }

    int captured = 0;
    int dst_w = req_w, dst_h = req_h;
    if (!skip && job.buffer && job.src_w > 0 && job.src_h > 0) {
      if (dst_w > 1280) dst_w = 1280;
      if (dst_h > 2560) dst_h = 2560;
      if (dst_w < 64) dst_w = 64;
      if (dst_h < 64) dst_h = 64;

      if (dst_w != fbo_w || dst_h != fbo_h) {
        glBindTexture(GL_TEXTURE_2D, fbo_tex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, dst_w, dst_h, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, fbo_tex, 0);
        fbo_w = dst_w;
        fbo_h = dst_h;
      }

      const int need = dst_w * dst_h * 4;
      if (need > scratch_cap) {
        uint8_t* grown = realloc(scratch, (size_t)need);
        if (grown) {
          scratch = grown;
          scratch_cap = need;
        }
      }

      if (scratch && scratch_cap >= need) {
        EGLClientBuffer cbuf = get_client_buf(job.buffer);
        const EGLint img_attrs[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
        EGLImageKHR img = cbuf ? create_img(dpy, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, cbuf, img_attrs)
                               : EGL_NO_IMAGE_KHR;
        if (img != EGL_NO_IMAGE_KHR) {
          glBindFramebuffer(GL_FRAMEBUFFER, fbo);
          glViewport(0, 0, dst_w, dst_h);
          glActiveTexture(GL_TEXTURE0);
          glBindTexture(GL_TEXTURE_EXTERNAL_OES, src_tex);
          tex_target(GL_TEXTURE_EXTERNAL_OES, img);
          glUseProgram(prog);
          glBindVertexArray(vao);
          glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
          glPixelStorei(GL_PACK_ALIGNMENT, 4);
          glReadPixels(0, 0, dst_w, dst_h, GL_RGBA, GL_UNSIGNED_BYTE, scratch);
          glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
          destroy_img(dpy, img);
          captured = 1;
          last_capture_ns = bt_mono_ns();
        }
      }
    }

    // Release the AHardwareBuffer immediately so gpu-host's AImageReader swapchain stays full.
    if (job.own_release && g_release_fn) {
      g_release_fn(job.generation, job.seq, -1, 0);
    }
    if (job.buffer) {
      AHardwareBuffer_release(job.buffer);
    }

    if (captured) {
      const int bytes = dst_w * dst_h * 4;
      pthread_mutex_lock(&g_bt_lock);
      if (bytes > g_out_cap) {
        uint8_t* next = realloc(g_out_pixels, (size_t)bytes);
        if (next) {
          g_out_pixels = next;
          g_out_cap = bytes;
        }
      }
      if (g_out_pixels && g_out_cap >= bytes) {
        memcpy(g_out_pixels, scratch, (size_t)bytes);
        g_out_len = bytes;
        g_out_w = dst_w;
        g_out_h = dst_h;
        g_out_flags = 3;  // bit 0: GPU metal2vulkan frame; bit 1: upright top-left origin
        ++g_out_seq;
        pthread_cond_broadcast(&g_bt_out_cond);
      }
      pthread_mutex_unlock(&g_bt_lock);
    }
  }
  return NULL;
}

void bridge_tap_init(BridgeReleaseFn release_fn) {
  pthread_mutex_lock(&g_bt_lock);
  g_release_fn = release_fn;
  pthread_mutex_unlock(&g_bt_lock);
}

void bridge_tap_set_config(int active, int req_w, int req_h, int max_fps) {
  pthread_mutex_lock(&g_bt_lock);
  atomic_store_explicit(&g_bt_active, active ? 1 : 0, memory_order_release);
  g_bt_req_w = active ? req_w : 0;
  g_bt_req_h = active ? req_h : 0;
  g_bt_max_fps = max_fps > 0 ? max_fps : 30;
  if (active && !g_bt_started) {
    pthread_t t;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    if (pthread_create(&t, &attr, tap_worker_main, NULL) == 0) g_bt_started = 1;
    pthread_attr_destroy(&attr);
  }
  if (!active) {
    struct PendingFrame old = g_pending;
    g_pending.valid = 0;
    g_pending.buffer = NULL;
    g_pending.fence = -1;
    pthread_cond_broadcast(&g_bt_out_cond);
    pthread_mutex_unlock(&g_bt_lock);
    drop_pending_unlocked(&old);
    return;
  }
  pthread_mutex_unlock(&g_bt_lock);
}

int bridge_tap_is_active(void) {
  return atomic_load_explicit(&g_bt_active, memory_order_acquire) != 0;
}

void bridge_tap_submit(AHardwareBuffer* buffer, uint32_t src_w, uint32_t src_h, int fence,
                       uint32_t generation, uint32_t seq, int forward_fence, int own_release) {
  if (!buffer) {
    if (own_release && g_release_fn) g_release_fn(generation, seq, fence, forward_fence);
    else if (fence >= 0) close(fence);
    return;
  }
  AHardwareBuffer_acquire(buffer);
  pthread_mutex_lock(&g_bt_lock);
  struct PendingFrame evicted = g_pending;
  g_pending = (struct PendingFrame){
      .valid = 1,
      .buffer = buffer,
      .src_w = src_w,
      .src_h = src_h,
      .fence = fence,
      .generation = generation,
      .seq = seq,
      .forward_fence = forward_fence,
      .own_release = own_release,
  };
  pthread_cond_signal(&g_bt_work_cond);
  pthread_mutex_unlock(&g_bt_lock);
  drop_pending_unlocked(&evicted);
}

int bridge_tap_wait_frame(uint8_t* dst, int dst_cap, uint32_t* last_seq,
                          int* out_w, int* out_h, int* out_flags, int timeout_ms) {
  struct timespec until;
  clock_gettime(CLOCK_REALTIME, &until);
  until.tv_sec += timeout_ms / 1000;
  until.tv_nsec += (long)(timeout_ms % 1000) * 1000000L;
  if (until.tv_nsec >= 1000000000L) {
    until.tv_sec += 1;
    until.tv_nsec -= 1000000000L;
  }

  pthread_mutex_lock(&g_bt_lock);
  while (atomic_load_explicit(&g_bt_active, memory_order_acquire) && g_out_seq == *last_seq) {
    int rc = pthread_cond_timedwait(&g_bt_out_cond, &g_bt_lock, &until);
    if (rc == ETIMEDOUT) break;
  }
  if (!atomic_load_explicit(&g_bt_active, memory_order_acquire) || g_out_seq == *last_seq || g_out_len <= 0) {
    pthread_mutex_unlock(&g_bt_lock);
    return 0;
  }
  *out_w = g_out_w;
  *out_h = g_out_h;
  *out_flags = g_out_flags;
  if (dst_cap < g_out_len) {
    pthread_mutex_unlock(&g_bt_lock);
    return -1;
  }
  memcpy(dst, g_out_pixels, (size_t)g_out_len);
  const int len = g_out_len;
  *last_seq = g_out_seq;
  pthread_mutex_unlock(&g_bt_lock);
  return len;
}
