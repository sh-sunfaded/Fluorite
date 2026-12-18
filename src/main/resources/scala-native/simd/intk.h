/* SPDX-License-Identifier: LGPL-3.0-only */
#ifndef SIMD_SN_INTK_H
#define SIMD_SN_INTK_H

#include <stdint.h>

/* Integer / byte Batch kernels added on the Fluorite side (M24).  Not part of
   simd_sn upstream v0.1.0.  One call processes a whole array; the FFI is
   crossed once per array.  Unlike the float kernels these use unaligned
   loads/stores, so any pointer is valid (no 32-byte contract; Scala arrays
   are not 32-byte aligned).  n is the element count, any n >= 0; the
   n mod 32 (bytes) / n mod 8 (u32) tail is handled in scalar code. */

/* Length of the leading run of printable ASCII (0x20..0x7e) in p[0, n). */
int32_t simdsn_u8_ascii_run(const uint8_t *p, int32_t n);

/* Index of the first i in [0, n) with a[i] != b[i]; n when all equal. */
int32_t simdsn_u32_mismatch(const uint32_t *a, const uint32_t *b, int32_t n);

/* dst[i] = v for i in [0, n). */
void simdsn_u32_fill(uint32_t v, uint32_t *dst, int32_t n);

#endif
