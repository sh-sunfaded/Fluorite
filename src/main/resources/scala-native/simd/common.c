/* SPDX-License-Identifier: LGPL-3.0-only */
#include "common.h"
#include <stdlib.h>
#include <assert.h>

/* ADR-016: size is rounded up to a multiple of alignment before
   calling aligned_alloc, to satisfy environments that expect it. */
void* simdsn_alloc_aligned(size_t bytes, size_t alignment) {
    assert(alignment != 0);
    assert((alignment & (alignment - 1)) == 0); /* power of two */
    size_t sz = (bytes + alignment - 1) & ~(alignment - 1);
    if (sz == 0) sz = alignment;
    void *p = aligned_alloc(alignment, sz);
    return p;
}

void simdsn_free_aligned(void *p) {
    free(p);
}
