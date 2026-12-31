#pragma once

#include <algorithm>
#include <cmath>
#include <cstring>
#include <openxr/openxr.h>

namespace xrmath {

constexpr float kEpsilon = 1e-6f;
constexpr float kMaxFovRad = 1.569f; // ~89.9 deg, safely below pi/2 to keep tan() finite
constexpr float kDefaultHalfFovRad = 0.78539816339f; // 45 deg fallback

struct Vec2 {
    float x = 0.0f;
    float y = 0.0f;
};

struct Vec3 {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};

struct Mat4 {
    float m[16]; // Column-major for OpenGL
};

inline bool IsFinite(float v) {
    return std::isfinite(v);
}

inline bool IsFinite(const Vec3& v) {
    return std::isfinite(v.x) && std::isfinite(v.y) && std::isfinite(v.z);
}

inline bool IsFinite(const XrQuaternionf& q) {
    return std::isfinite(q.x) && std::isfinite(q.y) && std::isfinite(q.z) && std::isfinite(q.w);
}

inline bool IsFinite(const Mat4& mat) {
    for (float v : mat.m) {
        if (!std::isfinite(v)) return false;
    }
    return true;
}

inline Vec3 operator+(const Vec3& a, const Vec3& b) { return {a.x + b.x, a.y + b.y, a.z + b.z}; }
inline Vec3 operator-(const Vec3& a, const Vec3& b) { return {a.x - b.x, a.y - b.y, a.z - b.z}; }
inline Vec3 operator*(const Vec3& a, float s) { return {a.x * s, a.y * s, a.z * s}; }

inline float Dot(const Vec3& a, const Vec3& b) {
    return a.x * b.x + a.y * b.y + a.z * b.z;
}

inline Vec3 Cross(const Vec3& a, const Vec3& b) {
    return {
        a.y * b.z - a.z * b.y,
        a.z * b.x - a.x * b.z,
        a.x * b.y - a.y * b.x
    };
}

inline Vec3 Normalize(const Vec3& v) {
    if (!IsFinite(v)) return {0.0f, 0.0f, -1.0f};
    const float maxAbs = std::max({std::fabs(v.x), std::fabs(v.y), std::fabs(v.z)});
    if (maxAbs < kEpsilon) return {0.0f, 0.0f, -1.0f};
    // Scale by maxAbs before squaring to prevent overflow/underflow on extreme magnitudes.
    const float invMax = 1.0f / maxAbs;
    const float sx = v.x * invMax;
    const float sy = v.y * invMax;
    const float sz = v.z * invMax;
    const float len = std::sqrt(sx * sx + sy * sy + sz * sz);
    if (!std::isfinite(len) || len < kEpsilon) return {0.0f, 0.0f, -1.0f};
    const float invLen = 1.0f / len;
    return {sx * invLen, sy * invLen, sz * invLen};
}

inline XrQuaternionf NormalizeQuat(const XrQuaternionf& q) {
    if (!IsFinite(q)) return {0.0f, 0.0f, 0.0f, 1.0f};
    const float maxAbs = std::max({std::fabs(q.x), std::fabs(q.y), std::fabs(q.z), std::fabs(q.w)});
    if (maxAbs < kEpsilon) return {0.0f, 0.0f, 0.0f, 1.0f};
    const float invMax = 1.0f / maxAbs;
    const float sx = q.x * invMax;
    const float sy = q.y * invMax;
    const float sz = q.z * invMax;
    const float sw = q.w * invMax;
    const float len = std::sqrt(sx * sx + sy * sy + sz * sz + sw * sw);
    if (!std::isfinite(len) || len < kEpsilon) return {0.0f, 0.0f, 0.0f, 1.0f};
    const float invLen = 1.0f / len;
    return {sx * invLen, sy * invLen, sz * invLen, sw * invLen};
}

inline Vec3 RotateByQuat(const XrQuaternionf& q, const Vec3& v) {
    if (!IsFinite(v)) return {0.0f, 0.0f, 0.0f};
    const XrQuaternionf uq = NormalizeQuat(q);
    const Vec3 qv{uq.x, uq.y, uq.z};
    const Vec3 t = Cross(qv, v) * 2.0f;
    return v + t * uq.w + Cross(qv, t);
}

inline Mat4 Identity() {
    Mat4 r{};
    r.m[0] = r.m[5] = r.m[10] = r.m[15] = 1.0f;
    return r;
}

inline Mat4 Multiply(const Mat4& a, const Mat4& b) {
    Mat4 r{};
    for (int col = 0; col < 4; ++col) {
        for (int row = 0; row < 4; ++row) {
            r.m[col * 4 + row] =
                a.m[0 * 4 + row] * b.m[col * 4 + 0] +
                a.m[1 * 4 + row] * b.m[col * 4 + 1] +
                a.m[2 * 4 + row] * b.m[col * 4 + 2] +
                a.m[3 * 4 + row] * b.m[col * 4 + 3];
        }
    }
    return r;
}

inline Mat4 CreateProjectionFov(const XrFovf& fov, float nearZ, float farZ) {
    auto clampAngle = [](float a, float fallback) {
        if (!std::isfinite(a)) return fallback;
        return std::clamp(a, -kMaxFovRad, kMaxFovRad);
    };

    float angleLeft = clampAngle(fov.angleLeft, -kDefaultHalfFovRad);
    float angleRight = clampAngle(fov.angleRight, kDefaultHalfFovRad);
    float angleDown = clampAngle(fov.angleDown, -kDefaultHalfFovRad);
    float angleUp = clampAngle(fov.angleUp, kDefaultHalfFovRad);

    float tanLeft = std::tan(angleLeft);
    float tanRight = std::tan(angleRight);
    float tanDown = std::tan(angleDown);
    float tanUp = std::tan(angleUp);

    float tanWidth = tanRight - tanLeft;
    float tanHeight = tanUp - tanDown;
    if (!std::isfinite(tanWidth) || tanWidth < kEpsilon) {
        tanLeft = -1.0f;
        tanRight = 1.0f;
        tanWidth = 2.0f;
    }
    if (!std::isfinite(tanHeight) || tanHeight < kEpsilon) {
        tanDown = -1.0f;
        tanUp = 1.0f;
        tanHeight = 2.0f;
    }

    if (!std::isfinite(nearZ) || nearZ < 1e-4f) nearZ = 0.05f;
    if (!std::isfinite(farZ) || farZ <= nearZ + 1e-3f) farZ = nearZ + 100.0f;

    const float depthRange = farZ - nearZ;
    Mat4 r{};
    r.m[0] = 2.0f / tanWidth;
    r.m[5] = 2.0f / tanHeight;
    r.m[8] = (tanRight + tanLeft) / tanWidth;
    r.m[9] = (tanUp + tanDown) / tanHeight;
    r.m[10] = -(farZ + nearZ) / depthRange;
    r.m[11] = -1.0f;
    r.m[14] = -(2.0f * farZ * nearZ) / depthRange;
    return r;
}

inline Mat4 FromPose(const XrPosef& pose) {
    const XrQuaternionf q = NormalizeQuat(pose.orientation);
    const float x = q.x;
    const float y = q.y;
    const float z = q.z;
    const float w = q.w;

    const float x2 = x + x, y2 = y + y, z2 = z + z;
    const float xx = x * x2, xy = x * y2, xz = x * z2;
    const float yy = y * y2, yz = y * z2, zz = z * z2;
    const float wx = w * x2, wy = w * y2, wz = w * z2;

    Mat4 r{};
    r.m[0] = 1.0f - (yy + zz);
    r.m[1] = xy + wz;
    r.m[2] = xz - wy;
    r.m[3] = 0.0f;

    r.m[4] = xy - wz;
    r.m[5] = 1.0f - (xx + zz);
    r.m[6] = yz + wx;
    r.m[7] = 0.0f;

    r.m[8] = xz + wy;
    r.m[9] = yz - wx;
    r.m[10] = 1.0f - (xx + yy);
    r.m[11] = 0.0f;

    r.m[12] = std::isfinite(pose.position.x) ? pose.position.x : 0.0f;
    r.m[13] = std::isfinite(pose.position.y) ? pose.position.y : 0.0f;
    r.m[14] = std::isfinite(pose.position.z) ? pose.position.z : 0.0f;
    r.m[15] = 1.0f;
    return r;
}

inline Mat4 InvertRigid(const Mat4& m) {
    if (!IsFinite(m)) return Identity();

    Mat4 r{};
    r.m[0] = m.m[0]; r.m[1] = m.m[4]; r.m[2] = m.m[8];  r.m[3] = 0.0f;
    r.m[4] = m.m[1]; r.m[5] = m.m[5]; r.m[6] = m.m[9];  r.m[7] = 0.0f;
    r.m[8] = m.m[2]; r.m[9] = m.m[6]; r.m[10] = m.m[10]; r.m[11] = 0.0f;

    const float tx = m.m[12], ty = m.m[13], tz = m.m[14];
    r.m[12] = -(r.m[0] * tx + r.m[4] * ty + r.m[8] * tz);
    r.m[13] = -(r.m[1] * tx + r.m[5] * ty + r.m[9] * tz);
    r.m[14] = -(r.m[2] * tx + r.m[6] * ty + r.m[10] * tz);
    r.m[15] = 1.0f;
    return r;
}

inline Mat4 CreateQuadModel(const Vec3& center, const Vec3& right, const Vec3& up, float width, float height) {
    const Vec3 safeCenter = IsFinite(center) ? center : Vec3{0.0f, 0.0f, 0.0f};
    const float safeW = (std::isfinite(width) && width > kEpsilon) ? width : 1.0f;
    const float safeH = (std::isfinite(height) && height > kEpsilon) ? height : 1.0f;

    const Vec3 rDir = Normalize(right);
    Vec3 rawCross = Cross(rDir, Normalize(up));
    Vec3 nDir;
    Vec3 uDir;
    if (!IsFinite(rawCross) || Dot(rawCross, rawCross) < 1e-10f) {
        // Construct an orthonormal fallback basis when right and up are collinear.
        const Vec3 ref = (std::fabs(rDir.y) < 0.9f) ? Vec3{0.0f, 1.0f, 0.0f} : Vec3{1.0f, 0.0f, 0.0f};
        nDir = Normalize(Cross(rDir, ref));
        uDir = Normalize(Cross(nDir, rDir));
    } else {
        nDir = Normalize(rawCross);
        uDir = Normalize(Cross(nDir, rDir));
    }

    const Vec3 r = rDir * (safeW * 0.5f);
    const Vec3 u = uDir * (safeH * 0.5f);

    Mat4 mat{};
    mat.m[0] = r.x; mat.m[1] = r.y; mat.m[2] = r.z; mat.m[3] = 0.0f;
    mat.m[4] = u.x; mat.m[5] = u.y; mat.m[6] = u.z; mat.m[7] = 0.0f;
    mat.m[8] = nDir.x; mat.m[9] = nDir.y; mat.m[10] = nDir.z; mat.m[11] = 0.0f;
    mat.m[12] = safeCenter.x; mat.m[13] = safeCenter.y; mat.m[14] = safeCenter.z; mat.m[15] = 1.0f;
    return mat;
}

struct QuadHit {
    bool hit = false;
    float t = 0.0f;
    float normX = 0.0f; // 0 (left) .. 1 (right)
    float normY = 0.0f; // 0 (top) .. 1 (bottom) for Android touch coordinates
    Vec3 hitPoint{0.0f, 0.0f, 0.0f};
};

inline QuadHit RayIntersectQuad(
    const Vec3& rayOrigin,
    const Vec3& rayDir,
    const Vec3& quadCenter,
    const Vec3& quadRight,
    const Vec3& quadUp,
    float width,
    float height
) {
    QuadHit res;
    if (!IsFinite(rayOrigin) || !IsFinite(rayDir) || !IsFinite(quadCenter) ||
        !IsFinite(quadRight) || !IsFinite(quadUp) ||
        !std::isfinite(width) || !std::isfinite(height) ||
        width <= 1e-5f || height <= 1e-5f) {
        return res;
    }

    const float rayLenSq = Dot(rayDir, rayDir);
    if (!std::isfinite(rayLenSq) || rayLenSq < 1e-12f) return res;
    const Vec3 dirNorm = Normalize(rayDir);

    const float rLenSq = Dot(quadRight, quadRight);
    const float uLenSq = Dot(quadUp, quadUp);
    if (!std::isfinite(rLenSq) || !std::isfinite(uLenSq) || rLenSq < 1e-12f || uLenSq < 1e-12f) {
        return res;
    }
    const Vec3 rNorm = Normalize(quadRight);
    const Vec3 uNormRaw = Normalize(quadUp);
    const Vec3 crossRU = Cross(rNorm, uNormRaw);
    const float crossLenSq = Dot(crossRU, crossRU);
    if (!std::isfinite(crossLenSq) || crossLenSq < 1e-10f) {
        return res;
    }
    const Vec3 normal = Normalize(crossRU);
    const Vec3 uNorm = Normalize(Cross(normal, rNorm));

    const float denom = Dot(dirNorm, normal);
    if (!std::isfinite(denom) || std::fabs(denom) < 1e-5f) return res;

    const float t = Dot(quadCenter - rayOrigin, normal) / denom;
    if (!std::isfinite(t) || t <= 0.05f || t > 15.0f) return res;

    const Vec3 p = rayOrigin + dirNorm * t;
    const Vec3 d = p - quadCenter;
    const float localX = Dot(d, rNorm);
    const float localY = Dot(d, uNorm);

    const float halfW = width * 0.5f;
    const float halfH = height * 0.5f;
    if (localX >= -halfW && localX <= halfW && localY >= -halfH && localY <= halfH) {
        res.hit = true;
        res.t = t;
        res.normX = std::clamp((localX + halfW) / width, 0.0f, 1.0f);
        res.normY = std::clamp(1.0f - (localY + halfH) / height, 0.0f, 1.0f);
        res.hitPoint = p;
    }
    return res;
}

} // namespace xrmath
