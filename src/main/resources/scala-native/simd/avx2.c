/* SPDX-License-Identifier: LGPL-3.0-only */
#include "avx2.h"
#include <immintrin.h>
#include <assert.h>
#include <stdint.h>
#include <math.h>

/* ADR-013 / ADR-018: loadu is the default; load/store assume alignment.
   Alignment contract is checked only in debug builds (NDEBUG absent). */

static inline void check_alignment(const void *p, size_t align) {
    assert(((uintptr_t)p & (align - 1)) == 0);
}

void simdsn_vec8f_fill(float x, float *dst) {
    assert(dst != NULL);
    check_alignment(dst, 32);
    _mm256_store_ps(dst, _mm256_set1_ps(x));
}

void simdsn_vec8f_load(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(src, 32);
    check_alignment(dst, 32);
    _mm256_store_ps(dst, _mm256_load_ps(src));
}

void simdsn_vec8f_loadu(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(dst, 32);
    _mm256_store_ps(dst, _mm256_loadu_ps(src));
}

void simdsn_vec8f_store(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(src, 32);
    check_alignment(dst, 32);
    _mm256_store_ps(dst, _mm256_load_ps(src));
}

void simdsn_vec8f_storeu(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(src, 32);
    _mm256_storeu_ps(dst, _mm256_load_ps(src));
}

void simdsn_vec8f_add(const float *a, const float *b, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(dst != NULL);
    check_alignment(a, 32);
    check_alignment(b, 32);
    check_alignment(dst, 32);
    _mm256_store_ps(dst, _mm256_add_ps(_mm256_load_ps(a), _mm256_load_ps(b)));
}

void simdsn_vec8f_sub(const float *a, const float *b, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(dst != NULL);
    check_alignment(a, 32);
    check_alignment(b, 32);
    check_alignment(dst, 32);
    _mm256_store_ps(dst, _mm256_sub_ps(_mm256_load_ps(a), _mm256_load_ps(b)));
}

void simdsn_vec8f_mul(const float *a, const float *b, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(dst != NULL);
    check_alignment(a, 32);
    check_alignment(b, 32);
    check_alignment(dst, 32);
    _mm256_store_ps(dst, _mm256_mul_ps(_mm256_load_ps(a), _mm256_load_ps(b)));
}

/* ADR-015: fma is single-rounding and must not be contracted from
   separate mul+add by the compiler.  build.sbt passes
   -ffp-contract=off; this file must not override that. */
void simdsn_vec8f_fma(const float *a, const float *b, const float *c, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(c != NULL);
    assert(dst != NULL);
    check_alignment(a, 32);
    check_alignment(b, 32);
    check_alignment(c, 32);
    check_alignment(dst, 32);
    _mm256_store_ps(dst,
        _mm256_fmadd_ps(_mm256_load_ps(a), _mm256_load_ps(b), _mm256_load_ps(c)));
}

/* Fixed reduction tree for Vec8f dot (width=8, n=8).
   Tree (using hadd for deterministic lane pairing):
     p = a * b
     s1_01   = p0+p1 , s1_23   = p2+p3  (hadd low 128)
     s1_45   = p4+p5 , s1_67   = p6+p7  (hadd high 128)
     s2_0123 = s1_01+s1_23                (hadd low 128)
     s2_4567 = s1_45+s1_67                (hadd high 128)
     result  = s2_0123 + s2_4567
   This order depends only on width (8) and n (8). */
float simdsn_vec8f_dot(const float *a, const float *b) {
    assert(a != NULL);
    assert(b != NULL);
    check_alignment(a, 32);
    check_alignment(b, 32);
    __m256 p = _mm256_mul_ps(_mm256_load_ps(a), _mm256_load_ps(b));
    __m256 s1 = _mm256_hadd_ps(p, p);
    __m256 s2 = _mm256_hadd_ps(s1, s1);
    float tmp[8];
    _mm256_storeu_ps(tmp, s2);
    return tmp[0] + tmp[4];
}

/* ------------------------------------------------------------------ */
/* Batch kernels (T10)                                                 */
/* ------------------------------------------------------------------ */

/* Same tree as simdsn_vec8f_dot, on a product register. */
static inline float dot8_tree(__m256 p) {
    __m256 s1 = _mm256_hadd_ps(p, p);
    __m256 s2 = _mm256_hadd_ps(s1, s1);
    return _mm_cvtss_f32(_mm256_castps256_ps128(s2)) +
           _mm_cvtss_f32(_mm256_extractf128_ps(s2, 1));
}

static inline void check_batch(const void *p, int n) {
    (void)p; (void)n;
    assert(n >= 0);
    assert(n == 0 || p != NULL);
    assert(n == 0 || ((uintptr_t)p & 31) == 0);
}

float simdsn_batch8_dot(const float *a, const float *b, int n) {
    check_batch(a, n);
    check_batch(b, n);
    float acc = 0.0f;
    int i = 0;
    /* Four chunks per iteration: the four trees are independent, the
       accumulation below keeps the index order of the per-chunk loop. */
    for (; i + 32 <= n; i += 32) {
        float d0 = dot8_tree(_mm256_mul_ps(_mm256_load_ps(a + i),      _mm256_load_ps(b + i)));
        float d1 = dot8_tree(_mm256_mul_ps(_mm256_load_ps(a + i + 8),  _mm256_load_ps(b + i + 8)));
        float d2 = dot8_tree(_mm256_mul_ps(_mm256_load_ps(a + i + 16), _mm256_load_ps(b + i + 16)));
        float d3 = dot8_tree(_mm256_mul_ps(_mm256_load_ps(a + i + 24), _mm256_load_ps(b + i + 24)));
        acc = acc + d0;
        acc = acc + d1;
        acc = acc + d2;
        acc = acc + d3;
    }
    for (; i + 8 <= n; i += 8) {
        acc = acc + dot8_tree(_mm256_mul_ps(_mm256_load_ps(a + i), _mm256_load_ps(b + i)));
    }
    for (; i < n; ++i) {
        acc += a[i] * b[i];
    }
    return acc;
}

void simdsn_batch8_add(const float *a, const float *b, float *dst, int n) {
    check_batch(a, n);
    check_batch(b, n);
    check_batch(dst, n);
    int i = 0;
    for (; i + 32 <= n; i += 32) {
        __m256 r0 = _mm256_add_ps(_mm256_load_ps(a + i),      _mm256_load_ps(b + i));
        __m256 r1 = _mm256_add_ps(_mm256_load_ps(a + i + 8),  _mm256_load_ps(b + i + 8));
        __m256 r2 = _mm256_add_ps(_mm256_load_ps(a + i + 16), _mm256_load_ps(b + i + 16));
        __m256 r3 = _mm256_add_ps(_mm256_load_ps(a + i + 24), _mm256_load_ps(b + i + 24));
        _mm256_store_ps(dst + i,      r0);
        _mm256_store_ps(dst + i + 8,  r1);
        _mm256_store_ps(dst + i + 16, r2);
        _mm256_store_ps(dst + i + 24, r3);
    }
    for (; i + 8 <= n; i += 8) {
        _mm256_store_ps(dst + i, _mm256_add_ps(_mm256_load_ps(a + i), _mm256_load_ps(b + i)));
    }
    for (; i < n; ++i) {
        dst[i] = a[i] + b[i];
    }
}

void simdsn_batch8_fma(const float *a, const float *b, const float *c, float *dst, int n) {
    check_batch(a, n);
    check_batch(b, n);
    check_batch(c, n);
    check_batch(dst, n);
    int i = 0;
    for (; i + 32 <= n; i += 32) {
        __m256 r0 = _mm256_fmadd_ps(_mm256_load_ps(a + i),      _mm256_load_ps(b + i),      _mm256_load_ps(c + i));
        __m256 r1 = _mm256_fmadd_ps(_mm256_load_ps(a + i + 8),  _mm256_load_ps(b + i + 8),  _mm256_load_ps(c + i + 8));
        __m256 r2 = _mm256_fmadd_ps(_mm256_load_ps(a + i + 16), _mm256_load_ps(b + i + 16), _mm256_load_ps(c + i + 16));
        __m256 r3 = _mm256_fmadd_ps(_mm256_load_ps(a + i + 24), _mm256_load_ps(b + i + 24), _mm256_load_ps(c + i + 24));
        _mm256_store_ps(dst + i,      r0);
        _mm256_store_ps(dst + i + 8,  r1);
        _mm256_store_ps(dst + i + 16, r2);
        _mm256_store_ps(dst + i + 24, r3);
    }
    for (; i + 8 <= n; i += 8) {
        _mm256_store_ps(dst + i,
            _mm256_fmadd_ps(_mm256_load_ps(a + i), _mm256_load_ps(b + i), _mm256_load_ps(c + i)));
    }
    for (; i < n; ++i) {
        dst[i] = fmaf(a[i], b[i], c[i]); /* single rounding, same as the vector lanes */
    }
}
