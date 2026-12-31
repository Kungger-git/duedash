// The slim xtool Darwin SDK used on this machine does not ship compiler-rt's
// builtins archive, so Swift's availability checks need this fallback shim.
// iOS 13+ exposes _availability_version_check in libSystem, which is the same
// API compiler-rt uses; this keeps #available and @available behavior exact.
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/sysctl.h>

typedef struct {
    uint32_t platform;
    uint32_t version;
} dyld_build_version_t;

extern bool _availability_version_check(uint32_t count,
                                        dyld_build_version_t versions[])
    __attribute__((weak_import));

static uint32_t construct_version(uint32_t major, uint32_t minor,
                                  uint32_t subminor) {
    return ((major & 0xffffu) << 16) | ((minor & 0xffu) << 8) |
           (subminor & 0xffu);
}

static bool os_version_at_least(uint32_t major, uint32_t minor,
                                uint32_t subminor) {
    char version[64] = {0};
    size_t size = sizeof(version);
    if (sysctlbyname("kern.osproductversion", version, &size, NULL, 0) != 0) {
        return false;
    }
    unsigned long actual_major = 0, actual_minor = 0, actual_patch = 0;
    if (sscanf(version, "%lu.%lu.%lu", &actual_major, &actual_minor,
               &actual_patch) < 2) {
        return false;
    }
    if (actual_major != major) return actual_major > major;
    if (actual_minor != minor) return actual_minor > minor;
    return actual_patch >= subminor;
}

int32_t __isPlatformVersionAtLeast(uint32_t platform, uint32_t major,
                                   uint32_t minor, uint32_t subminor) {
    if (_availability_version_check) {
        dyld_build_version_t version = {
            platform, construct_version(major, minor, subminor)};
        return _availability_version_check(1, &version) ? 1 : 0;
    }
    return os_version_at_least(major, minor, subminor) ? 1 : 0;
}

int32_t __isOSVersionAtLeast(int32_t major, int32_t minor, int32_t subminor) {
    return os_version_at_least((uint32_t)major, (uint32_t)minor,
                               (uint32_t)subminor)
               ? 1
               : 0;
}
