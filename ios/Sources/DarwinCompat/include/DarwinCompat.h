#ifndef DUEDASH_DARWIN_COMPAT_H
#define DUEDASH_DARWIN_COMPAT_H

#include <stdint.h>

int32_t __isPlatformVersionAtLeast(uint32_t platform, uint32_t major, uint32_t minor, uint32_t subminor);
int32_t __isOSVersionAtLeast(int32_t major, int32_t minor, int32_t subminor);

#endif
