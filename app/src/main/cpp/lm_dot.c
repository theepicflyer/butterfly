/*
 * The 8-bit matrix kernel with the ARM dot-product instructions (SDOT; ARMv8.2, most phones
 * since 2018). Built with +dotprod and only called when the CPU reports it (lm.c).
 *
 * Same result as lm.c's matmul_plain, bit for bit: per block of 32 the four lanes of SDOT are
 * the plain kernel's four partial sums, converted, scaled and added in the same order (a
 * separate multiply and add, never fused; the build turns off contraction).
 */
#if defined(__aarch64__)
#include <arm_neon.h>
#include <stdint.h>

static inline float total(float32x4_t a) {
    float32x2_t p = vpadd_f32(vget_low_f32(a), vget_high_f32(a));
    return vget_lane_f32(p, 0) + vget_lane_f32(p, 1);
}

static inline float32x4_t step(float32x4_t acc, int8x16_t w0, int8x16_t w1, int8x16_t x0, int8x16_t x1, float sc) {
    int32x4_t d = vdotq_s32(vdupq_n_s32(0), w0, x0);
    d = vdotq_s32(d, w1, x1);
    return vaddq_f32(acc, vmulq_n_f32(vcvtq_f32_s32(d), sc));
}

void lm_matmul_dotprod(const int8_t *w, const float *ws, int rows, int cols, const int8_t *xq, const float *xs,
                       int t, float *out, int ostride) {
    int nb = cols / 32;
    int r = 0;
    /* Four rows at a time: each input block is loaded once for four rows, and the four
       accumulators don't wait on each other. */
    for (; r + 4 <= rows; r += 4) {
        const int8_t *w0r = w + (size_t)r * cols, *w1r = w0r + cols, *w2r = w1r + cols, *w3r = w2r + cols;
        const float *s0 = ws + (size_t)r * nb, *s1 = s0 + nb, *s2 = s1 + nb, *s3 = s2 + nb;
        for (int i = 0; i < t; i++) {
            const int8_t *xr = xq + (size_t)i * cols;
            const float *xsr = xs + (size_t)i * nb;
            float32x4_t a0 = vdupq_n_f32(0), a1 = a0, a2 = a0, a3 = a0;
            for (int b = 0; b < nb; b++) {
                int8x16_t x0 = vld1q_s8(xr + b * 32), x1 = vld1q_s8(xr + b * 32 + 16);
                float xsb = xsr[b];
                a0 = step(a0, vld1q_s8(w0r + b * 32), vld1q_s8(w0r + b * 32 + 16), x0, x1, s0[b] * xsb);
                a1 = step(a1, vld1q_s8(w1r + b * 32), vld1q_s8(w1r + b * 32 + 16), x0, x1, s1[b] * xsb);
                a2 = step(a2, vld1q_s8(w2r + b * 32), vld1q_s8(w2r + b * 32 + 16), x0, x1, s2[b] * xsb);
                a3 = step(a3, vld1q_s8(w3r + b * 32), vld1q_s8(w3r + b * 32 + 16), x0, x1, s3[b] * xsb);
            }
            float *o = out + (size_t)i * ostride + r;
            o[0] = total(a0);
            o[1] = total(a1);
            o[2] = total(a2);
            o[3] = total(a3);
        }
    }
    for (; r < rows; r++) {
        const int8_t *wr = w + (size_t)r * cols;
        const float *sr = ws + (size_t)r * nb;
        for (int i = 0; i < t; i++) {
            const int8_t *xr = xq + (size_t)i * cols;
            const float *xsr = xs + (size_t)i * nb;
            float32x4_t a = vdupq_n_f32(0);
            for (int b = 0; b < nb; b++)
                a = step(a, vld1q_s8(wr + b * 32), vld1q_s8(wr + b * 32 + 16), vld1q_s8(xr + b * 32),
                         vld1q_s8(xr + b * 32 + 16), sr[b] * xsr[b]);
            out[(size_t)i * ostride + r] = total(a);
        }
    }
}
#endif
