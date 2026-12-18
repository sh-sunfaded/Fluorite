#ifndef SIMD_SN_COMMON_H
#define SIMD_SN_COMMON_H

#include <stddef.h>
#include <stdint.h>

/* AVX2=32B / AVX-512=64B の整列をC側で確保するアロケータ。
   stackalloc の ABI 依存アライメントには頼らない (SPEC.md §3)。 */
void* simdsn_alloc_aligned(size_t bytes, size_t alignment);
void  simdsn_free_aligned(void* p);

#endif
