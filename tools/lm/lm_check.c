/*
 * Runs the app's language model runtime (app/src/main/cpp/lm.c) on a model file from the
 * command line, to compare kernels and machines (tools/lm/check_arm.sh runs it on ARM under
 * qemu) and to time it.
 *
 *   lm_check MODEL.bin KERNEL TOKEN...    KERNEL: 0 the best the CPU has, 1 plain, 2 dot product
 *
 * Prints the kernel used, a checksum of the next-token log-probabilities after all the tokens,
 * the top 5, whether running the last token from the cache gives the same bits, and timings.
 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "lm.h"

static double now(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec + ts.tv_nsec * 1e-9;
}

static uint64_t fnv(const float *v, int n) {
    uint64_t h = 1469598103934665603ULL;
    const unsigned char *p = (const unsigned char *)v;
    for (size_t i = 0; i < (size_t)n * sizeof(float); i++) h = (h ^ p[i]) * 1099511628211ULL;
    return h;
}

int main(int argc, char **argv) {
    if (argc < 4) {
        fprintf(stderr, "usage: %s MODEL.bin KERNEL TOKEN...\n", argv[0]);
        return 2;
    }
    char err[256];
    lm *m = lm_open(argv[1], err, sizeof err);
    if (!m) {
        fprintf(stderr, "open: %s\n", err);
        return 1;
    }
    int k = lm_set_kernel(m, atoi(argv[2]));
    int n = argc - 3;
    int *t = malloc(sizeof(int) * n);
    for (int i = 0; i < n; i++) t[i] = atoi(argv[3 + i]);
    int v = lm_vocab(m);
    float *a = malloc(sizeof(float) * v), *b = malloc(sizeof(float) * v);
    double t0 = now();
    if (lm_run(m, t, n, 0, a, err, sizeof err)) {
        fprintf(stderr, "run: %s\n", err);
        return 1;
    }
    double all = now() - t0;
    t0 = now();
    int reps = 20;
    for (int r = 0; r < reps; r++) lm_run(m, t + n - 1, 1, n - 1, b, err, sizeof err);
    double one = (now() - t0) / reps;
    printf("kernel %s\n", k == LM_KERNEL_DOTPROD ? "dotprod" : "plain");
    printf("checksum %016llx\n", (unsigned long long)fnv(a, v));
    printf("cached run same bits: %s\n", memcmp(a, b, sizeof(float) * v) ? "NO" : "yes");
    printf("top:");
    for (int j = 0; j < 5; j++) {
        int best = 0;
        for (int i = 1; i < v; i++)
            if (a[i] > a[best]) best = i;
        printf(" %d (%.4f)", best, a[best]);
        a[best] = -1e30f;
    }
    printf("\n%d tokens: %.1f ms; one more token: %.2f ms\n", n, all * 1000, one * 1000);
    lm_close(m);
    return 0;
}
