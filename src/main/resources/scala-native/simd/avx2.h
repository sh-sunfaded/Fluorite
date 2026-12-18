/* SPDX-License-Identifier: LGPL-3.0-only */
#ifndef SIMD_SN_AVX2_H
#define SIMD_SN_AVX2_H

#include <stddef.h>

/* Vec8f AVX2 wrapper (pointer ABI).
   All pointers denote 32-byte aligned buffers of 8 floats. */

void simdsn_vec8f_fill(float x, float *dst);
void simdsn_vec8f_load(const float *src, float *dst);
void simdsn_vec8f_loadu(const float *src, float *dst);
void simdsn_vec8f_store(const float *src, float *dst);
void simdsn_vec8f_storeu(const float *src, float *dst);

void simdsn_vec8f_add(const float *a, const float *b, float *dst);
void simdsn_vec8f_sub(const float *a, const float *b, float *dst);
void simdsn_vec8f_mul(const float *a, const float *b, float *dst);
void simdsn_vec8f_fma(const float *a, const float *b, const float *c, float *dst);

/* Dot product with a fixed reduction tree (width=8, n=8).
   The reduction order is deterministic and specified in ADR-013. */
float simdsn_vec8f_dot(const float *a, const float *b);

/* Batch kernels (T10): a whole array per call.  The FFI is crossed once per
   array instead of once per 8 lanes.  Pointers must be 32-byte aligned
   (contract checked only without NDEBUG); n is the element count, any n >= 0.
   The n mod 8 tail is processed in scalar code. */

/* dot: chunks of 8 are reduced with the Vec8f tree above and summed into a
   float accumulator in index order (acc = acc + dot8(chunk)), then the tail
   is added as acc += a[i]*b[i].  Bit-identical to calling simdsn_vec8f_dot per
   chunk in a loop (ADR-013). */
float simdsn_batch8_dot(const float *a, const float *b, int n);

/* dst[i] = a[i] + b[i]; bit-exact with the scalar reference. */
void simdsn_batch8_add(const float *a, const float *b, float *dst, int n);

/* dst[i] = fma(a[i], b[i], c[i]), single rounding, also in the tail (ADR-015). */
void simdsn_batch8_fma(const float *a, const float *b, const float *c, float *dst, int n);

#endif
