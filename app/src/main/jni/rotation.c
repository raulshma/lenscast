#include <arm_neon.h>
#include <jni.h>
#include <stdint.h>

// Transpose 8x8 luma bytes. Reading bottom-up gives a clockwise turn;
// writing rows in reverse order gives a counterclockwise turn.
static inline void luma_tile(const uint8_t *src, int step, uint8_t *dst, int stride) {
    uint8x8x2_t pairs[4];
    for (int i = 0; i < 4; ++i) {
        pairs[i] = vtrn_u8(vld1_u8(src + 2*i*step), vld1_u8(src + (2*i+1)*step));
    }
    for (int i = 0; i < 2; ++i) {
        uint16x4x2_t top = vtrn_u16(vreinterpret_u16_u8(pairs[0].val[i]),
                                    vreinterpret_u16_u8(pairs[1].val[i]));
        uint16x4x2_t bottom = vtrn_u16(vreinterpret_u16_u8(pairs[2].val[i]),
                                       vreinterpret_u16_u8(pairs[3].val[i]));
        for (int j = 0; j < 2; ++j) {
            uint32x2x2_t rows = vtrn_u32(vreinterpret_u32_u16(top.val[j]),
                                         vreinterpret_u32_u16(bottom.val[j]));
            int row = i + 2*j;
            vst1_u8(dst + row*stride, vreinterpret_u8_u32(rows.val[0]));
            vst1_u8(dst + (row+4)*stride, vreinterpret_u8_u32(rows.val[1]));
        }
    }
}

// Transpose 4x4 chroma pairs. Reverse bytes within each pair for VU -> UV.
static inline void chroma_tile(const uint8_t *src, int step, uint8_t *dst, int stride) {
    uint16x4_t rows[4];
    for (int i = 0; i < 4; ++i) {
        rows[i] = vreinterpret_u16_u8(vrev16_u8(vld1_u8(src + i*step)));
    }
    uint16x4x2_t a = vtrn_u16(rows[0], rows[1]);
    uint16x4x2_t b = vtrn_u16(rows[2], rows[3]);
    for (int i = 0; i < 2; ++i) {
        uint32x2x2_t out = vtrn_u32(vreinterpret_u32_u16(a.val[i]), vreinterpret_u32_u16(b.val[i]));
        vst1_u8(dst + i*stride, vreinterpret_u8_u32(out.val[0]));
        vst1_u8(dst + (i+2)*stride, vreinterpret_u8_u32(out.val[1]));
    }
}

static void rotate_plane(const uint8_t *src, uint8_t *dst, int w, int h, int cw, int chroma) {
    const int step = cw ? -w : w;
    const int stride = cw ? h : -h;
    const int bytes = chroma ? 2 : 1;
    // Keep a small block of destination rows hot while walking source strips.
    for (int left = 0; left < w; left += 64) {
        for (int y = 0; y < h; y += 8) {
            int sy = (cw ? y + 8 - bytes : y) / bytes;
            int dx = cw ? h - y - 8 : y;
            for (int x = left; x < left + 64 && x < w; x += 8) {
                int dy = (cw ? x : w - x - bytes) / bytes;
                const uint8_t *in = src + sy*w + x;
                uint8_t *out = dst + dy*h + dx;
                if (chroma) chroma_tile(in, step, out, stride);
                else luma_tile(in, step, out, stride);
            }
        }
    }
}

JNIEXPORT jboolean JNICALL
Java_com_raulshma_lenscast_core_NeonRotation_rotate(
        JNIEnv *env, jobject self, jbyteArray source, jbyteArray target, jint w, jint h, jboolean cw) {
    (void)self;
    if (!source || !target || w <= 0 || h <= 0 || w % 8 || h % 8 ||
        (*env)->IsSameObject(env, source, target)) return JNI_FALSE;
    int64_t pixels = (int64_t)w * h;
    int64_t size = pixels + pixels / 2;
    if (size > (*env)->GetArrayLength(env, source) ||
        size > (*env)->GetArrayLength(env, target)) return JNI_FALSE;

    jbyte *src = (*env)->GetByteArrayElements(env, source, NULL);
    if (!src) return JNI_FALSE;
    jbyte *dst = (*env)->GetByteArrayElements(env, target, NULL);
    if (dst) {
        rotate_plane((uint8_t *)src, (uint8_t *)dst, w, h, cw, 0);
        rotate_plane((uint8_t *)src + pixels, (uint8_t *)dst + pixels, w, h, cw, 1);
        (*env)->ReleaseByteArrayElements(env, target, dst, 0);
    }
    (*env)->ReleaseByteArrayElements(env, source, src, JNI_ABORT);
    return dst ? JNI_TRUE : JNI_FALSE;
}

// Direct camera slices begin at the crop origin. The final sample can be
// the last accessible byte, so leave the last pair for the scalar tail.
JNIEXPORT jboolean JNICALL
Java_com_raulshma_lenscast_core_NeonRotation_packChroma(
        JNIEnv *env, jobject self, jobject uPlane, jobject vPlane, jbyteArray target,
        jint w, jint h, jint stride) {
    (void)self;
    if (!uPlane || !vPlane || !target || w <= 0 || h <= 0 ||
        w % 2 || h % 2 || stride < w) return JNI_FALSE;
    int64_t pixels = (int64_t)w * h;
    int64_t needed = (int64_t)(h / 2 - 1) * stride + w - 1;
    if (pixels + pixels / 2 != (*env)->GetArrayLength(env, target) ||
        needed > (*env)->GetDirectBufferCapacity(env, uPlane) ||
        needed > (*env)->GetDirectBufferCapacity(env, vPlane)) return JNI_FALSE;
    const uint8_t *u = (*env)->GetDirectBufferAddress(env, uPlane);
    const uint8_t *v = (*env)->GetDirectBufferAddress(env, vPlane);
    if (!u || !v) return JNI_FALSE;
    jbyte *frame = (*env)->GetByteArrayElements(env, target, NULL);
    if (!frame) return JNI_FALSE;
    uint8_t *out = (uint8_t *)frame + pixels;
    for (int row = 0; row < h / 2; ++row) {
        int64_t base = (int64_t)row * stride;
        int x = 0;
        for (; x + 32 < w; x += 32) {
            uint8x16x2_t vu;
            vu.val[0] = vld2q_u8(v + base + x).val[0];
            vu.val[1] = vld2q_u8(u + base + x).val[0];
            vst2q_u8(out + x, vu);
        }
        for (; x < w; x += 2) {
            out[x] = v[base + x];
            out[x + 1] = u[base + x];
        }
        out += w;
    }
    (*env)->ReleaseByteArrayElements(env, target, frame, 0);
    return JNI_TRUE;
}
