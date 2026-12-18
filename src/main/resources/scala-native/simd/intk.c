/* SPDX-License-Identifier: LGPL-3.0-only */
#include "intk.h"

#include <immintrin.h>

int32_t simdsn_u8_ascii_run(const uint8_t *p, int32_t n) {
  int32_t i = 0;
  const __m256i lo = _mm256_set1_epi8(0x1f);
  const __m256i hi = _mm256_set1_epi8(0x7f);
  for (; i + 32 <= n; i += 32) {
    __m256i x = _mm256_loadu_si256((const __m256i *)(p + i));
    /* signed compare: bytes >= 0x80 are negative and fail the lower bound */
    __m256i ok = _mm256_and_si256(_mm256_cmpgt_epi8(x, lo), _mm256_cmpgt_epi8(hi, x));
    uint32_t m = (uint32_t)_mm256_movemask_epi8(ok);
    if (m != 0xffffffffu) return i + (int32_t)__builtin_ctz(~m);
  }
  for (; i < n; i++) {
    uint8_t c = p[i];
    if (c < 0x20 || c > 0x7e) return i;
  }
  return n;
}

int32_t simdsn_u32_mismatch(const uint32_t *a, const uint32_t *b, int32_t n) {
  int32_t i = 0;
  for (; i + 8 <= n; i += 8) {
    __m256i x = _mm256_loadu_si256((const __m256i *)(a + i));
    __m256i y = _mm256_loadu_si256((const __m256i *)(b + i));
    uint32_t m = (uint32_t)_mm256_movemask_ps(_mm256_castsi256_ps(_mm256_cmpeq_epi32(x, y)));
    if (m != 0xffu) return i + (int32_t)__builtin_ctz(~m);
  }
  for (; i < n; i++)
    if (a[i] != b[i]) return i;
  return n;
}

void simdsn_u32_fill(uint32_t v, uint32_t *dst, int32_t n) {
  int32_t i = 0;
  __m256i x = _mm256_set1_epi32((int32_t)v);
  for (; i + 8 <= n; i += 8) _mm256_storeu_si256((__m256i *)(dst + i), x);
  for (; i < n; i++) dst[i] = v;
}
