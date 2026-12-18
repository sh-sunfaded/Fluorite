/* SPDX-License-Identifier: LGPL-3.0-only */
#include "sse.h"
#include <immintrin.h>
#include <assert.h>
#include <stdint.h>

/* ADR-013 / ADR-018: loadu is the default; load/store assume alignment.
   Alignment contract is checked only in debug builds (NDEBUG absent). */

static inline void check_alignment(const void *p, size_t align) {
    assert(((uintptr_t)p & (align - 1)) == 0);
}

void simdsn_vec4f_fill(float x, float *dst) {
    assert(dst != NULL);
    check_alignment(dst, 16);
    _mm_store_ps(dst, _mm_set1_ps(x));
}

void simdsn_vec4f_load(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(src, 16);
    check_alignment(dst, 16);
    _mm_store_ps(dst, _mm_load_ps(src));
}

void simdsn_vec4f_loadu(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(dst, 16);
    _mm_store_ps(dst, _mm_loadu_ps(src));
}

void simdsn_vec4f_store(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(src, 16);
    check_alignment(dst, 16);
    _mm_store_ps(dst, _mm_load_ps(src));
}

void simdsn_vec4f_storeu(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(src, 16);
    _mm_storeu_ps(dst, _mm_load_ps(src));
}

void simdsn_vec4f_add(const float *a, const float *b, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(dst != NULL);
    check_alignment(a, 16);
    check_alignment(b, 16);
    check_alignment(dst, 16);
    _mm_store_ps(dst, _mm_add_ps(_mm_load_ps(a), _mm_load_ps(b)));
}

void simdsn_vec4f_sub(const float *a, const float *b, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(dst != NULL);
    check_alignment(a, 16);
    check_alignment(b, 16);
    check_alignment(dst, 16);
    _mm_store_ps(dst, _mm_sub_ps(_mm_load_ps(a), _mm_load_ps(b)));
}

void simdsn_vec4f_mul(const float *a, const float *b, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(dst != NULL);
    check_alignment(a, 16);
    check_alignment(b, 16);
    check_alignment(dst, 16);
    _mm_store_ps(dst, _mm_mul_ps(_mm_load_ps(a), _mm_load_ps(b)));
}

/* ADR-015: use single-rounding fma; build.sbt passes -ffp-contract=off. */
void simdsn_vec4f_fma(const float *a, const float *b, const float *c, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(c != NULL);
    assert(dst != NULL);
    check_alignment(a, 16);
    check_alignment(b, 16);
    check_alignment(c, 16);
    check_alignment(dst, 16);
    _mm_store_ps(dst,
        _mm_fmadd_ps(_mm_load_ps(a), _mm_load_ps(b), _mm_load_ps(c)));
}

/* Fixed reduction tree for Vec4f dot (width=4, n=4).
   Tree using hadd for deterministic lane pairing:
     p = a * b
     s1 = hadd(p, p)  -> [p0+p1, p2+p3, p0+p1, p2+p3]
     s2 = hadd(s1, s1)-> [s1_01+s1_23, ..., ...]
     result = cvtss_f32(s2)
 */
float simdsn_vec4f_dot(const float *a, const float *b) {
    assert(a != NULL);
    assert(b != NULL);
    check_alignment(a, 16);
    check_alignment(b, 16);
    __m128 p = _mm_mul_ps(_mm_load_ps(a), _mm_load_ps(b));
    __m128 s1 = _mm_hadd_ps(p, p);
    __m128 s2 = _mm_hadd_ps(s1, s1);
    return _mm_cvtss_f32(s2);
}
