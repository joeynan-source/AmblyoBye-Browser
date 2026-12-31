#pragma once

// Minimal Khronos OpenXR 1.0 math struct definitions for host-side unit testing.
struct XrVector3f {
    float x;
    float y;
    float z;
};

struct XrQuaternionf {
    float x;
    float y;
    float z;
    float w;
};

struct XrPosef {
    XrQuaternionf orientation;
    XrVector3f position;
};

struct XrFovf {
    float angleLeft;
    float angleRight;
    float angleUp;
    float angleDown;
};
