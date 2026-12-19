#include "vector_vm_ops.h"
#include "platform_simd.h"
#include <cmath>
#include <cstring>

namespace lumenfx::vm {
namespace {

constexpr float kEps = 1.e-8f;

inline float bits_to_float(int32_t v) {
    float f;
    std::memcpy(&f, &v, sizeof(f));
    return f;
}

inline int32_t float_to_bits(float f) {
    int32_t v;
    std::memcpy(&v, &f, sizeof(v));
    return v;
}

inline int32_t float_to_int(float v) {
    return (v >= -2147483648.0f && v < 2147483648.0f) ? static_cast<int32_t>(v) : INT32_MIN;
}

inline float half_to_float_scalar(int32_t raw) {
    const uint32_t h = static_cast<uint32_t>(raw) & 0xFFFFu;
    const uint32_t sign = (h & 0x8000u) << 16;
    const uint32_t exp = (h >> 10) & 0x1Fu;
    const uint32_t mant = h & 0x03FFu;
    uint32_t out;
    if (exp == 0) {
        if (mant == 0) {
            out = sign;
        } else {
            uint32_t m = mant;
            int32_t e = -14;
            while ((m & 0x0400u) == 0) {
                m <<= 1;
                --e;
            }
            m &= 0x03FFu;
            out = sign | (static_cast<uint32_t>(e + 127) << 23) | (m << 13);
        }
    } else if (exp == 31) {
        out = sign | 0x7F800000u | (mant << 13);
        if (mant != 0) out |= 0x00400000u; // Quiet NaN, matches Java Float.float16ToFloat
    } else {
        out = sign | ((exp + 112u) << 23) | (mant << 13);
    }
    return bits_to_float(static_cast<int32_t>(out));
}

inline __m256 load_f8(const int32_t* ptr, bool isConst, int32_t i) {
    return isConst ? _mm256_broadcast_ss(reinterpret_cast<const float*>(ptr))
                   : _mm256_loadu_ps(reinterpret_cast<const float*>(ptr + i));
}

inline __m256i load_i8(const int32_t* ptr, bool isConst, int32_t i) {
    return isConst ? _mm256_set1_epi32(ptr[0])
                   : _mm256_loadu_si256(reinterpret_cast<const __m256i*>(ptr + i));
}

inline __m128 load_f4(const int32_t* ptr, bool isConst, int32_t i) {
    return isConst ? _mm_broadcast_ss(reinterpret_cast<const float*>(ptr))
                   : _mm_loadu_ps(reinterpret_cast<const float*>(ptr + i));
}

inline __m128i load_i4(const int32_t* ptr, bool isConst, int32_t i) {
    return isConst ? _mm_set1_epi32(ptr[0])
                   : _mm_loadu_si128(reinterpret_cast<const __m128i*>(ptr + i));
}

inline void store_f8(int32_t* dst, int32_t i, __m256 v) {
    _mm256_storeu_ps(reinterpret_cast<float*>(dst + i), v);
}

inline void store_i8(int32_t* dst, int32_t i, __m256i v) {
    _mm256_storeu_si256(reinterpret_cast<__m256i*>(dst + i), v);
}

inline void store_f4(int32_t* dst, int32_t i, __m128 v) {
    _mm_storeu_ps(reinterpret_cast<float*>(dst + i), v);
}

inline void store_i4(int32_t* dst, int32_t i, __m128i v) {
    _mm_storeu_si128(reinterpret_cast<__m128i*>(dst + i), v);
}

inline __m256 safe_div8(__m256 a, __m256 b, __m256 signless, __m256 eps) {
    const __m256 valid = _mm256_cmp_ps(_mm256_and_ps(b, signless), eps, _CMP_GT_OQ);
    return _mm256_and_ps(valid, _mm256_div_ps(a, b));
}

inline __m128 safe_div4(__m128 a, __m128 b, __m128 signless, __m128 eps) {
    const __m128 valid = _mm_cmpgt_ps(_mm_and_ps(b, signless), eps);
    return _mm_and_ps(valid, _mm_div_ps(a, b));
}

inline __m256 select_f8(__m256 m, __m256 yes, __m256 no) {
    return _mm256_or_ps(_mm256_and_ps(m, yes), _mm256_andnot_ps(m, no));
}

inline __m256i select_i8(__m256i m, __m256i yes, __m256i no) {
    return _mm256_or_si256(_mm256_and_si256(m, yes), _mm256_andnot_si256(m, no));
}

inline __m128 select_f4(__m128 m, __m128 yes, __m128 no) {
    return _mm_or_ps(_mm_and_ps(m, yes), _mm_andnot_ps(m, no));
}

inline __m128i select_i4(__m128i m, __m128i yes, __m128i no) {
    return _mm_or_si128(_mm_and_si128(m, yes), _mm_andnot_si128(m, no));
}

inline void xorwow_next4(int32_t* w, float out[4]) {
    for (int lane = 0; lane < 4; ++lane) {
        uint32_t t = static_cast<uint32_t>(w[16 + lane]);
        const uint32_t s = static_cast<uint32_t>(w[lane]);
        w[16 + lane] = w[12 + lane];
        w[12 + lane] = w[8 + lane];
        w[8 + lane] = w[4 + lane];
        w[4 + lane] = static_cast<int32_t>(s);
        t ^= t >> 2;
        t ^= t << 1;
        t ^= s << 4;
        w[lane] = static_cast<int32_t>(t);
        w[20 + lane] = static_cast<int32_t>(static_cast<uint32_t>(w[20 + lane]) + 362437u);
        const uint32_t bits = t + static_cast<uint32_t>(w[20 + lane]);
        out[lane] = bits_to_float(static_cast<int32_t>((bits >> 9) | 0x3F800000u)) - 1.0f;
    }
}

inline __m128 eval_transcendental4(int32_t op, __m128 x, __m128 y, __m128 eps, __m128 signless, __m128 one) {
    switch (op) {
        case OP_RCP:
            return _mm_and_ps(_mm_cmpgt_ps(_mm_and_ps(x, signless), eps), _mm_rcp_ps(x));
        case OP_RSQ:
            return _mm_and_ps(_mm_cmpgt_ps(x, eps), _mm_div_ps(one, _mm_sqrt_ps(x)));
        case OP_SIN: return _mm_sin_ps(x);
        case OP_COS: return _mm_cos_ps(x);
        case OP_TAN: return _mm_tan_ps(x);
        case OP_EXP: return _mm_exp_ps(x);
        case OP_EXP2: return _mm_exp2_ps(x);
        case OP_LOG: return _mm_and_ps(_mm_cmpgt_ps(x, _mm_setzero_ps()), _mm_log_ps(x));
        case OP_LOG2: return _mm_log2_ps(x);
        case OP_POW: return _mm_and_ps(_mm_cmpgt_ps(x, eps), _mm_pow_ps(x, y));
        case OP_ACOS: {
            const __m128 sq = _mm_mul_ps(_mm_sub_ps(one, x), _mm_add_ps(one, x));
            const __m128 rt = _mm_and_ps(_mm_cmpgt_ps(sq, eps), _mm_sqrt_ps(sq));
            return _mm_atan2_ps(rt, x);
        }
        case OP_ASIN: {
            const __m128 sq = _mm_mul_ps(_mm_sub_ps(one, x), _mm_add_ps(one, x));
            const __m128 rt = _mm_and_ps(_mm_cmpgt_ps(sq, eps), _mm_sqrt_ps(sq));
            return _mm_sub_ps(_mm_set1_ps(3.14159265359f * 0.25f), _mm_atan2_ps(rt, x));
        }
        case OP_ATAN: return _mm_atan_ps(x);
        case OP_ATAN2: return _mm_atan2_ps(x, y);
        case OP_FMOD:
        case OP_FMOD_ADD: {
            const __m128 invalid = _mm_cmple_ps(_mm_and_ps(y, signless), eps);
            return _mm_andnot_ps(invalid, _mm_fmod_ps(x, y));
        }
        default: return _mm_setzero_ps();
    }
}

} // namespace

void execute_block_avx2(
    int32_t* __restrict slab,
    const int32_t* __restrict regOffsets,
    const int32_t* __restrict regStrides,
    const int32_t* __restrict bytecode,
    int32_t instrCount,
    int32_t laneStart,
    int32_t laneCount,
    int32_t execBase,
    int32_t* __restrict randomWords)
{
    const __m256 vEps8 = _mm256_set1_ps(kEps);
    const __m256 vSignless8 = _mm256_castsi256_ps(_mm256_set1_epi32(0x7FFFFFFF));
    const __m256 vZero8 = _mm256_setzero_ps();
    const __m256 vOne8 = _mm256_set1_ps(1.0f);
    const __m256 vNegOne8 = _mm256_set1_ps(-1.0f);
    const __m256i vZeroI8 = _mm256_setzero_si256();
    const __m256i vOneI8 = _mm256_set1_epi32(1);
    const __m256i vNegOneI8 = _mm256_set1_epi32(-1);
    const __m256i vMask31_8 = _mm256_set1_epi32(31);

    const __m128 vEps4 = _mm_set1_ps(kEps);
    const __m128 vSignless4 = _mm_castsi128_ps(_mm_set1_epi32(0x7FFFFFFF));
    const __m128 vZero4 = _mm_setzero_ps();
    const __m128 vOne4 = _mm_set1_ps(1.0f);
    const __m128 vNegOne4 = _mm_set1_ps(-1.0f);
    const __m128i vZeroI4 = _mm_setzero_si128();
    const __m128i vOneI4 = _mm_set1_epi32(1);
    const __m128i vNegOneI4 = _mm_set1_epi32(-1);
    const __m128i vMask31_4 = _mm_set1_epi32(31);

    const int32_t vecEnd = laneCount & ~7;

    // Helpers to compute register pointers anchored at laneStart (for non-const registers).
    auto ptr = [&](int32_t reg) -> const int32_t* {
        return slab + regOffsets[reg] + (regStrides[reg] == 0 ? 0 : laneStart);
    };
    auto dptr = [&](int32_t reg) -> int32_t* {
        return slab + regOffsets[reg] + laneStart;
    };
    auto isConst = [&](int32_t reg) -> bool {
        return regStrides[reg] == 0;
    };

    for (int32_t pc = 0; pc < instrCount; ++pc) {
        const int32_t* ins = bytecode + pc * kInstrWords;
        const int32_t op = ins[0];
        int32_t* __restrict dst = dptr(ins[1]);

        switch (op) {
            case OP_NOISE:
                std::memset(dst, 0, static_cast<size_t>(laneCount) * sizeof(int32_t));
                break;

            case OP_COPY: {
                const int32_t* a = ptr(ins[3]);
                if (isConst(ins[3])) {
                    const __m256i v8 = _mm256_set1_epi32(a[0]);
                    for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, v8);
                    if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_set1_epi32(a[0]));
                } else {
                    std::memcpy(dst, a, static_cast<size_t>(laneCount) * sizeof(int32_t));
                }
                break;
            }

            case OP_ADD: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(load_f8(a, aC, i), load_f8(b, bC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_SUB: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_sub_ps(load_f8(a, aC, i), load_f8(b, bC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_sub_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_MUL: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_DIV: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                if (bC) {
                    const float y = bits_to_float(b[0]);
                    if (std::fabs(y) > kEps) {
                        const __m256 vy8 = _mm256_set1_ps(y);
                        for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_div_ps(load_f8(a, aC, i), vy8));
                        if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_div_ps(load_f4(a, aC, vecEnd), _mm_set1_ps(y)));
                    } else {
                        std::memset(dst, 0, static_cast<size_t>(laneCount) * sizeof(int32_t));
                    }
                } else {
                    for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, safe_div8(load_f8(a, aC, i), load_f8(b, false, i), vSignless8, vEps8));
                    if (vecEnd < laneCount) store_f4(dst, vecEnd, safe_div4(load_f4(a, aC, vecEnd), load_f4(b, false, vecEnd), vSignless4, vEps4));
                }
                break;
            }
            case OP_MAD: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)));
                break;
            }
            case OP_LERP: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    const __m256 x = load_f8(a, aC, i), y = load_f8(b, bC, i), z = load_f8(c, cC, i);
                    store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(y, z), _mm256_mul_ps(x, _mm256_sub_ps(vOne8, z))));
                }
                if (vecEnd < laneCount) {
                    const __m128 x = load_f4(a, aC, vecEnd), y = load_f4(b, bC, vecEnd), z = load_f4(c, cC, vecEnd);
                    store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(y, z), _mm_mul_ps(x, _mm_sub_ps(vOne4, z))));
                }
                break;
            }
            case OP_CLAMP: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_min_ps(_mm256_max_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_min_ps(_mm_max_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)));
                break;
            }
            case OP_MIN: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_min_ps(load_f8(a, aC, i), load_f8(b, bC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_min_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_MAX: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_max_ps(load_f8(a, aC, i), load_f8(b, bC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_max_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_ABS: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_and_ps(load_f8(a, aC, i), vSignless8));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_and_ps(load_f4(a, aC, vecEnd), vSignless4));
                break;
            }
            case OP_NEG: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_sub_ps(vZero8, load_f8(a, aC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_sub_ps(vZero4, load_f4(a, aC, vecEnd)));
                break;
            }
            case OP_SQRT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    const __m256 x = load_f8(a, aC, i);
                    store_f8(dst, i, _mm256_and_ps(_mm256_cmp_ps(x, vEps8, _CMP_GT_OQ), _mm256_sqrt_ps(x)));
                }
                if (vecEnd < laneCount) {
                    const __m128 x = load_f4(a, aC, vecEnd);
                    store_f4(dst, vecEnd, _mm_and_ps(_mm_cmpgt_ps(x, vEps4), _mm_sqrt_ps(x)));
                }
                break;
            }
            case OP_FLOOR: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_floor_ps(load_f8(a, aC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_floor_ps(load_f4(a, aC, vecEnd)));
                break;
            }
            case OP_CEIL: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_ceil_ps(load_f8(a, aC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_ceil_ps(load_f4(a, aC, vecEnd)));
                break;
            }
            case OP_TRUNC: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_round_ps(load_f8(a, aC, i), _MM_FROUND_TO_ZERO | _MM_FROUND_NO_EXC));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_round_ps(load_f4(a, aC, vecEnd), _MM_FROUND_TO_ZERO | _MM_FROUND_NO_EXC));
                break;
            }
            case OP_FRAC: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    const __m256 x = load_f8(a, aC, i);
                    store_f8(dst, i, _mm256_sub_ps(x, _mm256_round_ps(x, _MM_FROUND_TO_ZERO | _MM_FROUND_NO_EXC)));
                }
                if (vecEnd < laneCount) {
                    const __m128 x = load_f4(a, aC, vecEnd);
                    store_f4(dst, vecEnd, _mm_sub_ps(x, _mm_round_ps(x, _MM_FROUND_TO_ZERO | _MM_FROUND_NO_EXC)));
                }
                break;
            }
            case OP_ROUND: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_round_ps(load_f8(a, aC, i), _MM_FROUND_TO_NEAREST_INT | _MM_FROUND_NO_EXC));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_round_ps(load_f4(a, aC, vecEnd), _MM_FROUND_TO_NEAREST_INT | _MM_FROUND_NO_EXC));
                break;
            }
            case OP_SIGN: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    const __m256 ge = _mm256_cmp_ps(load_f8(a, aC, i), vZero8, _CMP_GE_OQ);
                    store_f8(dst, i, select_f8(ge, vOne8, vNegOne8));
                }
                if (vecEnd < laneCount) {
                    const __m128 ge = _mm_cmpge_ps(load_f4(a, aC, vecEnd), vZero4);
                    store_f4(dst, vecEnd, select_f4(ge, vOne4, vNegOne4));
                }
                break;
            }
            case OP_STEP: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    const __m256 ge = _mm256_cmp_ps(_mm256_sub_ps(load_f8(b, bC, i), load_f8(a, aC, i)), vZero8, _CMP_GE_OQ);
                    store_f8(dst, i, _mm256_and_ps(ge, vOne8));
                }
                if (vecEnd < laneCount) {
                    const __m128 ge = _mm_cmpge_ps(_mm_sub_ps(load_f4(b, bC, vecEnd), load_f4(a, aC, vecEnd)), vZero4);
                    store_f4(dst, vecEnd, _mm_and_ps(ge, vOne4));
                }
                break;
            }

            // Transcendentals (exact 4-lane SVML parity with NativeVectorMath.evaluate)
            case OP_RCP: case OP_RSQ: case OP_SIN: case OP_COS: case OP_TAN:
            case OP_EXP: case OP_EXP2: case OP_LOG: case OP_LOG2:
            case OP_POW: case OP_ACOS: case OP_ASIN: case OP_ATAN: case OP_ATAN2:
            case OP_FMOD: case OP_FMOD_ADD: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ins[4] >= 0 ? ptr(ins[4]) : a;
                const bool bC = ins[4] >= 0 ? isConst(ins[4]) : aC;
                const int32_t* c = op == OP_FMOD_ADD ? ptr(ins[5]) : nullptr;
                const bool cC = op == OP_FMOD_ADD ? isConst(ins[5]) : true;
                for (int32_t i = 0; i < laneCount; i += 4) {
                    __m128 res = eval_transcendental4(op, load_f4(a, aC, i), load_f4(b, bC, i), vEps4, vSignless4, vOne4);
                    if (op == OP_FMOD_ADD) res = _mm_add_ps(res, load_f4(c, cC, i));
                    store_f4(dst, i, res);
                }
                break;
            }
            case OP_SIN_COS: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                int32_t* __restrict dstCos = dptr(ins[2]);
                for (int32_t i = 0; i < laneCount; i += 4) {
                    __m128 cVal;
                    const __m128 sVal = _mm_sincos_ps(&cVal, load_f4(a, aC, i));
                    store_f4(dst, i, sVal);
                    store_f4(dstCos, i, cVal);
                }
                break;
            }

            case OP_RANDOM:
            case OP_RANDOMI:
            case OP_RANDOM_ADD:
            case OP_RANDOM_2X: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = op == OP_RANDOM_ADD ? ptr(ins[4]) : nullptr;
                const bool bC = op == OP_RANDOM_ADD ? isConst(ins[4]) : true;
                int32_t* __restrict dst2 = op == OP_RANDOM_2X ? dptr(ins[2]) : nullptr;
                float randA[4], randB[4];
                for (int32_t i = 0; i < laneCount; i += 4) {
                    xorwow_next4(randomWords, randA);
                    if (op == OP_RANDOM_2X) xorwow_next4(randomWords, randB);
                    for (int lane = 0; lane < 4; ++lane) {
                        const float scale = bits_to_float(aC ? a[0] : a[i + lane]);
                        float value = randA[lane] * scale;
                        if (op == OP_RANDOM_ADD) value += bits_to_float(bC ? b[0] : b[i + lane]);
                        dst[i + lane] = (op == OP_RANDOMI) ? float_to_int(value) : float_to_bits(value);
                        if (op == OP_RANDOM_2X) dst2[i + lane] = float_to_bits(randB[lane] * scale);
                    }
                }
                break;
            }

            // Float comparisons
            case OP_CMPLT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_LT_OQ));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cmplt_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_CMPLE: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_LE_OQ));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cmple_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_CMPGT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_GT_OQ));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cmpgt_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_CMPGE: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_GE_OQ));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cmpge_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_CMPEQ: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_EQ_OQ));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cmpeq_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_CMPNEQ: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_NEQ_UQ));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cmpneq_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_SELECT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, select_i8(load_i8(a, aC, i), load_i8(b, bC, i), load_i8(c, cC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, select_i4(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd), load_i4(c, cC, vecEnd)));
                break;
            }

            // Integer arithmetic & logic
            case OP_ADDI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_add_epi32(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_add_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_SUBI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_sub_epi32(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_sub_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_MULI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_mullo_epi32(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_mullo_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_DIVI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < laneCount; ++i) {
                    const int32_t av = aC ? a[0] : a[i];
                    const int32_t bv = bC ? b[0] : b[i];
                    dst[i] = bv == 0 ? 0 : (av == INT32_MIN && bv == -1 ? INT32_MAX : av / bv);
                }
                break;
            }
            case OP_CLAMPI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_min_epi32(_mm256_max_epi32(load_i8(a, aC, i), load_i8(b, bC, i)), load_i8(c, cC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_min_epi32(_mm_max_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), load_i4(c, cC, vecEnd)));
                break;
            }
            case OP_MINI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_min_epi32(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_min_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_MAXI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_max_epi32(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_max_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_ABSI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_abs_epi32(load_i8(a, aC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_abs_epi32(load_i4(a, aC, vecEnd)));
                break;
            }
            case OP_NEGI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_sub_epi32(vZeroI8, load_i8(a, aC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_sub_epi32(vZeroI4, load_i4(a, aC, vecEnd)));
                break;
            }
            case OP_SIGNI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    const __m256i lt = _mm256_cmpgt_epi32(vZeroI8, load_i8(a, aC, i));
                    store_i8(dst, i, select_i8(lt, vNegOneI8, vOneI8));
                }
                if (vecEnd < laneCount) {
                    const __m128i lt = _mm_cmpgt_epi32(vZeroI4, load_i4(a, aC, vecEnd));
                    store_i4(dst, vecEnd, select_i4(lt, vNegOneI4, vOneI4));
                }
                break;
            }
            case OP_CMPLTI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_cmpgt_epi32(load_i8(b, bC, i), load_i8(a, aC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_cmpgt_epi32(load_i4(b, bC, vecEnd), load_i4(a, aC, vecEnd)));
                break;
            }
            case OP_CMPLEI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_xor_si256(_mm256_cmpgt_epi32(load_i8(a, aC, i), load_i8(b, bC, i)), vNegOneI8));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_xor_si128(_mm_cmpgt_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), vNegOneI4));
                break;
            }
            case OP_CMPGTI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_cmpgt_epi32(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_cmpgt_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_CMPGEI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_xor_si256(_mm256_cmpgt_epi32(load_i8(b, bC, i), load_i8(a, aC, i)), vNegOneI8));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_xor_si128(_mm_cmpgt_epi32(load_i4(b, bC, vecEnd), load_i4(a, aC, vecEnd)), vNegOneI4));
                break;
            }
            case OP_CMPEQI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_cmpeq_epi32(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_cmpeq_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_CMPNEQI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_xor_si256(_mm256_cmpeq_epi32(load_i8(a, aC, i), load_i8(b, bC, i)), vNegOneI8));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_xor_si128(_mm_cmpeq_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), vNegOneI4));
                break;
            }
            case OP_BIT_AND: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_and_si256(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_and_si128(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_BIT_OR: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_or_si256(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_or_si128(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_BIT_XOR: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_xor_si256(load_i8(a, aC, i), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_xor_si128(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_BIT_NOT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_xor_si256(load_i8(a, aC, i), vNegOneI8));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_xor_si128(load_i4(a, aC, vecEnd), vNegOneI4));
                break;
            }
            case OP_BIT_LSHIFT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_sllv_epi32(load_i8(a, aC, i), _mm256_and_si256(load_i8(b, bC, i), vMask31_8)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_sllv_epi32(load_i4(a, aC, vecEnd), _mm_and_si128(load_i4(b, bC, vecEnd), vMask31_4)));
                break;
            }
            case OP_BIT_RSHIFT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_srlv_epi32(load_i8(a, aC, i), _mm256_and_si256(load_i8(b, bC, i), vMask31_8)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_srlv_epi32(load_i4(a, aC, vecEnd), _mm_and_si128(load_i4(b, bC, vecEnd), vMask31_4)));
                break;
            }

            // Conversions
            case OP_F2I: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_cvttps_epi32(load_f8(a, aC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_cvttps_epi32(load_f4(a, aC, vecEnd)));
                break;
            }
            case OP_I2F: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cvtepi32_ps(load_i8(a, aC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cvtepi32_ps(load_i4(a, aC, vecEnd)));
                break;
            }
            case OP_B2I: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_and_si256(load_i8(a, aC, i), vOneI8));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_and_si128(load_i4(a, aC, vecEnd), vOneI4));
                break;
            }
            case OP_B2F: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const __m256i mask8 = _mm256_set1_epi32(0x3F800000);
                const __m128i mask4 = _mm_set1_epi32(0x3F800000);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_and_si256(load_i8(a, aC, i), mask8));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_and_si128(load_i4(a, aC, vecEnd), mask4));
                break;
            }
            case OP_I2B: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_cmpgt_epi32(load_i8(a, aC, i), vZeroI8));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_cmpgt_epi32(load_i4(a, aC, vecEnd), vZeroI4));
                break;
            }
            case OP_F2B: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cmp_ps(load_f8(a, aC, i), vZero8, _CMP_GT_OQ));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cmpgt_ps(load_f4(a, aC, vecEnd), vZero4));
                break;
            }
            case OP_HALF_TO_FLOAT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                for (int32_t i = 0; i < laneCount; ++i) dst[i] = float_to_bits(half_to_float_scalar(aC ? a[0] : a[i]));
                break;
            }

            // EXEC_INDEX*
            case OP_EXEC_INDEX: {
                const int32_t base = execBase + laneStart;
                const __m256i ramp8 = _mm256_setr_epi32(0, 1, 2, 3, 4, 5, 6, 7);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_add_epi32(_mm256_set1_epi32(base + i), ramp8));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_add_epi32(_mm_set1_epi32(base + vecEnd), _mm_setr_epi32(0, 1, 2, 3)));
                break;
            }
            case OP_EXEC_INDEXF: {
                const int32_t base = execBase + laneStart;
                const __m256i ramp8 = _mm256_setr_epi32(0, 1, 2, 3, 4, 5, 6, 7);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cvtepi32_ps(_mm256_add_epi32(_mm256_set1_epi32(base + i), ramp8)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cvtepi32_ps(_mm_add_epi32(_mm_set1_epi32(base + vecEnd), _mm_setr_epi32(0, 1, 2, 3))));
                break;
            }
            case OP_EXEC_INDEX_ADDI: {
                const int32_t base = execBase + laneStart;
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const __m256i ramp8 = _mm256_setr_epi32(0, 1, 2, 3, 4, 5, 6, 7);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_add_epi32(_mm256_add_epi32(_mm256_set1_epi32(base + i), ramp8), load_i8(a, aC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_add_epi32(_mm_add_epi32(_mm_set1_epi32(base + vecEnd), _mm_setr_epi32(0, 1, 2, 3)), load_i4(a, aC, vecEnd)));
                break;
            }

            // Fused CMP_SELECT
            case OP_CMPLT_SELECT: case OP_CMPLE_SELECT: case OP_CMPEQ_SELECT:
            case OP_CMPLTI_SELECT: case OP_CMPLEI_SELECT: case OP_CMPEQI_SELECT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    __m256i m;
                    if (op == OP_CMPLT_SELECT) m = _mm256_castps_si256(_mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_LT_OQ));
                    else if (op == OP_CMPLE_SELECT) m = _mm256_castps_si256(_mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_LE_OQ));
                    else if (op == OP_CMPEQ_SELECT) m = _mm256_castps_si256(_mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_EQ_OQ));
                    else if (op == OP_CMPLTI_SELECT) m = _mm256_cmpgt_epi32(load_i8(b, bC, i), load_i8(a, aC, i));
                    else if (op == OP_CMPLEI_SELECT) m = _mm256_xor_si256(_mm256_cmpgt_epi32(load_i8(a, aC, i), load_i8(b, bC, i)), vNegOneI8);
                    else m = _mm256_cmpeq_epi32(load_i8(a, aC, i), load_i8(b, bC, i));
                    store_i8(dst, i, select_i8(m, load_i8(c, cC, i), load_i8(d, dC, i)));
                }
                if (vecEnd < laneCount) {
                    __m128i m;
                    if (op == OP_CMPLT_SELECT) m = _mm_castps_si128(_mm_cmplt_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                    else if (op == OP_CMPLE_SELECT) m = _mm_castps_si128(_mm_cmple_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                    else if (op == OP_CMPEQ_SELECT) m = _mm_castps_si128(_mm_cmpeq_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)));
                    else if (op == OP_CMPLTI_SELECT) m = _mm_cmpgt_epi32(load_i4(b, bC, vecEnd), load_i4(a, aC, vecEnd));
                    else if (op == OP_CMPLEI_SELECT) m = _mm_xor_si128(_mm_cmpgt_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), vNegOneI4);
                    else m = _mm_cmpeq_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd));
                    store_i4(dst, vecEnd, select_i4(m, load_i4(c, cC, vecEnd), load_i4(d, dC, vecEnd)));
                }
                break;
            }

            // Fused CMP_LOGIC_AND / CMP_LOGIC_OR
            case OP_CMPLT_LOGIC_AND: case OP_CMPLE_LOGIC_AND: case OP_CMPGT_LOGIC_AND:
            case OP_CMPGE_LOGIC_AND: case OP_CMPEQ_LOGIC_AND: case OP_CMPNEQ_LOGIC_AND:
            case OP_CMPLTI_LOGIC_AND: case OP_CMPLEI_LOGIC_AND: case OP_CMPGTI_LOGIC_AND:
            case OP_CMPGEI_LOGIC_AND: case OP_CMPEQI_LOGIC_AND: case OP_CMPNEI_LOGIC_AND:
            case OP_CMPLT_LOGIC_OR: case OP_CMPLE_LOGIC_OR: case OP_CMPGT_LOGIC_OR:
            case OP_CMPGE_LOGIC_OR: case OP_CMPEQ_LOGIC_OR: case OP_CMPNEQ_LOGIC_OR:
            case OP_CMPLTI_LOGIC_OR: case OP_CMPLEI_LOGIC_OR: case OP_CMPGTI_LOGIC_OR:
            case OP_CMPGEI_LOGIC_OR: case OP_CMPEQI_LOGIC_OR: case OP_CMPNEI_LOGIC_OR: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const bool isOr = op >= OP_CMPLT_LOGIC_OR;
                const int32_t kind = isOr ? (op - OP_CMPLT_LOGIC_OR) : (op - OP_CMPLT_LOGIC_AND);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    __m256i m;
                    switch (kind) {
                        case 0: m = _mm256_castps_si256(_mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_LT_OQ)); break;
                        case 1: m = _mm256_castps_si256(_mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_LE_OQ)); break;
                        case 2: m = _mm256_castps_si256(_mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_GT_OQ)); break;
                        case 3: m = _mm256_castps_si256(_mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_GE_OQ)); break;
                        case 4: m = _mm256_castps_si256(_mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_EQ_OQ)); break;
                        case 5: m = _mm256_castps_si256(_mm256_cmp_ps(load_f8(a, aC, i), load_f8(b, bC, i), _CMP_NEQ_UQ)); break;
                        case 6: m = _mm256_cmpgt_epi32(load_i8(b, bC, i), load_i8(a, aC, i)); break;
                        case 7: m = _mm256_xor_si256(_mm256_cmpgt_epi32(load_i8(a, aC, i), load_i8(b, bC, i)), vNegOneI8); break;
                        case 8: m = _mm256_cmpgt_epi32(load_i8(a, aC, i), load_i8(b, bC, i)); break;
                        case 9: m = _mm256_xor_si256(_mm256_cmpgt_epi32(load_i8(b, bC, i), load_i8(a, aC, i)), vNegOneI8); break;
                        case 10: m = _mm256_cmpeq_epi32(load_i8(a, aC, i), load_i8(b, bC, i)); break;
                        default: m = _mm256_xor_si256(_mm256_cmpeq_epi32(load_i8(a, aC, i), load_i8(b, bC, i)), vNegOneI8); break;
                    }
                    const __m256i cv = load_i8(c, cC, i);
                    store_i8(dst, i, isOr ? _mm256_or_si256(m, cv) : _mm256_and_si256(m, cv));
                }
                if (vecEnd < laneCount) {
                    __m128i m;
                    switch (kind) {
                        case 0: m = _mm_castps_si128(_mm_cmplt_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))); break;
                        case 1: m = _mm_castps_si128(_mm_cmple_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))); break;
                        case 2: m = _mm_castps_si128(_mm_cmpgt_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))); break;
                        case 3: m = _mm_castps_si128(_mm_cmpge_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))); break;
                        case 4: m = _mm_castps_si128(_mm_cmpeq_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))); break;
                        case 5: m = _mm_castps_si128(_mm_cmpneq_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))); break;
                        case 6: m = _mm_cmpgt_epi32(load_i4(b, bC, vecEnd), load_i4(a, aC, vecEnd)); break;
                        case 7: m = _mm_xor_si128(_mm_cmpgt_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), vNegOneI4); break;
                        case 8: m = _mm_cmpgt_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)); break;
                        case 9: m = _mm_xor_si128(_mm_cmpgt_epi32(load_i4(b, bC, vecEnd), load_i4(a, aC, vecEnd)), vNegOneI4); break;
                        case 10: m = _mm_cmpeq_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)); break;
                        default: m = _mm_xor_si128(_mm_cmpeq_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), vNegOneI4); break;
                    }
                    const __m128i cv = load_i4(c, cC, vecEnd);
                    store_i4(dst, vecEnd, isOr ? _mm_or_si128(m, cv) : _mm_and_si128(m, cv));
                }
                break;
            }

            // Fused float arithmetic
            case OP_MAD_ADD: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_add_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)), load_f8(d, dC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_add_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)), load_f4(d, dC, vecEnd)));
                break;
            }
            case OP_MAD_SUB0: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_sub_ps(_mm256_add_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)), load_f8(d, dC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_sub_ps(_mm_add_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)), load_f4(d, dC, vecEnd)));
                break;
            }
            case OP_MAD_SUB1: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_sub_ps(load_f8(d, dC, i), _mm256_add_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i))));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_sub_ps(load_f4(d, dC, vecEnd), _mm_add_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd))));
                break;
            }
            case OP_MAD_MUL: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_mul_ps(_mm256_add_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)), load_f8(d, dC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_mul_ps(_mm_add_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)), load_f4(d, dC, vecEnd)));
                break;
            }
            case OP_MAD_SQRT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_sqrt_ps(_mm256_add_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i))));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_sqrt_ps(_mm_add_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd))));
                break;
            }
            case OP_MAD_MAD0: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                const int32_t* e = ptr(ins[7]); const bool eC = isConst(ins[7]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(load_f8(d, dC, i), load_f8(e, eC, i)), _mm256_add_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i))));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(load_f4(d, dC, vecEnd), load_f4(e, eC, vecEnd)), _mm_add_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd))));
                break;
            }
            case OP_MAD_MAD1: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                const int32_t* e = ptr(ins[7]); const bool eC = isConst(ins[7]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(_mm256_add_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)), load_f8(d, dC, i)), load_f8(e, eC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(_mm_add_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)), load_f4(d, dC, vecEnd)), load_f4(e, eC, vecEnd)));
                break;
            }
            case OP_MUL_MAD0: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)), load_f8(d, dC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)), load_f4(d, dC, vecEnd)));
                break;
            }
            case OP_MUL_MAD1: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(load_f8(c, cC, i), load_f8(d, dC, i)), _mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i))));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(load_f4(c, cC, vecEnd), load_f4(d, dC, vecEnd)), _mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))));
                break;
            }
            case OP_MUL_SUB0: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_sub_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_sub_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)));
                break;
            }
            case OP_MUL_SUB1: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_sub_ps(load_f8(c, cC, i), _mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i))));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_sub_ps(load_f4(c, cC, vecEnd), _mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))));
                break;
            }
            case OP_MUL_MUL: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_mul_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_mul_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)));
                break;
            }
            case OP_MUL_MAX: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_max_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_max_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)));
                break;
            }
            case OP_MUL_2X: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                int32_t* __restrict dst2 = dptr(ins[2]);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    const __m256 r = _mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i));
                    store_f8(dst, i, r); store_f8(dst2, i, r);
                }
                if (vecEnd < laneCount) {
                    const __m128 r = _mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd));
                    store_f4(dst, vecEnd, r); store_f4(dst2, vecEnd, r);
                }
                break;
            }
            case OP_B2I_2X: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                int32_t* __restrict dst2 = dptr(ins[2]);
                for (int32_t i = 0; i < vecEnd; i += 8) {
                    const __m256i r = _mm256_and_si256(load_i8(a, aC, i), vOneI8);
                    store_i8(dst, i, r); store_i8(dst2, i, r);
                }
                if (vecEnd < laneCount) {
                    const __m128i r = _mm_and_si128(load_i4(a, aC, vecEnd), vOneI4);
                    store_i4(dst, vecEnd, r); store_i4(dst2, vecEnd, r);
                }
                break;
            }
            case OP_ADD_MAD1: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(load_f8(c, cC, i), load_f8(d, dC, i)), _mm256_add_ps(load_f8(a, aC, i), load_f8(b, bC, i))));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(load_f4(c, cC, vecEnd), load_f4(d, dC, vecEnd)), _mm_add_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))));
                break;
            }
            case OP_ADD_ADD: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_add_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_add_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)));
                break;
            }
            case OP_SUB_CMPLT1: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cmp_ps(load_f8(c, cC, i), _mm256_sub_ps(load_f8(a, aC, i), load_f8(b, bC, i)), _CMP_LT_OQ));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cmplt_ps(load_f4(c, cC, vecEnd), _mm_sub_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))));
                break;
            }
            case OP_SUB_MUL: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_mul_ps(_mm256_sub_ps(load_f8(a, aC, i), load_f8(b, bC, i)), load_f8(c, cC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_mul_ps(_mm_sub_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)));
                break;
            }
            case OP_SUB_NEG: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_sub_ps(vZero8, _mm256_sub_ps(load_f8(a, aC, i), load_f8(b, bC, i))));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_sub_ps(vZero4, _mm_sub_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))));
                break;
            }
            case OP_DIV_MAD0: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(safe_div8(load_f8(a, aC, i), load_f8(b, bC, i), vSignless8, vEps8), load_f8(c, cC, i)), load_f8(d, dC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(safe_div4(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd), vSignless4, vEps4), load_f4(c, cC, vecEnd)), load_f4(d, dC, vecEnd)));
                break;
            }
            case OP_DIV_MUL: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_mul_ps(safe_div8(load_f8(a, aC, i), load_f8(b, bC, i), vSignless8, vEps8), load_f8(c, cC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_mul_ps(safe_div4(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd), vSignless4, vEps4), load_f4(c, cC, vecEnd)));
                break;
            }
            case OP_MULI_ADDI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_add_epi32(_mm256_mullo_epi32(load_i8(a, aC, i), load_i8(b, bC, i)), load_i8(c, cC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_add_epi32(_mm_mullo_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), load_i4(c, cC, vecEnd)));
                break;
            }
            case OP_ADDI_BIT_RSHIFT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_srlv_epi32(_mm256_add_epi32(load_i8(a, aC, i), load_i8(b, bC, i)), _mm256_and_si256(load_i8(c, cC, i), vMask31_8)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_srlv_epi32(_mm_add_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), _mm_and_si128(load_i4(c, cC, vecEnd), vMask31_4)));
                break;
            }
            case OP_ADDI_MULI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_mullo_epi32(_mm256_add_epi32(load_i8(a, aC, i), load_i8(b, bC, i)), load_i8(c, cC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_mullo_epi32(_mm_add_epi32(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), load_i4(c, cC, vecEnd)));
                break;
            }
            case OP_I2F_DIV0: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, safe_div8(_mm256_cvtepi32_ps(load_i8(a, aC, i)), load_f8(b, bC, i), vSignless8, vEps8));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, safe_div4(_mm_cvtepi32_ps(load_i4(a, aC, vecEnd)), load_f4(b, bC, vecEnd), vSignless4, vEps4));
                break;
            }
            case OP_I2F_DIV1: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, safe_div8(load_f8(b, bC, i), _mm256_cvtepi32_ps(load_i8(a, aC, i)), vSignless8, vEps8));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, safe_div4(load_f4(b, bC, vecEnd), _mm_cvtepi32_ps(load_i4(a, aC, vecEnd)), vSignless4, vEps4));
                break;
            }
            case OP_I2F_MUL: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_mul_ps(_mm256_cvtepi32_ps(load_i8(a, aC, i)), load_f8(b, bC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_mul_ps(_mm_cvtepi32_ps(load_i4(a, aC, vecEnd)), load_f4(b, bC, vecEnd)));
                break;
            }
            case OP_I2F_MAD0: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(_mm256_cvtepi32_ps(load_i8(a, aC, i)), load_f8(b, bC, i)), load_f8(c, cC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(_mm_cvtepi32_ps(load_i4(a, aC, vecEnd)), load_f4(b, bC, vecEnd)), load_f4(c, cC, vecEnd)));
                break;
            }
            case OP_I2F_MAD1: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_mul_ps(load_f8(a, aC, i), load_f8(b, bC, i)), _mm256_cvtepi32_ps(load_i8(c, cC, i))));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_mul_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd)), _mm_cvtepi32_ps(load_i4(c, cC, vecEnd))));
                break;
            }
            case OP_DIV_F2I: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_cvttps_epi32(safe_div8(load_f8(a, aC, i), load_f8(b, bC, i), vSignless8, vEps8)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_cvttps_epi32(safe_div4(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd), vSignless4, vEps4)));
                break;
            }
            case OP_F2I_MAXI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_max_epi32(_mm256_cvttps_epi32(load_f8(a, aC, i)), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_max_epi32(_mm_cvttps_epi32(load_f4(a, aC, vecEnd)), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_F2I_SELECT1: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, select_i8(load_i8(a, aC, i), _mm256_cvttps_epi32(load_f8(b, bC, i)), load_i8(c, cC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, select_i4(load_i4(a, aC, vecEnd), _mm_cvttps_epi32(load_f4(b, bC, vecEnd)), load_i4(c, cC, vecEnd)));
                break;
            }
            case OP_F2I_ADDI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_add_epi32(_mm256_cvttps_epi32(load_f8(a, aC, i)), load_i8(b, bC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_add_epi32(_mm_cvttps_epi32(load_f4(a, aC, vecEnd)), load_i4(b, bC, vecEnd)));
                break;
            }
            case OP_BIT_AND_I2F: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cvtepi32_ps(_mm256_and_si256(load_i8(a, aC, i), load_i8(b, bC, i))));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cvtepi32_ps(_mm_and_si128(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd))));
                break;
            }
            case OP_BIT_OR_MULI: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_mullo_epi32(_mm256_or_si256(load_i8(a, aC, i), load_i8(b, bC, i)), load_i8(c, cC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_mullo_epi32(_mm_or_si128(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd)), load_i4(c, cC, vecEnd)));
                break;
            }
            case OP_MAX_F2I: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_cvttps_epi32(_mm256_max_ps(load_f8(a, aC, i), load_f8(b, bC, i))));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_cvttps_epi32(_mm_max_ps(load_f4(a, aC, vecEnd), load_f4(b, bC, vecEnd))));
                break;
            }
            case OP_SELECT_MUL: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_mul_ps(_mm256_castsi256_ps(select_i8(load_i8(a, aC, i), load_i8(b, bC, i), load_i8(c, cC, i))), load_f8(d, dC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_mul_ps(_mm_castsi128_ps(select_i4(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd), load_i4(c, cC, vecEnd))), load_f4(d, dC, vecEnd)));
                break;
            }
            case OP_SELECT_ADD: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                const int32_t* d = ptr(ins[6]); const bool dC = isConst(ins[6]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_add_ps(_mm256_castsi256_ps(select_i8(load_i8(a, aC, i), load_i8(b, bC, i), load_i8(c, cC, i))), load_f8(d, dC, i)));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_add_ps(_mm_castsi128_ps(select_i4(load_i4(a, aC, vecEnd), load_i4(b, bC, vecEnd), load_i4(c, cC, vecEnd))), load_f4(d, dC, vecEnd)));
                break;
            }
            case OP_BIT_RSHIFT_BIT_AND: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_and_si256(_mm256_srlv_epi32(load_i8(a, aC, i), _mm256_and_si256(load_i8(b, bC, i), vMask31_8)), load_i8(c, cC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_and_si128(_mm_srlv_epi32(load_i4(a, aC, vecEnd), _mm_and_si128(load_i4(b, bC, vecEnd), vMask31_4)), load_i4(c, cC, vecEnd)));
                break;
            }
            case OP_BIT_LSHIFT_BIT_OR: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                const int32_t* c = ptr(ins[5]); const bool cC = isConst(ins[5]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_i8(dst, i, _mm256_or_si256(_mm256_sllv_epi32(load_i8(a, aC, i), _mm256_and_si256(load_i8(b, bC, i), vMask31_8)), load_i8(c, cC, i)));
                if (vecEnd < laneCount) store_i4(dst, vecEnd, _mm_or_si128(_mm_sllv_epi32(load_i4(a, aC, vecEnd), _mm_and_si128(load_i4(b, bC, vecEnd), vMask31_4)), load_i4(c, cC, vecEnd)));
                break;
            }
            case OP_NEG_CMPLT: {
                const int32_t* a = ptr(ins[3]); const bool aC = isConst(ins[3]);
                const int32_t* b = ptr(ins[4]); const bool bC = isConst(ins[4]);
                for (int32_t i = 0; i < vecEnd; i += 8) store_f8(dst, i, _mm256_cmp_ps(_mm256_sub_ps(vZero8, load_f8(a, aC, i)), load_f8(b, bC, i), _CMP_LT_OQ));
                if (vecEnd < laneCount) store_f4(dst, vecEnd, _mm_cmplt_ps(_mm_sub_ps(vZero4, load_f4(a, aC, vecEnd)), load_f4(b, bC, vecEnd)));
                break;
            }
            default:
                break;
        }
    }
}

} // namespace lumenfx::vm
