#include <stdlib.h>
#include <string.h>
#include <pthread.h>

#include <android/bitmap.h>
#include <android/data_space.h>
#include <android/log.h>

#include <GLES2/gl2.h>
#include <jni.h>

#define TAG "ImageDecoder_wrapper"

#include "ehviewer.h"

#define IMAGE_TILE_MAX_SIZE (1024 * 1024)

static pthread_mutex_t tile_buffer_mutex = PTHREAD_MUTEX_INITIALIZER;
static char *tile_buffer = NULL;
static size_t tile_buffer_cap = 0;

static char *ensure_tile_buffer(size_t needed_bytes) {
    if (needed_bytes <= tile_buffer_cap && tile_buffer != NULL) {
        return tile_buffer;
    }
    char *grown = (char *) realloc(tile_buffer, needed_bytes);
    if (!grown) {
        return NULL;
    }
    tile_buffer = grown;
    tile_buffer_cap = needed_bytes;
    return tile_buffer;
}

static bool copyPixelsWithStride(const void *src, int src_w, int src_h, int src_stride,
                                 int src_x, int src_y,
                                 void *dst, int dst_w, int dst_h, int dst_x, int dst_y,
                                 int width, int height) {
    int left;
    int line;
    size_t line_stride;
    size_t dst_row_stride;
    size_t src_pos;
    size_t dst_pos;

    if (src_stride < src_w * 4) {
        return false;
    }

    // Sanitize
    if (src_x < 0) {
        width -= src_x;
        dst_x -= src_x;
        src_x = 0;
    }
    if (dst_x < 0) {
        width -= dst_x;
        src_x -= dst_x;
        dst_x = 0;
    }
    if (width <= 0) {
        return false;
    }
    if (src_y < 0) {
        height -= src_y;
        dst_y -= src_y;
        src_y = 0;
    }
    if (dst_y < 0) {
        height -= dst_y;
        src_y -= dst_y;
        dst_y = 0;
    }
    if (height <= 0) {
        return false;
    }
    left = src_x + width - src_w;
    if (left > 0) {
        width -= left;
    }
    left = dst_x + width - dst_w;
    if (left > 0) {
        width -= left;
    }
    if (width <= 0) {
        return false;
    }
    left = src_y + height - src_h;
    if (left > 0) {
        height -= left;
    }
    left = dst_y + height - dst_h;
    if (left > 0) {
        height -= left;
    }
    if (height <= 0) {
        return false;
    }

    line_stride = (size_t) width * 4;
    dst_row_stride = (size_t) dst_w * 4;
    src_pos = (size_t) src_y * (size_t) src_stride + (size_t) src_x * 4;
    dst_pos = (size_t) dst_y * dst_row_stride + (size_t) dst_x * 4;

    const char *src_bytes = (const char *) src;
    char *dst_bytes = (char *) dst;
    for (line = 0; line < height; line++) {
        memcpy(dst_bytes + dst_pos, src_bytes + src_pos, line_stride);
        dst_pos += dst_row_stride;
        src_pos += (size_t) src_stride;
    }

    return true;
}

bool copyPixels(const void *src, int src_w, int src_h, int src_x, int src_y,
                 void *dst, int dst_w, int dst_h, int dst_x, int dst_y,
                 int width, int height) {
    return copyPixelsWithStride(src, src_w, src_h, src_w * 4, src_x, src_y,
                                dst, dst_w, dst_h, dst_x, dst_y, width, height);
}

static void uploadBitmapTile(JNIEnv *env, jobject bitmap, jboolean init,
                             jint offset_x, jint offset_y,
                             jint copy_width, jint copy_height,
                             jint tex_width, jint tex_height) {
    if (copy_width <= 0 || copy_height <= 0 || tex_width <= 0 || tex_height <= 0 ||
        (int64_t) copy_width * (int64_t) copy_height > IMAGE_TILE_MAX_SIZE ||
        (int64_t) tex_width * (int64_t) tex_height > IMAGE_TILE_MAX_SIZE) {
        return;
    }

    AndroidBitmapInfo info;
    void *pixels = NULL;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return;
    }
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) {
        return;
    }

    size_t needed = (size_t) copy_width * (size_t) copy_height * 4;
    pthread_mutex_lock(&tile_buffer_mutex);
    char *buf = ensure_tile_buffer(needed);
    if (!buf) {
        pthread_mutex_unlock(&tile_buffer_mutex);
        AndroidBitmap_unlockPixels(env, bitmap);
        return;
    }

    // 边界瓦片或裁剪区域超出源图时先清零缓冲，避免复用的 tile_buffer 残留旧像素
    if (offset_x < 0 || offset_y < 0 ||
        (int64_t) offset_x + copy_width > (int64_t) info.width ||
        (int64_t) offset_y + copy_height > (int64_t) info.height) {
        memset(buf, 0, needed);
    }

    copyPixelsWithStride(pixels, (int) info.width, (int) info.height, (int) info.stride,
                         offset_x, offset_y, buf, copy_width, copy_height, 0, 0,
                         copy_width, copy_height);
    AndroidBitmap_unlockPixels(env, bitmap);

    if (init) {
        if (copy_width == tex_width && copy_height == tex_height) {
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, tex_width, tex_height, 0, GL_RGBA,
                         GL_UNSIGNED_BYTE, buf);
        } else {
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, tex_width, tex_height, 0, GL_RGBA,
                         GL_UNSIGNED_BYTE, NULL);
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, copy_width, copy_height, GL_RGBA,
                            GL_UNSIGNED_BYTE, buf);
        }
    } else {
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, copy_width, copy_height, GL_RGBA,
                        GL_UNSIGNED_BYTE, buf);
    }
    pthread_mutex_unlock(&tile_buffer_mutex);
}

JNIEXPORT void JNICALL
Java_com_hippo_lib_image_ImageKt_nativeTexImage(JNIEnv *env, jclass clazz, jobject bitmap, jboolean init,
                                          jint offset_x, jint offset_y,
                                          jint copy_width, jint copy_height,
                                          jint tex_width, jint tex_height) {
    uploadBitmapTile(env, bitmap, init, offset_x, offset_y, copy_width, copy_height, tex_width, tex_height);
}

JNIEXPORT void JNICALL
Java_com_hippo_lib_image_Image_nativeRender(JNIEnv *env, jclass clazz, jobject srcBitmap, jint src_x,
                                            jint src_y, jobject dst, jint dst_x, jint dst_y, jint width,
                                            jint height) {
    AndroidBitmapInfo dstInfo;
    AndroidBitmapInfo srcInfo;
    void *srcPixels = NULL;
    void *dstPixels = NULL;

    AndroidBitmap_lockPixels(env, srcBitmap, &srcPixels);
    AndroidBitmap_lockPixels(env, dst, &dstPixels);
    AndroidBitmap_getInfo(env, srcBitmap, &srcInfo);
    AndroidBitmap_getInfo(env, dst, &dstInfo);

    copyPixels(srcPixels, srcInfo.width, srcInfo.height, src_x, src_y, dstPixels, dstInfo.width,
                dstInfo.height, dst_x, dst_y,
                width,
                height);

    AndroidBitmap_unlockPixels(env, dst);
    AndroidBitmap_unlockPixels(env, srcBitmap);
}

JNIEXPORT void JNICALL
Java_com_hippo_lib_image_Image_nativeTexImage(JNIEnv *env, jclass clazz, jobject bitmap, jboolean init,
                                              jint offset_x, jint offset_y, jint width, jint height) {
    uploadBitmapTile(env, bitmap, init, offset_x, offset_y, width, height, width, height);
}