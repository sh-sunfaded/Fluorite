/* SPDX-License-Identifier: LGPL-3.0-only */
#ifndef SIMD_SN_AVX512_H
#define SIMD_SN_AVX512_H

#include <stddef.h>

/* Vec16f AVX-512 wrapper (pointer ABI).
   All pointers denote 64-byte aligned buffers of 16 floats.
   Requires AVX-512F. AVX-512VL is also used for some operations. */

void simdsn_vec16f_fill(float x, float *dst);
void simdsn_vec16f_load(const float *src, float *dst);
void simdsn_vec16f_loadu(const float *src, float *dst);
void simdsn_vec16f_store(const float *src, float *dst);
void simdsn_vec16f_storeu(const float *src, float *dst);

void simdsn_vec16f_add(const float *a, const float *b, float *dst);
void simdsn_vec16f_sub(const float *a, const float *b, float *dst);
void simdsn_vec16f_mul(const float *a, const float *b, float *dst);
void simdsn_vec16f_fma(const float *a, const float *b, const float *c, float *dst);

/* Dot product with a deterministic reduction order (width=16, n=16).
   Uses _mm512_reduce_add_ps, which produces a deterministic result
   for a given compiler version, satisfying ADR-013's "same width,
   same n => bit-exact" requirement. */
float simdsn_vec16f_dot(const float *a, const float *b);

#endif
