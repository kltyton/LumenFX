#pragma once

#if defined(_MSC_VER)
#include <immintrin.h>
#include <intrin.h>
#include <cstdint>

#define LFX_UNREACHABLE() __assume(0)

inline std::uint64_t lfx_read_cycle_counter() noexcept {
    return __rdtsc();
}
#else
#include <cmath>
#include <cstdint>

#if defined(__aarch64__) || defined(_M_ARM64)
#include "third_party/sse2neon.h"
#elif defined(__x86_64__) || defined(_M_X64)
#include <immintrin.h>
#include <cpuid.h>
#else
#error "Unsupported architecture for LumenFX native SIMD math"
#endif

#define LFX_UNREACHABLE() __builtin_unreachable()

inline std::uint64_t lfx_read_cycle_counter() noexcept {
#if defined(__x86_64__) || defined(__i386__)
    return __builtin_ia32_rdtsc();
#elif defined(__aarch64__)
    std::uint64_t count = 0;
    __asm__ volatile("mrs %0, cntvct_el0" : "=r"(count));
    return count;
#else
    return 0;
#endif
}

// 4-lane / 2-lane transcendental helpers matching MSVC SVML intrinsics on non-MSVC toolchains.
namespace lfx_svml {
template <typename Fn>
inline __m128 apply_unary_ps(__m128 x, Fn fn) noexcept {
    alignas(16) float in[4];
    alignas(16) float out[4];
    _mm_storeu_ps(in, x);
    for (int i = 0; i < 4; ++i) out[i] = fn(in[i]);
    return _mm_loadu_ps(out);
}

template <typename Fn>
inline __m128 apply_binary_ps(__m128 a, __m128 b, Fn fn) noexcept {
    alignas(16) float la[4];
    alignas(16) float lb[4];
    alignas(16) float out[4];
    _mm_storeu_ps(la, a);
    _mm_storeu_ps(lb, b);
    for (int i = 0; i < 4; ++i) out[i] = fn(la[i], lb[i]);
    return _mm_loadu_ps(out);
}
} // namespace lfx_svml

inline __m128 _mm_sin_ps(__m128 x) noexcept { return lfx_svml::apply_unary_ps(x, [](float v) { return std::sinf(v); }); }
inline __m128 _mm_cos_ps(__m128 x) noexcept { return lfx_svml::apply_unary_ps(x, [](float v) { return std::cosf(v); }); }
inline __m128 _mm_tan_ps(__m128 x) noexcept { return lfx_svml::apply_unary_ps(x, [](float v) { return std::tanf(v); }); }
inline __m128 _mm_exp_ps(__m128 x) noexcept { return lfx_svml::apply_unary_ps(x, [](float v) { return std::expf(v); }); }
inline __m128 _mm_exp2_ps(__m128 x) noexcept { return lfx_svml::apply_unary_ps(x, [](float v) { return std::exp2f(v); }); }
inline __m128 _mm_log_ps(__m128 x) noexcept { return lfx_svml::apply_unary_ps(x, [](float v) { return std::logf(v); }); }
inline __m128 _mm_log2_ps(__m128 x) noexcept { return lfx_svml::apply_unary_ps(x, [](float v) { return std::log2f(v); }); }
inline __m128 _mm_atan_ps(__m128 x) noexcept { return lfx_svml::apply_unary_ps(x, [](float v) { return std::atanf(v); }); }
inline __m128 _mm_pow_ps(__m128 x, __m128 y) noexcept { return lfx_svml::apply_binary_ps(x, y, [](float a, float b) { return std::powf(a, b); }); }
inline __m128 _mm_atan2_ps(__m128 y, __m128 x) noexcept { return lfx_svml::apply_binary_ps(y, x, [](float a, float b) { return std::atan2f(a, b); }); }
inline __m128 _mm_fmod_ps(__m128 x, __m128 y) noexcept { return lfx_svml::apply_binary_ps(x, y, [](float a, float b) { return std::fmodf(a, b); }); }

inline __m128 _mm_sincos_ps(__m128* outCos, __m128 x) noexcept {
    alignas(16) float in[4];
    alignas(16) float s[4];
    alignas(16) float c[4];
    _mm_storeu_ps(in, x);
    for (int i = 0; i < 4; ++i) {
        s[i] = std::sinf(in[i]);
        c[i] = std::cosf(in[i]);
    }
    *outCos = _mm_loadu_ps(c);
    return _mm_loadu_ps(s);
}

inline __m128d _mm_sincos_pd(__m128d* outCos, __m128d x) noexcept {
    alignas(16) double in[2];
    alignas(16) double s[2];
    alignas(16) double c[2];
    _mm_storeu_pd(in, x);
    for (int i = 0; i < 2; ++i) {
        s[i] = std::sin(in[i]);
        c[i] = std::cos(in[i]);
    }
    *outCos = _mm_loadu_pd(c);
    return _mm_loadu_pd(s);
}
#endif

// The Linux x86-64 baseline (SSE2) has no vector round-to-zero instruction.
// Keep full float/double range here: converting via a signed int overflows for large angles.
inline __m128 lfx_truncate_ps(__m128 x) noexcept {
#if defined(__linux__) && defined(__x86_64__) && !defined(__SSE4_1__)
    return lfx_svml::apply_unary_ps(x, [](float value) { return std::trunc(value); });
#else
    return _mm_round_ps(x, _MM_FROUND_TO_ZERO | _MM_FROUND_NO_EXC);
#endif
}

inline __m128d lfx_truncate_pd(__m128d x) noexcept {
#if defined(__linux__) && defined(__x86_64__) && !defined(__SSE4_1__)
    alignas(16) double values[2];
    _mm_storeu_pd(values, x);
    return _mm_set_pd(std::trunc(values[1]), std::trunc(values[0]));
#else
    return _mm_round_pd(x, _MM_FROUND_TO_ZERO | _MM_FROUND_NO_EXC);
#endif
}
