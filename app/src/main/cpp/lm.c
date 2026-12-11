/*
 * The keyboard's language model runtime. See lm.h.
 *
 * File format (little-endian; written by tools/lm/build_lm.py):
 *   header, 256 bytes: "BFLM", u32 version (1), u32 vocab, dim, layers, heads, kv_heads,
 *     head_dim, ffn, rank (0: the token table is vocab x dim), f32 rope theta, f32 norm eps,
 *     zeros to 256 bytes.
 *   then tensors, each starting at a multiple of 64 bytes:
 *     a matrix (rows x cols, cols a multiple of 32) is its int8 values row by row, then one
 *     fp16 scale per block of 32 values (value = int8 * scale);
 *     a vector is f32s.
 *   in this order: the token table (vocab x width, width = rank or dim); with a rank, in
 *   (dim x rank) and out (rank x dim); per layer: attention norm (dim), wq (heads*head_dim x
 *   dim), wk and wv (kv_heads*head_dim x dim), wo (dim x heads*head_dim), MLP norm (dim),
 *   gate and up (ffn x dim), down (dim x ffn); the final norm (dim).
 *
 * The arithmetic is tools/lm/student.py's forward pass (rotary positions on halves, as Hugging
 * Face Llama) with every matrix product in 8 bits: the input of each product is quantized in
 * blocks of 32 (scale = max / 127), and each block's integer dot product is scaled and added
 * up in floats. The plain C kernel adds in the same order as the ARM dot-product kernel, so
 * both give the same bits (tests run the plain one on the desktop).
 */
#include "lm.h"

#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#if defined(__aarch64__) && defined(__linux__)
#include <sys/auxv.h>
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1 << 20)
#endif
#define LM_HAVE_DOTPROD 1
#endif

#define BLOCK 32
#define HEADER 256
#define MAX_POS 4096
#define CHUNK 64 /* tokens run together at most; more are run in chunks */

typedef void (*matmul_fn)(const int8_t *w, const float *ws, int rows, int cols, const int8_t *xq,
                          const float *xs, int t, float *out, int ostride);

#ifdef LM_HAVE_DOTPROD
void lm_matmul_dotprod(const int8_t *w, const float *ws, int rows, int cols, const int8_t *xq,
                       const float *xs, int t, float *out, int ostride);
#endif

typedef struct {
    const int8_t *q;
    float *s; /* converted from the file's fp16 */
    int rows, cols;
} mat;

typedef struct {
    const float *attn_norm, *mlp_norm;
    mat wq, wk, wv, wo, gate, up, down;
    float *k, *v; /* cache: cap x kv_heads*head_dim */
} layer;

struct lm {
    void *map;
    size_t map_len;
    int vocab, dim, layers, heads, kv_heads, head_dim, ffn, rank, width;
    float theta, eps;
    mat table, inp, out;
    const float *norm;
    layer *ly;
    int cap;   /* positions the cache has room for */
    int kept;  /* positions in the cache */
    int kernel;
    matmul_fn matmul;
    float *inv_freq;
    /* scratch for CHUNK tokens */
    float *x, *h, *q, *kk, *vv, *att, *g, *u, *e, *scores, *logits;
    int8_t *xq;
    float *xs;
};

static void fail(char *err, int len, const char *fmt, ...) {
    if (!err || len <= 0) return;
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(err, (size_t)len, fmt, ap);
    va_end(ap);
}

static float half_to_float(uint16_t h) {
    uint32_t sign = (uint32_t)(h & 0x8000) << 16;
    uint32_t exp = (h >> 10) & 0x1f;
    uint32_t man = h & 0x3ff;
    uint32_t bits;
    if (exp == 0) {
        if (man == 0) {
            bits = sign;
        } else { /* subnormal: normalize */
            exp = 127 - 15 + 1;
            while (!(man & 0x400)) {
                man <<= 1;
                exp--;
            }
            man &= 0x3ff;
            bits = sign | (exp << 23) | (man << 13);
        }
    } else if (exp == 31) {
        bits = sign | 0x7f800000 | (man << 13);
    } else {
        bits = sign | ((exp - 15 + 127) << 23) | (man << 13);
    }
    float f;
    memcpy(&f, &bits, 4);
    return f;
}

/* The plain kernel: out[i*ostride + r] = row r of w . input i, for t inputs. */
static void matmul_plain(const int8_t *w, const float *ws, int rows, int cols, const int8_t *xq,
                         const float *xs, int t, float *out, int ostride) {
    int nb = cols / BLOCK;
    for (int r = 0; r < rows; r++) {
        const int8_t *wr = w + (size_t)r * cols;
        const float *wsr = ws + (size_t)r * nb;
        for (int i = 0; i < t; i++) {
            const int8_t *xr = xq + (size_t)i * cols;
            const float *xsr = xs + (size_t)i * nb;
            float acc[4] = {0, 0, 0, 0};
            for (int b = 0; b < nb; b++) {
                const int8_t *wb = wr + b * BLOCK, *xb = xr + b * BLOCK;
                float sc = wsr[b] * xsr[b];
                for (int j = 0; j < 4; j++) {
                    /* lane j of the dot-product kernel: bytes 4j..4j+3 of each half */
                    int32_t d = 0;
                    for (int k = 0; k < 4; k++) d += wb[4 * j + k] * xb[4 * j + k];
                    for (int k = 0; k < 4; k++) d += wb[16 + 4 * j + k] * xb[16 + 4 * j + k];
                    float p = (float)d * sc;
                    acc[j] = acc[j] + p;
                }
            }
            out[(size_t)i * ostride + r] = (acc[0] + acc[1]) + (acc[2] + acc[3]);
        }
    }
}

/* Quantizes n floats (n a multiple of 32) to int8 in blocks of 32. */
static void quantize(const float *x, int n, int8_t *q, float *s) {
    for (int b = 0; b < n / BLOCK; b++) {
        const float *xb = x + b * BLOCK;
        float amax = 0.0f;
        for (int i = 0; i < BLOCK; i++) {
            float a = fabsf(xb[i]);
            if (a > amax) amax = a;
        }
        float id = amax > 0.0f ? 127.0f / amax : 0.0f;
        s[b] = amax / 127.0f;
        for (int i = 0; i < BLOCK; i++) {
            float v = xb[i] * id;
            long r = lrintf(v);
            if (r > 127) r = 127;
            if (r < -127) r = -127;
            q[b * BLOCK + i] = (int8_t)r;
        }
    }
}

/* out[i] (t rows of stride ostride) = m . x[i] (t rows of stride m->cols). */
static void matmul(lm *m, const mat *w, const float *x, int t, float *out, int ostride) {
    int nb = w->cols / BLOCK;
    for (int i = 0; i < t; i++) quantize(x + (size_t)i * w->cols, w->cols, m->xq + (size_t)i * w->cols, m->xs + (size_t)i * nb);
    m->matmul(w->q, w->s, w->rows, w->cols, m->xq, m->xs, t, out, ostride);
}

static void rmsnorm(const float *x, const float *w, int n, float eps, float *out) {
    float ss = 0.0f;
    for (int i = 0; i < n; i++) ss += x[i] * x[i];
    float r = 1.0f / sqrtf(ss / (float)n + eps);
    for (int i = 0; i < n; i++) out[i] = (x[i] * r) * w[i];
}

static void rope(float *v, int heads, int hd, int pos, const float *inv_freq) {
    int half = hd / 2;
    for (int i = 0; i < half; i++) {
        float a = (float)pos * inv_freq[i];
        float c = cosf(a), s = sinf(a);
        for (int h = 0; h < heads; h++) {
            float *p = v + h * hd;
            float x1 = p[i], x2 = p[i + half];
            p[i] = x1 * c - x2 * s;
            p[i + half] = x2 * c + x1 * s;
        }
    }
}

static size_t align64(size_t o) { return (o + 63) & ~(size_t)63; }

/* Lays out a matrix at *off; returns 0 if it fits in the file. */
static int take_mat(lm *m, size_t *off, int rows, int cols, mat *out) {
    size_t n = (size_t)rows * cols;
    size_t o = align64(*off);
    size_t so = align64(o + n);
    size_t end = so + n / BLOCK * 2;
    if (end > m->map_len) return -1;
    out->q = (const int8_t *)((const char *)m->map + o);
    out->rows = rows;
    out->cols = cols;
    out->s = malloc(n / BLOCK * sizeof(float));
    if (!out->s) return -1;
    const uint16_t *hs = (const uint16_t *)((const char *)m->map + so);
    for (size_t i = 0; i < n / BLOCK; i++) out->s[i] = half_to_float(hs[i]);
    *off = end;
    return 0;
}

static int take_vec(lm *m, size_t *off, int n, const float **out) {
    size_t o = align64(*off);
    size_t end = o + (size_t)n * 4;
    if (end > m->map_len) return -1;
    *out = (const float *)((const char *)m->map + o);
    *off = end;
    return 0;
}

static int grow(lm *m, int need) {
    if (need <= m->cap) return 0;
    int cap = m->cap ? m->cap : 128;
    while (cap < need) cap *= 2;
    if (cap > MAX_POS) cap = MAX_POS;
    if (cap < need) return -1;
    size_t row = (size_t)m->kv_heads * m->head_dim;
    for (int l = 0; l < m->layers; l++) {
        float *k = realloc(m->ly[l].k, (size_t)cap * row * sizeof(float));
        if (!k) return -1;
        m->ly[l].k = k;
        float *v = realloc(m->ly[l].v, (size_t)cap * row * sizeof(float));
        if (!v) return -1;
        m->ly[l].v = v;
    }
    float *sc = realloc(m->scores, (size_t)cap * sizeof(float));
    if (!sc) return -1;
    m->scores = sc;
    m->cap = cap;
    return 0;
}

int lm_set_kernel(lm *m, int kernel) {
    int dot = 0;
#ifdef LM_HAVE_DOTPROD
    dot = (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) != 0;
#endif
    if (kernel == LM_KERNEL_AUTO) kernel = dot ? LM_KERNEL_DOTPROD : LM_KERNEL_PLAIN;
    if (kernel == LM_KERNEL_DOTPROD && !dot) kernel = LM_KERNEL_PLAIN;
    m->kernel = kernel;
    m->matmul = matmul_plain;
#ifdef LM_HAVE_DOTPROD
    if (kernel == LM_KERNEL_DOTPROD) m->matmul = lm_matmul_dotprod;
#endif
    return kernel;
}

int lm_kernel(const lm *m) { return m->kernel; }

int lm_vocab(const lm *m) { return m->vocab; }

void lm_close(lm *m) {
    if (!m) return;
    free(m->table.s);
    free(m->inp.s);
    free(m->out.s);
    if (m->ly) {
        for (int l = 0; l < m->layers; l++) {
            layer *y = &m->ly[l];
            free(y->wq.s), free(y->wk.s), free(y->wv.s), free(y->wo.s);
            free(y->gate.s), free(y->up.s), free(y->down.s);
            free(y->k), free(y->v);
        }
        free(m->ly);
    }
    free(m->inv_freq);
    free(m->x), free(m->h), free(m->q), free(m->kk), free(m->vv), free(m->att);
    free(m->g), free(m->u), free(m->e), free(m->scores), free(m->logits);
    free(m->xq), free(m->xs);
    if (m->map) munmap(m->map, m->map_len);
    free(m);
}

static uint32_t rd32(const unsigned char *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }

lm *lm_open(const char *path, char *err, int errlen) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        fail(err, errlen, "can't open %s: %s", path, strerror(errno));
        return NULL;
    }
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size < HEADER) {
        close(fd);
        fail(err, errlen, "%s is too short", path);
        return NULL;
    }
    void *map = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (map == MAP_FAILED) {
        fail(err, errlen, "can't map %s: %s", path, strerror(errno));
        return NULL;
    }
    lm *m = calloc(1, sizeof(lm));
    if (!m) {
        munmap(map, (size_t)st.st_size);
        fail(err, errlen, "out of memory");
        return NULL;
    }
    m->map = map;
    m->map_len = (size_t)st.st_size;
    const unsigned char *h = map;
    if (memcmp(h, "BFLM", 4) != 0 || rd32(h + 4) != 1) {
        fail(err, errlen, "not a model file (or a newer format)");
        goto bad;
    }
    m->vocab = (int)rd32(h + 8);
    m->dim = (int)rd32(h + 12);
    m->layers = (int)rd32(h + 16);
    m->heads = (int)rd32(h + 20);
    m->kv_heads = (int)rd32(h + 24);
    m->head_dim = (int)rd32(h + 28);
    m->ffn = (int)rd32(h + 32);
    m->rank = (int)rd32(h + 36);
    memcpy(&m->theta, h + 40, 4);
    memcpy(&m->eps, h + 44, 4);
    m->width = m->rank ? m->rank : m->dim;
    int qd = m->heads * m->head_dim;
    if (m->vocab <= 0 || m->vocab > (1 << 20) || m->dim <= 0 || m->dim > 8192 || m->layers <= 0 || m->layers > 256 ||
        m->heads <= 0 || m->kv_heads <= 0 || m->heads % m->kv_heads || m->head_dim <= 0 || m->head_dim % 2 ||
        m->head_dim > 512 || m->ffn <= 0 || m->ffn > 65536 || m->rank < 0 || m->rank > 8192 || m->dim % BLOCK ||
        m->ffn % BLOCK || m->width % BLOCK || qd % BLOCK || qd > 65536 || !(m->theta > 0) || !(m->eps > 0)) {
        fail(err, errlen, "bad model dimensions");
        goto bad;
    }
    size_t off = HEADER;
    if (take_mat(m, &off, m->vocab, m->width, &m->table)) goto short_file;
    if (m->rank) {
        if (take_mat(m, &off, m->dim, m->rank, &m->inp) || take_mat(m, &off, m->rank, m->dim, &m->out)) goto short_file;
    }
    m->ly = calloc((size_t)m->layers, sizeof(layer));
    if (!m->ly) goto oom;
    int kvd = m->kv_heads * m->head_dim;
    for (int l = 0; l < m->layers; l++) {
        layer *y = &m->ly[l];
        if (take_vec(m, &off, m->dim, &y->attn_norm) || take_mat(m, &off, qd, m->dim, &y->wq) ||
            take_mat(m, &off, kvd, m->dim, &y->wk) || take_mat(m, &off, kvd, m->dim, &y->wv) ||
            take_mat(m, &off, m->dim, qd, &y->wo) || take_vec(m, &off, m->dim, &y->mlp_norm) ||
            take_mat(m, &off, m->ffn, m->dim, &y->gate) || take_mat(m, &off, m->ffn, m->dim, &y->up) ||
            take_mat(m, &off, m->dim, m->ffn, &y->down))
            goto short_file;
    }
    if (take_vec(m, &off, m->dim, &m->norm)) goto short_file;
    if (align64(off) != align64(m->map_len)) {
        fail(err, errlen, "model file has %zu extra bytes", m->map_len - off);
        goto bad;
    }
    int widest = m->dim;
    if (m->ffn > widest) widest = m->ffn;
    if (qd > widest) widest = qd;
    if (m->width > widest) widest = m->width;
    m->inv_freq = malloc((size_t)m->head_dim / 2 * sizeof(float));
    m->x = malloc((size_t)CHUNK * m->dim * sizeof(float));
    m->h = malloc((size_t)CHUNK * m->dim * sizeof(float));
    m->q = malloc((size_t)CHUNK * qd * sizeof(float));
    m->kk = malloc((size_t)CHUNK * kvd * sizeof(float));
    m->vv = malloc((size_t)CHUNK * kvd * sizeof(float));
    m->att = malloc((size_t)CHUNK * qd * sizeof(float));
    m->g = malloc((size_t)CHUNK * m->ffn * sizeof(float));
    m->u = malloc((size_t)CHUNK * m->ffn * sizeof(float));
    m->e = malloc((size_t)CHUNK * m->width * sizeof(float));
    m->logits = malloc((size_t)m->vocab * sizeof(float));
    m->xq = malloc((size_t)CHUNK * widest);
    m->xs = malloc((size_t)CHUNK * (widest / BLOCK) * sizeof(float));
    if (!m->inv_freq || !m->x || !m->h || !m->q || !m->kk || !m->vv || !m->att || !m->g || !m->u || !m->e ||
        !m->logits || !m->xq || !m->xs || grow(m, 128))
        goto oom;
    for (int i = 0; i < m->head_dim / 2; i++)
        m->inv_freq[i] = 1.0f / powf(m->theta, (float)(2 * i) / (float)m->head_dim);
    lm_set_kernel(m, LM_KERNEL_AUTO);
    return m;
short_file:
    fail(err, errlen, "model file is cut short");
    goto bad;
oom:
    fail(err, errlen, "out of memory");
bad:
    lm_close(m);
    return NULL;
}

/* Runs t tokens at positions pos.. through every layer, leaving their final states in m->x. */
static void forward(lm *m, const int *tokens, int t, int pos) {
    int dim = m->dim, hd = m->head_dim, qd = m->heads * hd, kvd = m->kv_heads * hd;
    int group = m->heads / m->kv_heads;
    float scale = 1.0f / sqrtf((float)hd);
    /* token table rows */
    float *emb = m->rank ? m->e : m->x;
    int nb = m->width / BLOCK;
    for (int i = 0; i < t; i++) {
        const int8_t *q = m->table.q + (size_t)tokens[i] * m->width;
        const float *s = m->table.s + (size_t)tokens[i] * nb;
        float *o = emb + (size_t)i * m->width;
        for (int j = 0; j < m->width; j++) o[j] = (float)q[j] * s[j / BLOCK];
    }
    if (m->rank) matmul(m, &m->inp, m->e, t, m->x, dim);
    for (int l = 0; l < m->layers; l++) {
        layer *y = &m->ly[l];
        for (int i = 0; i < t; i++) rmsnorm(m->x + (size_t)i * dim, y->attn_norm, dim, m->eps, m->h + (size_t)i * dim);
        matmul(m, &y->wq, m->h, t, m->q, qd);
        matmul(m, &y->wk, m->h, t, m->kk, kvd);
        matmul(m, &y->wv, m->h, t, m->vv, kvd);
        for (int i = 0; i < t; i++) {
            rope(m->q + (size_t)i * qd, m->heads, hd, pos + i, m->inv_freq);
            rope(m->kk + (size_t)i * kvd, m->kv_heads, hd, pos + i, m->inv_freq);
            memcpy(y->k + (size_t)(pos + i) * kvd, m->kk + (size_t)i * kvd, (size_t)kvd * sizeof(float));
            memcpy(y->v + (size_t)(pos + i) * kvd, m->vv + (size_t)i * kvd, (size_t)kvd * sizeof(float));
        }
        for (int i = 0; i < t; i++) {
            int n = pos + i + 1; /* positions this token sees */
            for (int hh = 0; hh < m->heads; hh++) {
                const float *qv = m->q + (size_t)i * qd + hh * hd;
                int kh = hh / group;
                float mx = -INFINITY;
                for (int p = 0; p < n; p++) {
                    const float *kv = y->k + (size_t)p * kvd + kh * hd;
                    float d = 0.0f;
                    for (int j = 0; j < hd; j++) d += qv[j] * kv[j];
                    d *= scale;
                    m->scores[p] = d;
                    if (d > mx) mx = d;
                }
                float sum = 0.0f;
                for (int p = 0; p < n; p++) {
                    float e = expf(m->scores[p] - mx);
                    m->scores[p] = e;
                    sum += e;
                }
                float inv = 1.0f / sum;
                float *o = m->att + (size_t)i * qd + hh * hd;
                for (int j = 0; j < hd; j++) o[j] = 0.0f;
                for (int p = 0; p < n; p++) {
                    const float *vv = y->v + (size_t)p * kvd + kh * hd;
                    float w = m->scores[p] * inv;
                    for (int j = 0; j < hd; j++) o[j] += w * vv[j];
                }
            }
        }
        matmul(m, &y->wo, m->att, t, m->h, dim);
        for (size_t i = 0; i < (size_t)t * dim; i++) m->x[i] += m->h[i];
        for (int i = 0; i < t; i++) rmsnorm(m->x + (size_t)i * dim, y->mlp_norm, dim, m->eps, m->h + (size_t)i * dim);
        matmul(m, &y->gate, m->h, t, m->g, m->ffn);
        matmul(m, &y->up, m->h, t, m->u, m->ffn);
        for (size_t i = 0; i < (size_t)t * m->ffn; i++) {
            float g = m->g[i];
            m->g[i] = g / (1.0f + expf(-g)) * m->u[i];
        }
        matmul(m, &y->down, m->g, t, m->h, dim);
        for (size_t i = 0; i < (size_t)t * dim; i++) m->x[i] += m->h[i];
    }
}

int lm_run(lm *m, const int *tokens, int n, int pos, float *out, char *err, int errlen) {
    if (n <= 0 || pos < 0 || pos > m->kept) {
        fail(err, errlen, "bad position %d (%d kept) or count %d", pos, m->kept, n);
        return -1;
    }
    if (pos + n > MAX_POS) {
        fail(err, errlen, "text too long: %d tokens", pos + n);
        return -1;
    }
    for (int i = 0; i < n; i++) {
        if (tokens[i] < 0 || tokens[i] >= m->vocab) {
            fail(err, errlen, "bad token %d", tokens[i]);
            return -1;
        }
    }
    if (grow(m, pos + n)) {
        fail(err, errlen, "out of memory");
        return -1;
    }
    m->kept = pos; /* what follows pos is about to be overwritten */
    for (int i = 0; i < n; i += CHUNK) {
        int t = n - i < CHUNK ? n - i : CHUNK;
        forward(m, tokens + i, t, pos + i);
        m->kept = pos + i + t;
        if (i + t == n) {
            /* the last token's next-token distribution */
            float *last = m->x + (size_t)(t - 1) * m->dim;
            rmsnorm(last, m->norm, m->dim, m->eps, m->h);
            const float *top = m->h;
            if (m->rank) {
                matmul(m, &m->out, m->h, 1, m->e, m->rank);
                top = m->e;
            }
            matmul(m, &m->table, top, 1, m->logits, m->vocab);
            float mx = -INFINITY;
            for (int v = 0; v < m->vocab; v++)
                if (m->logits[v] > mx) mx = m->logits[v];
            double sum = 0.0;
            for (int v = 0; v < m->vocab; v++) sum += exp((double)(m->logits[v] - mx));
            float lz = mx + (float)log(sum);
            for (int v = 0; v < m->vocab; v++) out[v] = m->logits[v] - lz;
        }
    }
    return 0;
}
