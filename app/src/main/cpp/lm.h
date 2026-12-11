/*
 * The keyboard's language model runtime: one Llama-style decoder (the shape of
 * tools/lm/student.py, which also covers SmolLM2), 8-bit weights, one thread.
 * The file format is written by tools/lm/build_lm.py; see lm.c.
 */
#ifndef BUTTERFLY_LM_H
#define BUTTERFLY_LM_H

#ifdef __cplusplus
extern "C" {
#endif

typedef struct lm lm;

/* Kernels for the 8-bit dot products: the fastest the CPU has, or plain C. */
enum { LM_KERNEL_AUTO = 0, LM_KERNEL_PLAIN = 1, LM_KERNEL_DOTPROD = 2 };

/* Opens a model file (mapped, not copied). NULL on failure, with a message in err. */
lm *lm_open(const char *path, char *err, int errlen);

void lm_close(lm *m);

int lm_vocab(const lm *m);

/* Which kernel runs (LM_KERNEL_PLAIN or LM_KERNEL_DOTPROD). */
int lm_kernel(const lm *m);

/* For tests: force a kernel. Returns the one now in use (a kernel the CPU lacks isn't taken). */
int lm_set_kernel(lm *m, int kernel);

/*
 * Runs tokens[0..n) at positions pos..pos+n-1 and writes the log-probability of every token
 * coming next into out[0..vocab). The model keeps the keys and values of every position it has
 * run; pos may be anything from 0 to the number of positions kept, so a caller that shares a
 * prefix with the last call runs only what follows it. Returns 0, or -1 with a message in err.
 */
int lm_run(lm *m, const int *tokens, int n, int pos, float *out, char *err, int errlen);

#ifdef __cplusplus
}
#endif

#endif
