#pragma once

#include <cmath>
#include <cstring>
#include <openxr/openxr.h>

namespace xrmath {

struct Vec2 {
    float x, y;
};

struct Vec3 {
    float x, y, z;
};

struct Mat4 {
    float m[16]; // Column-major for OpenGL
};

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
    float len = std::sqrt(Dot(v, v));
    if (len < 1e-6f) return {0.0f, 0.0f, -1.0f};
    return {v.x / len, v.y / len, v.z / len};
}

inline Vec3 RotateByQuat(const XrQuaternionf& q, const Vec3& v) {
    Vec3 qv{q.x, q.y, q.z};
    Vec3 t = Cross(qv, v) * 2.0f;
    return v + t * q.w + Cross(qv, t);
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
    float tanLeft = std::tan(fov.angleLeft);
    float tanRight = std::tan(fov.angleRight);
    float tanDown = std::tan(fov.angleDown);
    float tanUp = std::tan(fov.angleUp);

    float tanWidth = tanRight - tanLeft;
    float tanHeight = tanUp - tanDown;

    Mat4 r{};
    r.m[0] = 2.0f / tanWidth;
    r.m[5] = 2.0f / tanHeight;
    r.m[8] = (tanRight + tanLeft) / tanWidth;
    r.m[9] = (tanUp + tanDown) / tanHeight;
    r.m[10] = -(farZ + nearZ) / (farZ - nearZ);
    r.m[11] = -1.0f;
    r.m[14] = -(2.0f * farZ * nearZ) / (farZ - nearZ);
    return r;
}

inline Mat4 FromPose(const XrPosef& pose) {
    const float x = pose.orientation.x;
    const float y = pose.orientation.y;
    const float z = pose.orientation.z;
    const float w = pose.orientation.w;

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

    r.m[12] = pose.position.x;
    r.m[13] = pose.position.y;
    r.m[14] = pose.position.z;
    r.m[15] = 1.0f;
    return r;
}

inline Mat4 InvertRigid(const Mat4& m) {
    Mat4 r{};
    // Transpose 3x3 rotation
    r.m[0] = m.m[0]; r.m[1] = m.m[4]; r.m[2] = m.m[8];  r.m[3] = 0.0f;
    r.m[4] = m.m[1]; r.m[5] = m.m[5]; r.m[6] = m.m[9];  r.m[7] = 0.0f;
    r.m[8] = m.m[2]; r.m[9] = m.m[6]; r.m[10] = m.m[10]; r.m[11] = 0.0f;

    float tx = m.m[12], ty = m.m[13], tz = m.m[14];
    r.m[12] = -(r.m[0] * tx + r.m[4] * ty + r.m[8] * tz);
    r.m[13] = -(r.m[1] * tx + r.m[5] * ty + r.m[9] * tz);
    r.m[14] = -(r.m[2] * tx + r.m[6] * ty + r.m[10] * tz);
    r.m[15] = 1.0f;
    return r;
}

inline Mat4 CreateQuadModel(const Vec3& center, const Vec3& right, const Vec3& up, float width, float height) {
    Vec3 r = Normalize(right) * (width * 0.5f);
    Vec3 u = Normalize(up) * (height * 0.5f);
    Vec3 n = Normalize(Cross(right, up));

    Mat4 mat{};
    mat.m[0] = r.x; mat.m[1] = r.y; mat.m[2] = r.z; mat.m[3] = 0.0f;
    mat.m[4] = u.x; mat.m[5] = u.y; mat.m[6] = u.z; mat.m[7] = 0.0f;
    mat.m[8] = n.x; mat.m[9] = n.y; mat.m[10] = n.z; mat.m[11] = 0.0f;
    mat.m[12] = center.x; mat.m[13] = center.y; mat.m[14] = center.z; mat.m[15] = 1.0f;
    return mat;
}

struct QuadHit {
    bool hit = false;
    float t = 0.0f;
    float normX = 0.0f; // 0 (left) .. 1 (right)
    float normY = 0.0f; // 0 (top) .. 1 (bottom) for Android touch coordinates
    Vec3 hitPoint{0, 0, 0};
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
    Vec3 rNorm = Normalize(quadRight);
    Vec3 uNorm = Normalize(quadUp);
    Vec3 normal = Normalize(Cross(rNorm, uNorm));

    float denom = Dot(rayDir, normal);
    if (std::fabs(denom) < 1e-5f) return res;

    float t = Dot(quadCenter - rayOrigin, normal) / denom;
    if (t <= 0.05f || t > 15.0f) return res;

    Vec3 p = rayOrigin + rayDir * t;
    Vec3 d = p - quadCenter;
    float localX = Dot(d, rNorm);
    float localY = Dot(d, uNorm);

    float halfW = width * 0.5f;
    float halfH = height * 0.5f;
    if (localX >= -halfW && localX <= halfW && localY >= -halfH && localY <= halfH) {
        res.hit = true;
        res.t = t;
        res.normX = (localX + halfW) / width;
        res.normY = 1.0f - (localY + halfH) / height; // Android top-left origin
        res.hitPoint = p;
    }
    return res;
}

} // namespace xrmath
