package com.raulshma.lenscast.core;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

/** Standalone JNI test for the packaged arm64 library. No camera or app data needed. */
public final class NeonRotation {
    private native boolean rotate(byte[] src, byte[] dst, int width, int height, boolean clockwise, boolean expand);

    private boolean rotate(byte[] src, byte[] dst, int w, int h, boolean cw) {
        return rotate(src, dst, w, h, cw, false);
    }

    private void checkExpansion(int w, int h) {
        int ow = h / 3 * 4, oh = w / 3 * 4;
        byte[] src = new byte[w * h * 3 / 2];
        new Random(w).nextBytes(src);
        byte[] original = src.clone();
        byte[] dst = new byte[ow * oh * 3 / 2];
        if (rotate(src, new byte[dst.length - 1], w, h, true, true)
                || rotate(src, dst, 8, 8, true, true)) {
            throw new AssertionError("Invalid expansion accepted");
        }
        for (boolean cw : new boolean[]{true, false}) {
            if (!rotate(src, dst, w, h, cw, true) || !Arrays.equals(src, original)) {
                throw new AssertionError("Expansion failed or modified source");
            }
            for (int b = 1; b <= 2; b++) {
                for (int y = 0; y < oh / b; y++) {
                    for (int x = 0; x < ow / b; x++) {
                        int rx = x * h / ow, ry = y * w / oh;
                        int sx = cw ? ry : w / b - 1 - ry;
                        int sy = cw ? h / b - 1 - rx : rx;
                        int in = (b - 1) * w * h + sy * w + sx * b;
                        int out = (b - 1) * ow * oh + y * ow + x * b;
                        for (int k = 0; k < b; k++) {
                            if (src[in + b - 1 - k] != dst[out + k]) {
                                throw new AssertionError("Expansion mismatch at " + x + "," + y);
                            }
                        }
                    }
                }
            }
        }
        System.out.println(w + "x" + h + " passed both turns with 4/3 expansion");
    }

    private native boolean packChroma(ByteBuffer u, ByteBuffer v, byte[] dst, int w, int h, int stride);

    private void checkChroma(int w, int h, int stride, boolean shared) {
        int n = (h / 2 - 1) * stride + w - 1;
        ByteBuffer data = ByteBuffer.allocateDirect(n + 8);
        data.position(7);
        ByteBuffer v = data.slice();
        v.limit(n);
        v = v.slice();
        data.position(8);
        ByteBuffer u = shared ? data.slice() : ByteBuffer.allocateDirect(n);
        int pixels = w * h;
        byte[] dst = new byte[pixels + pixels / 2];
        Arrays.fill(dst, (byte) 47);
        byte[] expected = dst.clone();
        for (int row = 0; row < h / 2; row++) {
            for (int x = 0; x < w; x += 2) {
                int src = row * stride + x;
                int out = pixels + row * w + x;
                v.put(src, expected[out] = (byte) (src * 7));
                u.put(src, expected[out + 1] = (byte) (src * 13 + 3));
            }
        }
        if (!packChroma(u, v, dst, w, h, stride) || !Arrays.equals(expected, dst)) {
            throw new AssertionError("Chroma pack mismatch at width " + w);
        }
        u.limit(n - 1);
        if (packChroma(u.slice(), v, dst, w, h, stride)
                || packChroma(u, v, dst, w, h, w - 1)
                || packChroma(u, v, new byte[1], w, h, stride)) {
            throw new AssertionError("Invalid chroma layout accepted");
        }
        System.out.println(w + "x" + h + " passed chroma packing, shared=" + shared);
    }

    private void check(int w, int h) {
        int pixels = w * h;
        byte[] src = new byte[pixels + pixels / 2];
        new Random(pixels).nextBytes(src);
        byte[] original = src.clone();
        byte[] dst = new byte[src.length];
        for (boolean cw : new boolean[]{true, false}) {
            if (!rotate(src, dst, w, h, cw)) throw new AssertionError("Native rotation declined");
            if (!Arrays.equals(original, src)) throw new AssertionError("Source modified");
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int dx = cw ? h - 1 - y : y;
                    int dy = cw ? x : w - 1 - x;
                    if (src[y * w + x] != dst[dy * h + dx]) {
                        throw new AssertionError("Luma mismatch at " + x + "," + y);
                    }
                    if ((x | y) % 2 == 0) {
                        int vu = pixels + y / 2 * w + x;
                        int uv = pixels + dy / 2 * h + dx / 2 * 2;
                        if (src[vu] != dst[uv + 1] || src[vu + 1] != dst[uv]) {
                            throw new AssertionError("Chroma mismatch at " + x + "," + y);
                        }
                    }
                }
            }
        }
        System.out.println(w + "x" + h + " passed both turns");
    }

    public static void main(String[] args) {
        System.load(args[0]);
        NeonRotation probe = new NeonRotation();
        byte[] src = new byte[96];
        if (probe.rotate(src, src, 8, 8, true)
                || probe.rotate(src, new byte[95], 8, 8, true)
                || probe.rotate(new byte[95], src, 8, 8, true)
                || probe.rotate(src, new byte[96], 6, 8, true)) {
            throw new AssertionError("Invalid input accepted");
        }
        probe.checkChroma(2, 2, 2, false);
        probe.checkChroma(66, 12, 80, false);
        probe.checkChroma(1920, 1080, 1920, true);
        probe.checkChroma(3840, 2160, 3840, false);
        probe.checkExpansion(24, 24);
        probe.checkExpansion(72, 48);
        probe.checkExpansion(1920, 1080);
        probe.check(8, 8);
        probe.check(72, 40);
        probe.check(1920, 1080);
        probe.check(3840, 2160);
        probe.check(3848, 2160); // uneven final strip
        probe.check(2160, 3840); // split falls before the midpoint
    }
}
