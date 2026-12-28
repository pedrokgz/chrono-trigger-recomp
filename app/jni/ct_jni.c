/*
 * ctnative — JNI bridge between the Chrono Trigger mobile app and the
 * Snes9x 1.63 libretro core (libretro.so), loaded with dlopen/dlsym so the
 * upstream core build stays untouched.
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <pthread.h>
#include <dlfcn.h>
#include <android/log.h>
#include "libretro.h"

#define TAG "CTNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/* ---------- libretro core function pointers ---------- */
typedef void (*fn_void)(void);
typedef void (*fn_set_env)(retro_environment_t);
typedef void (*fn_set_video)(retro_video_refresh_t);
typedef void (*fn_set_audio)(retro_audio_sample_t);
typedef void (*fn_set_audio_batch)(retro_audio_sample_batch_t);
typedef void (*fn_set_poll)(retro_input_poll_t);
typedef void (*fn_set_state)(retro_input_state_t);
typedef bool (*fn_load_game)(const struct retro_game_info *);
typedef void (*fn_set_port)(unsigned, unsigned);
typedef void *(*fn_mem_data)(unsigned);
typedef size_t (*fn_mem_size)(unsigned);
typedef void (*fn_get_av)(struct retro_system_av_info *);

static void *g_core = NULL;
static fn_void p_retro_init, p_retro_deinit, p_retro_unload_game, p_retro_run, p_retro_reset;
static fn_set_env p_retro_set_environment;
static fn_set_video p_retro_set_video_refresh;
static fn_set_audio p_retro_set_audio_sample;
static fn_set_audio_batch p_retro_set_audio_sample_batch;
static fn_set_poll p_retro_set_input_poll;
static fn_set_state p_retro_set_input_state;
static fn_load_game p_retro_load_game;
static fn_set_port p_retro_set_controller_port_device;
static fn_mem_data p_retro_get_memory_data;
static fn_mem_size p_retro_get_memory_size;
static fn_get_av p_retro_get_system_av_info;

static int load_core(void)
{
    if (g_core) return 1;
    g_core = dlopen("libretro.so", RTLD_NOW | RTLD_LOCAL);
    if (!g_core) {
        LOGE("dlopen(libretro.so) failed: %s", dlerror());
        return 0;
    }
#define SYM(name) do { \
        *(void **)(&p_##name) = dlsym(g_core, #name); \
        if (!p_##name) { LOGE("missing symbol %s", #name); return 0; } \
    } while (0)
    SYM(retro_init);
    SYM(retro_deinit);
    SYM(retro_unload_game);
    SYM(retro_run);
    SYM(retro_reset);
    SYM(retro_set_environment);
    SYM(retro_set_video_refresh);
    SYM(retro_set_audio_sample);
    SYM(retro_set_audio_sample_batch);
    SYM(retro_set_input_poll);
    SYM(retro_set_input_state);
    SYM(retro_load_game);
    SYM(retro_set_controller_port_device);
    SYM(retro_get_memory_data);
    SYM(retro_get_memory_size);
    SYM(retro_get_system_av_info);
#undef SYM
    LOGI("libretro.so loaded");
    return 1;
}

/* ---------- state ---------- */
#define FB_STRIDE 512
#define FB_MAX_H 512
#define AUDIO_RING_FRAMES 65536

static volatile int g_inited = 0;
static char g_rom_path[2048];
static char g_save_dir[1024];
static char g_sys_dir[1024];
static volatile uint32_t g_input_mask = 0;
static int g_pixel_format = RETRO_PIXEL_FORMAT_0RGB1555;

static uint16_t *g_frames[2] = { NULL, NULL };
static pthread_mutex_t g_frame_mutex = PTHREAD_MUTEX_INITIALIZER;
static volatile int g_front = 0;
static volatile int g_width = 256;
static volatile int g_height = 224;
static volatile int g_has_frame = 0;
static volatile int g_frame_new = 0;

static int16_t *g_audio_ring = NULL;
static pthread_mutex_t g_audio_mutex = PTHREAD_MUTEX_INITIALIZER;
static int g_audio_read = 0, g_audio_write = 0, g_audio_count = 0;
static volatile int g_audio_dropped = 0;

/* ---------- video/audio/input callbacks ---------- */
static void cb_video(const void *data, unsigned width, unsigned height, size_t pitch)
{
    if (!data || !g_frames[0]) return;
    if (width > FB_STRIDE) width = FB_STRIDE;
    if (height > FB_MAX_H) height = FB_MAX_H;
    pthread_mutex_lock(&g_frame_mutex);
    int back = 1 - g_front;
    uint16_t *dst = g_frames[back];
    const uint8_t *src = (const uint8_t *)data;
    if (g_pixel_format == RETRO_PIXEL_FORMAT_RGB565) {
        for (unsigned y = 0; y < height; y++)
            memcpy(dst + (size_t)y * FB_STRIDE, src + (size_t)y * pitch, width * 2);
    } else if (g_pixel_format == RETRO_PIXEL_FORMAT_XRGB8888) {
        for (unsigned y = 0; y < height; y++) {
            const uint32_t *s = (const uint32_t *)(src + (size_t)y * pitch);
            uint16_t *d = dst + (size_t)y * FB_STRIDE;
            for (unsigned x = 0; x < width; x++) {
                uint32_t p = s[x];
                d[x] = (uint16_t)(((p >> 8) & 0xF800) | ((p >> 5) & 0x07E0) | ((p >> 3) & 0x001F));
            }
        }
    } else { /* 0RGB1555 */
        for (unsigned y = 0; y < height; y++) {
            const uint16_t *s = (const uint16_t *)(src + (size_t)y * pitch);
            uint16_t *d = dst + (size_t)y * FB_STRIDE;
            for (unsigned x = 0; x < width; x++) {
                uint16_t p = s[x];
                unsigned r = (p >> 10) & 0x1F, g = (p >> 5) & 0x1F, b = p & 0x1F;
                d[x] = (uint16_t)((r << 11) | (g << 6) | b);
            }
        }
    }
    g_width = (int)width;
    g_height = (int)height;
    g_front = back;
    g_has_frame = 1;
    g_frame_new = 1;
    pthread_mutex_unlock(&g_frame_mutex);
}

static void audio_push(const int16_t *data, size_t frames)
{
    if (!g_audio_ring || frames == 0) return;
    pthread_mutex_lock(&g_audio_mutex);
    if ((int)frames > AUDIO_RING_FRAMES) {
        data += (frames - AUDIO_RING_FRAMES) * 2;
        frames = AUDIO_RING_FRAMES;
    }
    if (g_audio_count + (int)frames > AUDIO_RING_FRAMES) {
        int drop = g_audio_count + (int)frames - AUDIO_RING_FRAMES;
        g_audio_read = (g_audio_read + drop) % AUDIO_RING_FRAMES;
        g_audio_count -= drop;
        g_audio_dropped += drop;
    }
    for (size_t i = 0; i < frames; i++) {
        int idx = (g_audio_write + (int)i) % AUDIO_RING_FRAMES;
        g_audio_ring[idx * 2 + 0] = data[i * 2 + 0];
        g_audio_ring[idx * 2 + 1] = data[i * 2 + 1];
    }
    g_audio_write = (g_audio_write + (int)frames) % AUDIO_RING_FRAMES;
    g_audio_count += (int)frames;
    pthread_mutex_unlock(&g_audio_mutex);
}

static void cb_audio_sample(int16_t left, int16_t right)
{
    int16_t s[2] = { left, right };
    audio_push(s, 1);
}

static size_t cb_audio_batch(const int16_t *data, size_t frames)
{
    audio_push(data, frames);
    return frames;
}

static void cb_input_poll(void) {}

static int16_t cb_input_state(unsigned port, unsigned device, unsigned index, unsigned id)
{
    if (port == 0 && device == RETRO_DEVICE_JOYPAD && index == 0 && id <= 11)
        return (int16_t)((g_input_mask >> id) & 1);
    return 0;
}

/* ---------- core options (libretro variables) ---------- */
static const char *var_value(const char *key)
{
    if (!strcmp(key, "snes9x_region")) return "auto";
    if (!strcmp(key, "snes9x_aspect")) return "4:3";
    if (!strcmp(key, "snes9x_overscan")) return "enabled";
    if (!strcmp(key, "snes9x_gfx_hires")) return "enabled";
    if (!strcmp(key, "snes9x_hires_blend")) return "disabled";
    if (!strcmp(key, "snes9x_blargg")) return "disabled";
    if (!strcmp(key, "snes9x_audio_interpolation")) return "gaussian";
    if (!strcmp(key, "snes9x_up_down_allowed")) return "disabled";
    if (!strcmp(key, "snes9x_overclock_superfx")) return "100%";
    if (!strcmp(key, "snes9x_overclock_cycles")) return "disabled";
    if (!strcmp(key, "snes9x_reduce_sprite_flicker")) return "disabled";
    if (!strcmp(key, "snes9x_randomize_memory")) return "disabled";
    if (!strcmp(key, "snes9x_block_invalid_vram_access")) return "enabled";
    if (!strcmp(key, "snes9x_echo_buffer_hack")) return "disabled";
    if (!strcmp(key, "snes9x_show_lightgun_settings")) return "disabled";
    if (!strcmp(key, "snes9x_show_advanced_av_settings")) return "disabled";
    if (!strcmp(key, "snes9x_gfx_clip")) return "enabled";
    if (!strcmp(key, "snes9x_gfx_transp")) return "enabled";
    if (!strncmp(key, "snes9x_layer_", 13)) return "enabled";
    if (!strncmp(key, "snes9x_sndchan_", 15)) return "enabled";
    return NULL;
}

static bool cb_environment(unsigned cmd, void *data)
{
    switch (cmd) {
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT: {
            const enum retro_pixel_format *fmt = (const enum retro_pixel_format *)data;
            if (*fmt == RETRO_PIXEL_FORMAT_RGB565 || *fmt == RETRO_PIXEL_FORMAT_XRGB8888 ||
                *fmt == RETRO_PIXEL_FORMAT_0RGB1555) {
                g_pixel_format = (int)*fmt;
                LOGI("pixel format set: %d", g_pixel_format);
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY: {
            const char **dir = (const char **)data;
            *dir = g_sys_dir;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY: {
            const char **dir = (const char **)data;
            *dir = g_save_dir;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            struct retro_variable *var = (struct retro_variable *)data;
            const char *v = var_value(var->key);
            var->value = v;
            return v != NULL;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
            if (data) *(bool *)data = false;
            return true;
        case RETRO_ENVIRONMENT_GET_CAN_DUPE:
            if (data) *(bool *)data = true;
            return true;
        case RETRO_ENVIRONMENT_SET_GEOMETRY:
        case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO:
        case RETRO_ENVIRONMENT_SET_PERFORMANCE_LEVEL:
        case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
        case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
        case RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS:
        case RETRO_ENVIRONMENT_SET_SUBSYSTEM_INFO:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_DISPLAY:
            return true;
        default:
            return false;
    }
}

/* ---------- JNI API ---------- */
JNIEXPORT jboolean JNICALL Java_com_chronotrigger_mobile_Native_init(
        JNIEnv *env, jclass cls, jstring jrom, jstring jsave, jstring jsys)
{
    (void)cls;
    if (g_inited) return JNI_TRUE;
    if (!load_core()) return JNI_FALSE;
    const char *s;
    s = (*env)->GetStringUTFChars(env, jrom, NULL);
    if (!s) return JNI_FALSE;
    snprintf(g_rom_path, sizeof(g_rom_path), "%s", s);
    (*env)->ReleaseStringUTFChars(env, jrom, s);
    s = (*env)->GetStringUTFChars(env, jsave, NULL);
    if (!s) return JNI_FALSE;
    snprintf(g_save_dir, sizeof(g_save_dir), "%s", s);
    (*env)->ReleaseStringUTFChars(env, jsave, s);
    s = (*env)->GetStringUTFChars(env, jsys, NULL);
    if (!s) return JNI_FALSE;
    snprintf(g_sys_dir, sizeof(g_sys_dir), "%s", s);
    (*env)->ReleaseStringUTFChars(env, jsys, s);

    if (!g_frames[0]) g_frames[0] = (uint16_t *)calloc((size_t)FB_STRIDE * FB_MAX_H, 2);
    if (!g_frames[1]) g_frames[1] = (uint16_t *)calloc((size_t)FB_STRIDE * FB_MAX_H, 2);
    if (!g_audio_ring) g_audio_ring = (int16_t *)calloc((size_t)AUDIO_RING_FRAMES * 2, sizeof(int16_t));
    if (!g_frames[0] || !g_frames[1] || !g_audio_ring) {
        LOGE("out of memory allocating buffers");
        return JNI_FALSE;
    }
    g_pixel_format = RETRO_PIXEL_FORMAT_0RGB1555;
    g_front = 0;
    g_width = 256;
    g_height = 224;
    g_has_frame = 0;
    g_frame_new = 0;
    g_input_mask = 0;
    g_audio_read = g_audio_write = g_audio_count = 0;
    g_audio_dropped = 0;
    memset(g_frames[0], 0, (size_t)FB_STRIDE * FB_MAX_H * 2);
    memset(g_frames[1], 0, (size_t)FB_STRIDE * FB_MAX_H * 2);

    p_retro_set_environment(cb_environment);
    p_retro_set_video_refresh(cb_video);
    p_retro_set_audio_sample(cb_audio_sample);
    p_retro_set_audio_sample_batch(cb_audio_batch);
    p_retro_set_input_poll(cb_input_poll);
    p_retro_set_input_state(cb_input_state);
    p_retro_init();

    struct retro_game_info game;
    memset(&game, 0, sizeof(game));
    game.path = g_rom_path;
    if (!p_retro_load_game(&game)) {
        LOGE("retro_load_game failed: %s", g_rom_path);
        p_retro_deinit();
        return JNI_FALSE;
    }
    p_retro_set_controller_port_device(0, RETRO_DEVICE_JOYPAD);
    p_retro_set_controller_port_device(1, RETRO_DEVICE_JOYPAD);

    struct retro_system_av_info av;
    memset(&av, 0, sizeof(av));
    p_retro_get_system_av_info(&av);
    LOGI("core loaded rom=%s fps=%.4f sr=%.0f geom=%ux%u max=%ux%u save_dir=%s",
         g_rom_path, av.timing.fps, av.timing.sample_rate,
         av.geometry.base_width, av.geometry.base_height,
         av.geometry.max_width, av.geometry.max_height, g_save_dir);
    g_inited = 1;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_chronotrigger_mobile_Native_run(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    if (g_inited) p_retro_run();
}

JNIEXPORT void JNICALL Java_com_chronotrigger_mobile_Native_setInput(JNIEnv *env, jclass cls, jint mask)
{
    (void)env; (void)cls;
    g_input_mask = (uint32_t)mask & 0xFFF;
}

JNIEXPORT jint JNICALL Java_com_chronotrigger_mobile_Native_readAudio(JNIEnv *env, jclass cls, jshortArray out, jint maxFrames)
{
    (void)cls;
    if (!g_audio_ring || !out) return 0;
    jint n = 0;
    int n1 = 0, n2 = 0;
    pthread_mutex_lock(&g_audio_mutex);
    n = g_audio_count < maxFrames ? g_audio_count : maxFrames;
    if (n > 0) {
        n1 = AUDIO_RING_FRAMES - g_audio_read;
        if (n1 > n) n1 = n;
        n2 = n - n1;
        (*env)->SetShortArrayRegion(env, out, 0, n1 * 2, (const jshort *)(g_audio_ring + g_audio_read * 2));
        if (n2 > 0)
            (*env)->SetShortArrayRegion(env, out, n1 * 2, n2 * 2, (const jshort *)g_audio_ring);
        g_audio_read = (g_audio_read + n) % AUDIO_RING_FRAMES;
        g_audio_count -= n;
    }
    pthread_mutex_unlock(&g_audio_mutex);
    return n;
}

JNIEXPORT jboolean JNICALL Java_com_chronotrigger_mobile_Native_isNewFrame(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return g_frame_new ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_chronotrigger_mobile_Native_copyFrame(JNIEnv *env, jclass cls, jobject dst)
{
    (void)cls;
    if (!g_inited || !dst) return;
    uint8_t *out = (uint8_t *)(*env)->GetDirectBufferAddress(env, dst);
    if (!out) return;
    pthread_mutex_lock(&g_frame_mutex);
    if (g_has_frame) {
        int w = g_width, h = g_height;
        const uint16_t *src = g_frames[g_front];
        for (int y = 0; y < h; y++)
            memcpy(out + (size_t)y * w * 2, src + (size_t)y * FB_STRIDE, (size_t)w * 2);
    }
    g_frame_new = 0;
    pthread_mutex_unlock(&g_frame_mutex);
}

JNIEXPORT jint JNICALL Java_com_chronotrigger_mobile_Native_frameWidth(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return g_width;
}

JNIEXPORT jint JNICALL Java_com_chronotrigger_mobile_Native_frameHeight(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return g_height;
}

JNIEXPORT jbyteArray JNICALL Java_com_chronotrigger_mobile_Native_getSram(JNIEnv *env, jclass cls)
{
    (void)cls;
    if (!g_inited) return NULL;
    size_t size = p_retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    void *data = p_retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    if (!data || size == 0 || size > (1u << 20)) return NULL;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)size);
    if (!arr) return NULL;
    (*env)->SetByteArrayRegion(env, arr, 0, (jsize)size, (const jbyte *)data);
    return arr;
}

JNIEXPORT void JNICALL Java_com_chronotrigger_mobile_Native_setSram(JNIEnv *env, jclass cls, jbyteArray arr)
{
    (void)cls;
    if (!g_inited || !arr) return;
    size_t size = p_retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    void *data = p_retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    if (!data || size == 0) return;
    jsize len = (*env)->GetArrayLength(env, arr);
    if ((size_t)len > size) len = (jsize)size;
    (*env)->GetByteArrayRegion(env, arr, 0, len, (jbyte *)data);
}

JNIEXPORT jint JNICALL Java_com_chronotrigger_mobile_Native_audioDropped(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return g_audio_dropped;
}

JNIEXPORT void JNICALL Java_com_chronotrigger_mobile_Native_reset(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    if (g_inited) p_retro_reset();
}

JNIEXPORT void JNICALL Java_com_chronotrigger_mobile_Native_shutdown(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    if (g_inited) {
        g_inited = 0;
        p_retro_unload_game();
        p_retro_deinit();
        LOGI("core shutdown");
    }
}
