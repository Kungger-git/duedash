# Source this file to use the local Arch/Linux Android + Rust toolchain.
# All paths can be overridden by exporting JAVA_HOME / ANDROID_HOME first.
if [[ -z "${JAVA_HOME:-}" || ! -x "${JAVA_HOME}/bin/java" ]]; then
    for candidate in \
        "$HOME/.local/share/wol-toolchain/jdk17" \
        "$HOME/.jdks/temurin-17" \
        "/usr/lib/jvm/java-17-openjdk" \
        "/usr/lib/jvm/java-17-openjdk-amd64"; do
        if [[ -x "$candidate/bin/java" ]]; then
            export JAVA_HOME="$candidate"
            break
        fi
    done
fi
if [[ -z "${ANDROID_HOME:-}" || ! -d "${ANDROID_HOME}" ]]; then
    for candidate in \
        "$HOME/.local/share/wol-toolchain/android-sdk" \
        "$HOME/Android/Sdk" \
        "$HOME/Android/sdk" \
        "/opt/android-sdk"; do
        if [[ -d "$candidate/platforms" ]]; then
            export ANDROID_HOME="$candidate"
            break
        fi
    done
fi
if [[ -z "${JAVA_HOME:-}" || ! -x "${JAVA_HOME}/bin/java" ]]; then
    echo "error: JDK 17+ not found; set JAVA_HOME (see README Arch Linux setup)." >&2
    return 1 2>/dev/null || exit 1
fi
if [[ -z "${ANDROID_HOME:-}" || ! -d "${ANDROID_HOME}" ]]; then
    echo "error: Android SDK not found; set ANDROID_HOME (see README Arch Linux setup)." >&2
    return 1 2>/dev/null || exit 1
fi
export ANDROID_SDK_ROOT="${ANDROID_HOME}"
export PATH="${JAVA_HOME}/bin:${ANDROID_HOME}/platform-tools:${ANDROID_HOME}/build-tools/36.0.0:${HOME}/.cargo/bin:${PATH}"
