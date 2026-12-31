#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <limits>
#include <string>
#include <vector>

#include "xr_math.h"
#include "dichoptic_shader.h"

namespace {

int gPassed = 0;
int gFailed = 0;

void Check(bool cond, const char* name, const char* detail = "") {
    if (cond) {
        ++gPassed;
    } else {
        ++gFailed;
        std::printf("[FAIL] %s %s\n", name, detail);
    }
}

bool Approx(float a, float b, float eps = 1e-4f) {
    return std::isfinite(a) && std::isfinite(b) && std::fabs(a - b) <= eps;
}

template <typename MatT>
bool AllFiniteMat(const MatT& mat) {
    for (float v : mat.m) {
        if (!std::isfinite(v)) return false;
    }
    return true;
}

template <typename VecT>
bool AllFiniteVec(const VecT& v) {
    return std::isfinite(v.x) && std::isfinite(v.y) && std::isfinite(v.z);
}

bool HasBalancedDelimiters(const std::string& src) {
    int braces = 0;
    int parens = 0;
    for (char c : src) {
        if (c == '{') ++braces;
        else if (c == '}') --braces;
        else if (c == '(') ++parens;
        else if (c == ')') --parens;
        if (braces < 0 || parens < 0) return false;
    }
    return braces == 0 && parens == 0;
}

void TestNormalize() {
    const float kNaN = std::numeric_limits<float>::quiet_NaN();
    const float kInf = std::numeric_limits<float>::infinity();

    {
        auto r = xrmath::Normalize({3.0f, 4.0f, 0.0f});
        Check(Approx(r.x, 0.6f) && Approx(r.y, 0.8f) && Approx(r.z, 0.0f),
              "Normalize(3,4,0) exact");
    }

    {
        auto r = xrmath::Normalize({0.0f, 0.0f, 0.0f});
        Check(Approx(r.x, 0.0f) && Approx(r.y, 0.0f) && Approx(r.z, -1.0f),
              "Normalize(0,0,0) fallback");
    }

    {
        auto r = xrmath::Normalize({kNaN, 1.0f, 0.0f});
        Check(AllFiniteVec(r) && Approx(r.z, -1.0f),
              "Normalize(NaN) returns finite fallback");
    }

    {
        auto r = xrmath::Normalize({1e25f, 0.0f, 0.0f});
        Check(AllFiniteVec(r) && Approx(r.x, 1.0f) && Approx(r.y, 0.0f),
              "Normalize(1e25,0,0) avoids overflow and returns (1,0,0)");
    }

    {
        auto r = xrmath::Normalize({kInf, 0.0f, 0.0f});
        Check(AllFiniteVec(r), "Normalize(Inf) returns finite fallback");
    }
}

void TestQuaternion() {
    const float kNaN = std::numeric_limits<float>::quiet_NaN();

    {
        XrQuaternionf unnormQ{0.0f, 1.0f, 0.0f, 1.0f};
        auto rot = xrmath::RotateByQuat(unnormQ, {0.0f, 0.0f, -1.0f});
        float len = std::sqrt(xrmath::Dot(rot, rot));
        Check(Approx(len, 1.0f) && Approx(rot.x, -1.0f) && Approx(rot.z, 0.0f),
              "RotateByQuat(unnormalized) preserves unit length & direction");
    }

    {
        XrQuaternionf zeroQ{0.0f, 0.0f, 0.0f, 0.0f};
        auto uq = xrmath::NormalizeQuat(zeroQ);
        Check(Approx(uq.w, 1.0f) && Approx(uq.x, 0.0f) && Approx(uq.y, 0.0f) && Approx(uq.z, 0.0f),
              "NormalizeQuat(0,0,0,0) returns identity");
        auto rot = xrmath::RotateByQuat(zeroQ, {1.0f, 2.0f, 3.0f});
        Check(Approx(rot.x, 1.0f) && Approx(rot.y, 2.0f) && Approx(rot.z, 3.0f),
              "RotateByQuat(zeroQ) acts as identity");
    }

    {
        XrPosef badPose{{kNaN, 0.0f, 0.0f, 1.0f}, {1.0f, kNaN, -2.0f}};
        auto m = xrmath::FromPose(badPose);
        Check(AllFiniteMat(m) && Approx(m.m[0], 1.0f) && Approx(m.m[12], 1.0f) && Approx(m.m[13], 0.0f),
              "FromPose(NaN) produces finite rigid matrix");
    }

    {
        XrPosef pose{{0.0f, 1.0f, 0.0f, 1.0f}, {1.5f, 2.0f, -3.0f}};
        auto m = xrmath::FromPose(pose);
        auto prod = xrmath::Multiply(xrmath::InvertRigid(m), m);
        Check(Approx(prod.m[0], 1.0f) && Approx(prod.m[5], 1.0f) &&
              Approx(prod.m[10], 1.0f) && Approx(prod.m[12], 0.0f) &&
              Approx(prod.m[13], 0.0f) && Approx(prod.m[14], 0.0f),
              "InvertRigid(FromPose(unnorm)) exact identity round-trip");
    }
}

void TestProjection() {
    const float kNaN = std::numeric_limits<float>::quiet_NaN();

    {
        XrFovf fov{-0.8f, 0.8f, 0.7f, -0.7f};
        auto p = xrmath::CreateProjectionFov(fov, 0.05f, 100.0f);
        Check(AllFiniteMat(p) && p.m[0] > 0.0f && p.m[5] > 0.0f && Approx(p.m[11], -1.0f),
              "CreateProjectionFov valid symmetric FOV");
    }

    {
        XrFovf degFov{0.5f, 0.5f, 0.5f, -0.5f};
        auto p = xrmath::CreateProjectionFov(degFov, 0.05f, 100.0f);
        Check(AllFiniteMat(p) && p.m[0] > 0.0f,
              "CreateProjectionFov(left==right) returns finite projection");
    }

    {
        XrFovf fov{-0.8f, 0.8f, 0.7f, -0.7f};
        auto p = xrmath::CreateProjectionFov(fov, 1.0f, 1.0f);
        Check(AllFiniteMat(p), "CreateProjectionFov(near==far) returns finite projection");
    }

    {
        XrFovf nanFov{kNaN, 0.8f, 0.7f, -0.7f};
        auto p = xrmath::CreateProjectionFov(nanFov, -1.0f, 0.0f);
        Check(AllFiniteMat(p) && p.m[0] > 0.0f && p.m[5] > 0.0f,
              "CreateProjectionFov(NaN, negative near) returns finite projection");
    }
}

void TestRayIntersectQuad() {
    const float kNaN = std::numeric_limits<float>::quiet_NaN();

    {
        auto hit = xrmath::RayIntersectQuad(
            {0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, -1.0f},
            {0.0f, 0.0f, -2.0f}, {1.0f, 0.0f, 0.0f}, {0.0f, 1.0f, 0.0f},
            2.0f, 1.0f);
        Check(hit.hit && Approx(hit.t, 2.0f) && Approx(hit.normX, 0.5f) && Approx(hit.normY, 0.5f),
              "RayIntersectQuad center hit");
    }

    {
        auto hit = xrmath::RayIntersectQuad(
            {-1.0f, 0.5f, 0.0f}, {0.0f, 0.0f, -1.0f},
            {0.0f, 0.0f, -2.0f}, {1.0f, 0.0f, 0.0f}, {0.0f, 1.0f, 0.0f},
            2.0f, 1.0f);
        Check(hit.hit && Approx(hit.normX, 0.0f) && Approx(hit.normY, 0.0f),
              "RayIntersectQuad top-left corner -> (0,0)");
    }

    {
        auto hit = xrmath::RayIntersectQuad(
            {0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, -1.0f},
            {0.0f, 0.0f, -2.0f}, {1.0f, 0.0f, 0.0f}, {0.0f, 1.0f, 0.0f},
            0.0f, 1.0f);
        Check(!hit.hit, "RayIntersectQuad(width=0) rejects degenerate quad");
    }

    {
        auto hit = xrmath::RayIntersectQuad(
            {0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, -1.0f},
            {0.0f, 0.0f, -2.0f}, {1.0f, 0.0f, 0.0f}, {1.0f, 0.0f, 0.0f},
            2.0f, 1.0f);
        Check(!hit.hit, "RayIntersectQuad(collinear axes) rejects degenerate quad");
    }

    {
        auto hit = xrmath::RayIntersectQuad(
            {0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, -10.0f},
            {0.0f, 0.0f, -20.0f}, {1.0f, 0.0f, 0.0f}, {0.0f, 1.0f, 0.0f},
            2.0f, 1.0f);
        Check(!hit.hit, "RayIntersectQuad normalizes rayDir and enforces 15m cap");
    }

    {
        auto hit = xrmath::RayIntersectQuad(
            {kNaN, 0.0f, 0.0f}, {0.0f, 0.0f, -1.0f},
            {0.0f, 0.0f, -2.0f}, {1.0f, 0.0f, 0.0f}, {0.0f, 1.0f, 0.0f},
            2.0f, 1.0f);
        Check(!hit.hit, "RayIntersectQuad(NaN) safely returns miss");
    }

    {
        auto m = xrmath::CreateQuadModel({0.0f, 1.0f, -2.0f}, {1.0f, 0.0f, 0.0f}, {1.0f, 0.0f, 0.0f}, 2.0f, 1.0f);
        Check(AllFiniteMat(m), "CreateQuadModel(collinear) returns finite matrix");
        xrmath::Vec3 col0{m.m[0], m.m[1], m.m[2]};
        xrmath::Vec3 col1{m.m[4], m.m[5], m.m[6]};
        xrmath::Vec3 col2{m.m[8], m.m[9], m.m[10]};
        Check(Approx(xrmath::Dot(col0, col1), 0.0f) &&
              Approx(xrmath::Dot(col0, col2), 0.0f) &&
              Approx(xrmath::Dot(col1, col2), 0.0f),
              "CreateQuadModel(collinear) produces orthogonal basis");
    }
}

void TestShaderInvariants() {
    struct ShaderSpec {
        const char* name;
        const char* src;
        bool requiresExternalExt;
    };

    const ShaderSpec specs[] = {
        {"kQuadVertexShader", kQuadVertexShader, false},
        {"kDichopticFragmentShader", kDichopticFragmentShader, true},
        {"kControlPanelFragmentShader", kControlPanelFragmentShader, true},
        {"kSolidVertexShader", kSolidVertexShader, false},
        {"kSolidFragmentShader", kSolidFragmentShader, false},
    };

    for (const auto& s : specs) {
        std::string src(s.src);
        Check(src.rfind("#version 300 es", 0) == 0, s.name, "must start with #version 300 es");
        Check(src.find("precision highp float;") != std::string::npos, s.name, "must declare precision highp float");
        Check(src.find("void main()") != std::string::npos, s.name, "must define void main()");
        Check(HasBalancedDelimiters(src), s.name, "must have balanced braces and parens");
        if (s.requiresExternalExt) {
            Check(src.find("#extension GL_OES_EGL_image_external_essl3 : require") != std::string::npos,
                  s.name, "must require external ESSL3 extension");
        }
    }

    std::string dichoptic(kDichopticFragmentShader);
    const char* expectedUniforms[] = {
        "uTex", "uEyeIndex", "uTherapyEnabled", "uEyeBias",
        "uBlobScale", "uBlobGray", "uBlobOffset", "uBlobSoftness", "uCursorUv"
    };
    for (const char* u : expectedUniforms) {
        Check(dichoptic.find(u) != std::string::npos, "Dichoptic shader uniform present", u);
    }
    Check(dichoptic.find("clamp(uEyeBias, 0.0, 1.0)") != std::string::npos,
          "Dichoptic shader clamps uEyeBias");
    Check(dichoptic.find("clamp(uBlobGray, 0.0, 1.0)") != std::string::npos,
          "Dichoptic shader clamps uBlobGray");
    Check(dichoptic.find("clamp(uBlobSoftness, 0.001, 0.5)") != std::string::npos,
          "Dichoptic shader clamps uBlobSoftness");
    Check(dichoptic.find("gLen > 1e-5") != std::string::npos,
          "Dichoptic shader guards gradDir normalize");
    Check(dichoptic.find("uCursorUv.x <= 1.0") != std::string::npos,
          "Dichoptic shader bounds uCursorUv to [0,1]");

    std::string control(kControlPanelFragmentShader);
    Check(control.find("uCursorUv.x <= 1.0") != std::string::npos,
          "Control panel shader bounds uCursorUv to [0,1]");
}

} // namespace

int main() {
    TestNormalize();
    TestQuaternion();
    TestProjection();
    TestRayIntersectQuad();
    TestShaderInvariants();

    std::printf("AmblyoBye C++17 regression suite: %d passed, %d failed\n", gPassed, gFailed);
    return gFailed == 0 ? EXIT_SUCCESS : EXIT_FAILURE;
}
