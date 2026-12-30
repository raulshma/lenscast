#include <jni.h>
#include <stdint.h>

// The same reduced-resolution separable box filter and edge weights as
// SkinSmoothingEngine. Work directly on NV21, without widening a full frame
// or deinterleaving the chroma planes. One scratch plane holds horizontal
// averages. Each vertical average is consumed by its output block immediately.
static inline int clamp_index(int n, int size) {
    return n < 0 ? 0 : (n >= size ? size - 1 : n);
}

static void smooth_plane(uint8_t *data, int width, int height, int step,
                         int div, int radius, const int *weights, uint8_t *tmp) {
    const int cols = (width + div - 1) / div, rows = (height + div - 1) / div;
    const int window = 2 * radius + 1;
    for (int y = 0; y < rows; ++y) {
        const uint8_t *row = data + y * div * width * step;
        for (int x = 0; x < cols; ++x) {
            int sum = 0;
            for (int i = -radius; i <= radius; ++i)
                sum += row[clamp_index(x + i, cols) * div * step];
            tmp[y * cols + x] = sum / window;
        }
    }
    for (int y = 0; y < rows; ++y) {
        for (int x = 0; x < cols; ++x) {
            int sum = 0;
            for (int i = -radius; i <= radius; ++i)
                sum += tmp[clamp_index(y + i, rows) * cols + x];
            const int mean = sum / window;
            for (int j = 0; j < div && y * div + j < height; ++j) {
                uint8_t *p = data + ((y * div + j) * width + x * div) * step;
                for (int k = 0; k < div && x * div + k < width; ++k) {
                    const int delta = mean - p[k * step];
                    p[k * step] += delta * weights[delta < 0 ? -delta : delta] / 256;
                }
            }
        }
    }
}

JNIEXPORT jboolean JNICALL
Java_com_raulshma_lenscast_core_NeonRotation_smoothNv21(
        JNIEnv *env, jobject self, jbyteArray frame, jbyteArray scratch,
        jint w, jint h, jint radius, jint strength) {
    (void)self;
    if (!frame || !scratch || w < 4 || h < 4 || w % 2 || h % 2 ||
        radius < 1 || radius > 3 || strength < 1 || strength > 100 ||
        (*env)->IsSameObject(env, frame, scratch)) return JNI_FALSE;
    const int64_t size = (int64_t)w * h;
    if (size + size / 2 > (*env)->GetArrayLength(env, frame)) return JNI_FALSE;
    const int div = w >= 640 ? 4 : 2;
    if (((w + div - 1) / div) * ((h + div - 1) / div) >
        (*env)->GetArrayLength(env, scratch)) return JNI_FALSE;
    int weights[256] = {0};
    for (int i = 0; i < 96; ++i)
        weights[i] = (255 - i * 255 / 96) * strength / 100 * 256 / 255;

    uint8_t *tmp = (*env)->GetPrimitiveArrayCritical(env, scratch, NULL);
    if (!tmp) return JNI_FALSE;
    uint8_t *data = (*env)->GetPrimitiveArrayCritical(env, frame, NULL);
    if (data) {
        smooth_plane(data, w, h, 1, div, radius, weights, tmp);
        for (int c = 0; c < 2; ++c)
            smooth_plane(data + size + c, w / 2, h / 2, 2, 2, 1, weights, tmp);
        (*env)->ReleasePrimitiveArrayCritical(env, frame, data, 0);
    }
    (*env)->ReleasePrimitiveArrayCritical(env, scratch, tmp, JNI_ABORT);
    return data ? JNI_TRUE : JNI_FALSE;
}
