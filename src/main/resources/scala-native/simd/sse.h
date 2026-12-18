/* SPDX-License-Identifier: LGPL-3.0-only */
#ifndef SIMD_SN_SSE_H
#define SIMD_SN_SSE_H

#include <stddef.h>

/* Vec4f SSE wrapper (pointer ABI).
   All pointers denote 16-byte aligned buffers of 4 floats. */

void simdsn_vec4f_fill(float x, float *dst);
void simdsn_vec4f_load(const float *src, float *dst);
void simdsn_vec4f_loadu(const float *src, float *dst);
void simdsn_vec4f_store(const float *src, float *dst);
void simdsn_vec4f_storeu(const float *src, float *dst);

void simdsn_vec4f_add(const float *a, const float *b, float *dst);
void simdsn_vec4f_sub(const float *a, const float *b, float *dst);
void simdsn_vec4f_mul(const float *a, const float *b, float *dst);
void simdsn_vec4f_fma(const float *a, const float *b, const float *c, float *dst);

/* Dot product with a fixed reduction tree (width=4, n=4).
   The reduction order is deterministic and specified in ADR-013. */
float simdsn_vec4f_dot(const float *a, const float *b);

#endif
