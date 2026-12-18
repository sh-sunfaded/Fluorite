/* SPDX-License-Identifier: LGPL-3.0-only */
#include "avx512.h"
#include <assert.h>
#include <stdint.h>

/* SPEC §6: AVX-512 must not be required globally.
 *
 * Clang refuses to parse AVX-512 intrinsics unless the corresponding
 * built-in feature macros are defined (or the compiler is invoked with
 * -mavx512f, which would make AVX-512 required for the whole binary).
 * We define the macros locally, then use a clang-only pragma to attach
 * __attribute__((target("avx512f,avx512vl"))) to every function in this
 * file.  GCC is not a supported compiler for this project (Scala Native
 * uses clang).
 */
#define __AVX512F__  1
#define __AVX512VL__ 1

/* Apply target attribute to every function defined after this pragma. */
#pragma clang attribute push (__attribute__((target("avx512f,avx512vl"))), apply_to=function)
#include <immintrin.h>

/* ADR-013 / ADR-018: loadu is the default; load/store assume alignment.
   Alignment contract is checked only in debug builds (NDEBUG absent).
   Vec16f requires 64-byte alignment. */

static inline void check_alignment(const void *pv, size_t align) {
    assert((((uintptr_t)pv) & (align - 1)) == 0);
}

void simdsn_vec16f_fill(float x, float *dst) {
    assert(dst != NULL);
    check_alignment(dst, 64);
    _mm512_store_ps(dst, _mm512_set1_ps(x));
}

void simdsn_vec16f_load(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(src, 64);
    check_alignment(dst, 64);
    _mm512_store_ps(dst, _mm512_load_ps(src));
}

void simdsn_vec16f_loadu(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(dst, 64);
    _mm512_store_ps(dst, _mm512_loadu_ps(src));
}

void simdsn_vec16f_store(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(src, 64);
    check_alignment(dst, 64);
    _mm512_store_ps(dst, _mm512_load_ps(src));
}

void simdsn_vec16f_storeu(const float *src, float *dst) {
    assert(src != NULL);
    assert(dst != NULL);
    check_alignment(src, 64);
    _mm512_storeu_ps(dst, _mm512_load_ps(src));
}

void simdsn_vec16f_add(const float *a, const float *b, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(dst != NULL);
    check_alignment(a, 64);
    check_alignment(b, 64);
    check_alignment(dst, 64);
    _mm512_store_ps(dst, _mm512_add_ps(_mm512_load_ps(a), _mm512_load_ps(b)));
}

void simdsn_vec16f_sub(const float *a, const float *b, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(dst != NULL);
    check_alignment(a, 64);
    check_alignment(b, 64);
    check_alignment(dst, 64);
    _mm512_store_ps(dst, _mm512_sub_ps(_mm512_load_ps(a), _mm512_load_ps(b)));
}

void simdsn_vec16f_mul(const float *a, const float *b, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(dst != NULL);
    check_alignment(a, 64);
    check_alignment(b, 64);
    check_alignment(dst, 64);
    _mm512_store_ps(dst, _mm512_mul_ps(_mm512_load_ps(a), _mm512_load_ps(b)));
}

/* ADR-015: single-rounding fma; no fp contraction. */
void simdsn_vec16f_fma(const float *a, const float *b, const float *c, float *dst) {
    assert(a != NULL);
    assert(b != NULL);
    assert(c != NULL);
    assert(dst != NULL);
    check_alignment(a, 64);
    check_alignment(b, 64);
    check_alignment(c, 64);
    check_alignment(dst, 64);
    _mm512_store_ps(dst,
        _mm512_fmadd_ps(_mm512_load_ps(a), _mm512_load_ps(b), _mm512_load_ps(c)));
}

/* Fixed reduction order via _mm512_reduce_add_ps.
   Within one compiler/toolchain the result is deterministic,
   satisfying ADR-013's same-width same-n bit-exact guarantee. */
float simdsn_vec16f_dot(const float *a, const float *b) {
    assert(a != NULL);
    assert(b != NULL);
    check_alignment(a, 64);
    check_alignment(b, 64);
    __m512 p = _mm512_mul_ps(_mm512_load_ps(a), _mm512_load_ps(b));
    return _mm512_reduce_add_ps(p);
}

#pragma clang attribute pop
