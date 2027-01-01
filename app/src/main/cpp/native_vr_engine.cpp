#include <jni.h>
#include <android/log.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>

#define XR_USE_PLATFORM_ANDROID
#define XR_USE_GRAPHICS_API_OPENGL_ES
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstring>
#include <mutex>
#include <random>
#include <thread>
#include <vector>

#include "xr_math.h"
#include "dichoptic_shader.h"

#define LOG_TAG "AmblyoByeVR"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct TherapyState {
    bool enabled = true;
    float eyeBias = 0.50f;
    float blobScale = 2.0f;
    float blobGray = 70.0f / 255.0f;
    float blobTimerSec = 5.0f;
    float blobSoftness = 0.03f;
    float screenWidthMeters = 2.6f;
    float sharpenStrength = 0.40f;
};

struct SwapchainInfo {
    XrSwapchain handle = XR_NULL_HANDLE;
    int32_t width = 0;
    int32_t height = 0;
    std::vector<XrSwapchainImageOpenGLESKHR> images;
    GLuint fbo = 0;
    GLuint depthRbo = 0;
};

struct HandPointerState {
    bool triggerDown = false;
    int activeTarget = -1; // 0 = browser, 1 = control
    float lastNormX = 0.5f;
    float lastNormY = 0.5f;
    int lastHoverTarget = -1;
    float lastHoverX = -1.0f;
    float lastHoverY = -1.0f;
    bool prevTogglePressed = false;
    bool prevRecenterPressed = false;
};

struct DichopticUniforms {
    GLint mvp = -1;
    GLint texMatrix = -1;
    GLint tex = -1;
    GLint eyeIndex = -1;
    GLint therapyEnabled = -1;
    GLint eyeBias = -1;
    GLint blobScale = -1;
    GLint blobGray = -1;
    GLint blobOffset = -1;
    GLint blobSoftness = -1;
    GLint cursorUv = -1;
    GLint outputSrgb = -1;
    GLint sharpenStrength = -1;
};

struct ControlUniforms {
    GLint mvp = -1;
    GLint texMatrix = -1;
    GLint tex = -1;
    GLint cursorUv = -1;
    GLint outputSrgb = -1;
};

struct SolidUniforms {
    GLint mvp = -1;
    GLint color = -1;
};

inline float SanitizeFloat(float v, float minVal, float maxVal, float fallback) {
    if (!std::isfinite(v)) return fallback;
    return std::clamp(v, minVal, maxVal);
}

inline void CopyBounded(char* dst, size_t dstSize, const char* src) {
    if (!dst || dstSize == 0) return;
    if (!src) {
        dst[0] = '\0';
        return;
    }
    std::strncpy(dst, src, dstSize - 1);
    dst[dstSize - 1] = '\0';
}

inline void SetDefaultFlipMatrix(float m[16]) {
    std::memset(m, 0, sizeof(float) * 16);
    m[0] = 1.0f;
    m[5] = -1.0f;
    m[10] = 1.0f;
    m[13] = 1.0f;
    m[15] = 1.0f;
}

inline void ClearJniException(JNIEnv* env) {
    if (env && env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

class AmblyoByeVrEngine {
public:
    std::mutex lifecycleMutex;

    JavaVM* vm = nullptr;
    jobject activityGlobalRef = nullptr;
    jmethodID midOnTexturesCreated = nullptr;
    jmethodID midUpdateSurfaceTextures = nullptr;
    jmethodID midOnPointerEvent = nullptr;
    jmethodID midOnScrollEvent = nullptr;
    jmethodID midOnControlPanelToggled = nullptr;
    jmethodID midOnSessionEnded = nullptr;

    std::atomic<bool> running{false};
    std::atomic<bool> stopRequested{false};
    std::atomic<bool> paused{false};
    std::atomic<bool> exitRequestedByRuntime{false};
    std::atomic<bool> controlPanelVisible{true};
    std::atomic<bool> recenterRequested{true};
    std::thread renderThread;
    std::mutex exitMutex;
    std::condition_variable exitCv;
    bool threadExited = true;

    std::mutex therapyMutex;
    TherapyState therapy;

    std::mutex sessionMutex;

    std::mutex texMatrixMutex;
    float browserTexMatrix[16];
    float controlTexMatrix[16];

    // EGL
    EGLDisplay eglDisplay = EGL_NO_DISPLAY;
    EGLConfig eglConfig = nullptr;
    EGLContext eglContext = EGL_NO_CONTEXT;
    EGLSurface eglSurface = EGL_NO_SURFACE;

    // OpenXR
    XrInstance xrInstance = XR_NULL_HANDLE;
    XrSystemId xrSystemId = XR_NULL_SYSTEM_ID;
    XrSession xrSession = XR_NULL_HANDLE;
    XrSpace appSpace = XR_NULL_HANDLE;
    XrSpace viewSpace = XR_NULL_HANDLE;
    XrSessionState sessionState = XR_SESSION_STATE_UNKNOWN;
    std::atomic<bool> sessionRunning{false};
    bool isSrgbSwapchain = false;

    std::vector<XrViewConfigurationView> viewConfigViews;
    std::vector<SwapchainInfo> swapchains;

    // Input Actions
    XrActionSet actionSet = XR_NULL_HANDLE;
    XrPath handPaths[2]{};
    XrAction aimPoseAction = XR_NULL_HANDLE;
    XrAction triggerAction = XR_NULL_HANDLE;
    XrAction thumbstickAction = XR_NULL_HANDLE;
    XrAction thumbstickClickAction = XR_NULL_HANDLE;
    XrAction bClickAction = XR_NULL_HANDLE;
    XrAction yClickAction = XR_NULL_HANDLE;
    XrAction aClickAction = XR_NULL_HANDLE;
    XrSpace aimSpaces[2]{XR_NULL_HANDLE, XR_NULL_HANDLE};
    HandPointerState handStates[2]{};

    // GL Resources
    GLuint browserTexId = 0;
    GLuint controlTexId = 0;
    GLuint dichopticProg = 0;
    GLuint controlProg = 0;
    GLuint solidProg = 0;
    DichopticUniforms uDichoptic{};
    ControlUniforms uControl{};
    SolidUniforms uSolid{};
    GLuint quadVao = 0, quadVbo = 0;
    GLuint lineVao = 0, lineVbo = 0;

    // Screen placement in LOCAL space
    xrmath::Vec3 screenAnchorPos{0.0f, 1.35f, -2.2f};
    xrmath::Vec3 screenForward{0.0f, 0.0f, -1.0f};
    xrmath::Vec3 screenRight{1.0f, 0.0f, 0.0f};
    bool hasInitialPlacement = false;

    // Blob animation timer
    float blobOffsetX = 12.34f;
    float blobOffsetY = -56.78f;
    std::chrono::steady_clock::time_point lastBlobShift = std::chrono::steady_clock::now();
    std::mt19937 rng{std::random_device{}()};

    // Active raycast visualization
    xrmath::Vec2 browserCursor{-1.0f, -1.0f};
    xrmath::Vec2 controlCursor{-1.0f, -1.0f};
    struct LaserVis {
        bool valid = false;
        xrmath::Vec3 start{0, 0, 0};
        xrmath::Vec3 end{0, 0, 0};
    } lasers[2];

    AmblyoByeVrEngine() {
        SetDefaultFlipMatrix(browserTexMatrix);
        SetDefaultFlipMatrix(controlTexMatrix);
    }

    void SetSurfaceTexMatrix(int target, const float* mat16) {
        std::lock_guard<std::mutex> lk(texMatrixMutex);
        if (target == 0) {
            std::memcpy(browserTexMatrix, mat16, sizeof(float) * 16);
        } else {
            std::memcpy(controlTexMatrix, mat16, sizeof(float) * 16);
        }
    }

    bool Start(JNIEnv* env, jobject activity) {
        std::lock_guard<std::mutex> lock(lifecycleMutex);
        if (!env || !activity) return false;
        if (running.load()) return true;
        if (renderThread.joinable()) {
            renderThread.join();
        }
        if (activityGlobalRef) {
            env->DeleteGlobalRef(activityGlobalRef);
            activityGlobalRef = nullptr;
        }
        if (env->GetJavaVM(&vm) != JNI_OK || !vm) {
            LOGE("GetJavaVM failed");
            return false;
        }
        activityGlobalRef = env->NewGlobalRef(activity);
        if (!activityGlobalRef) {
            LOGE("NewGlobalRef failed");
            return false;
        }
        jclass cls = env->GetObjectClass(activity);
        if (!cls) {
            ClearJniException(env);
            env->DeleteGlobalRef(activityGlobalRef);
            activityGlobalRef = nullptr;
            return false;
        }
        midOnTexturesCreated = env->GetMethodID(cls, "onNativeTexturesCreated", "(II)V");
        midUpdateSurfaceTextures = env->GetMethodID(cls, "updateSurfaceTextures", "()V");
        midOnPointerEvent = env->GetMethodID(cls, "onPointerEvent", "(IIFF)V");
        midOnScrollEvent = env->GetMethodID(cls, "onScrollEvent", "(IFF)V");
        midOnControlPanelToggled = env->GetMethodID(cls, "onControlPanelToggled", "(Z)V");
        midOnSessionEnded = env->GetMethodID(cls, "onNativeSessionEnded", "()V");
        env->DeleteLocalRef(cls);

        if (env->ExceptionCheck() ||
            !midOnTexturesCreated || !midUpdateSurfaceTextures ||
            !midOnPointerEvent || !midOnScrollEvent ||
            !midOnControlPanelToggled || !midOnSessionEnded) {
            ClearJniException(env);
            LOGE("Failed to resolve required MainActivity JNI callbacks");
            env->DeleteGlobalRef(activityGlobalRef);
            activityGlobalRef = nullptr;
            return false;
        }

        {
            std::lock_guard<std::mutex> lk(texMatrixMutex);
            SetDefaultFlipMatrix(browserTexMatrix);
            SetDefaultFlipMatrix(controlTexMatrix);
        }
        recenterRequested.store(true);
        stopRequested.store(false);
        exitRequestedByRuntime.store(false);
        hasInitialPlacement = false;
        handStates[0] = {};
        handStates[1] = {};

        {
            std::lock_guard<std::mutex> elk(exitMutex);
            threadExited = false;
        }
        running.store(true);
        renderThread = std::thread(&AmblyoByeVrEngine::ThreadMain, this);
        return true;
    }

    void Stop(JNIEnv* env) {
        std::thread threadToJoin;
        jobject refToDelete = nullptr;
        {
            std::lock_guard<std::mutex> lock(lifecycleMutex);
            stopRequested.store(true);
            running.store(false);
            {
                std::lock_guard<std::mutex> slk(sessionMutex);
                if (xrSession != XR_NULL_HANDLE && sessionRunning.load()) {
                    xrRequestExitSession(xrSession);
                }
            }
            if (renderThread.joinable()) {
                threadToJoin = std::move(renderThread);
            }
        }
        if (threadToJoin.joinable()) {
            bool exitedCleanly = false;
            {
                std::unique_lock<std::mutex> elk(exitMutex);
                exitedCleanly = exitCv.wait_for(
                    elk,
                    std::chrono::milliseconds(1500),
                    [this]() { return threadExited; }
                );
            }
            if (exitedCleanly) {
                threadToJoin.join();
            } else {
                LOGW("Render thread did not exit within 1500ms during Stop(); detaching to prevent UI ANR");
                threadToJoin.detach();
            }
        }
        {
            std::lock_guard<std::mutex> lock(lifecycleMutex);
            std::lock_guard<std::mutex> elk(exitMutex);
            if (!running.load() && threadExited && activityGlobalRef) {
                refToDelete = activityGlobalRef;
                activityGlobalRef = nullptr;
            }
        }
        if (refToDelete && env) {
            env->DeleteGlobalRef(refToDelete);
        }
    }

private:
    bool InitEGL() {
        eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL_NO_DISPLAY) return false;
        if (!eglInitialize(eglDisplay, nullptr, nullptr)) {
            eglDisplay = EGL_NO_DISPLAY;
            return false;
        }

        const EGLint configAttribs[] = {
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8,
            EGL_DEPTH_SIZE, 0,
            EGL_SAMPLES, 0,
            EGL_NONE
        };
        EGLint numConfigs = 0;
        if (!eglChooseConfig(eglDisplay, configAttribs, &eglConfig, 1, &numConfigs) || numConfigs < 1) {
            LOGE("eglChooseConfig failed");
            return false;
        }

        const EGLint ctxAttribs[] = {
            EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL_NONE
        };
        eglContext = eglCreateContext(eglDisplay, eglConfig, EGL_NO_CONTEXT, ctxAttribs);
        if (eglContext == EGL_NO_CONTEXT) {
            LOGE("eglCreateContext failed");
            return false;
        }

        const EGLint pbufAttribs[] = {
            EGL_WIDTH, 16,
            EGL_HEIGHT, 16,
            EGL_NONE
        };
        eglSurface = eglCreatePbufferSurface(eglDisplay, eglConfig, pbufAttribs);
        if (eglSurface == EGL_NO_SURFACE) return false;

        return eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext) == EGL_TRUE;
    }

    GLuint CompileShader(GLenum type, const char* src) {
        GLuint sh = glCreateShader(type);
        if (!sh) return 0;
        glShaderSource(sh, 1, &src, nullptr);
        glCompileShader(sh);
        GLint ok = 0;
        glGetShaderiv(sh, GL_COMPILE_STATUS, &ok);
        if (!ok) {
            char logBuf[1024];
            glGetShaderInfoLog(sh, sizeof(logBuf), nullptr, logBuf);
            LOGE("Shader compile error: %s", logBuf);
            glDeleteShader(sh);
            return 0;
        }
        return sh;
    }

    GLuint CreateProgram(const char* vsSrc, const char* fsSrc) {
        GLuint vs = CompileShader(GL_VERTEX_SHADER, vsSrc);
        GLuint fs = CompileShader(GL_FRAGMENT_SHADER, fsSrc);
        if (!vs || !fs) {
            if (vs) glDeleteShader(vs);
            if (fs) glDeleteShader(fs);
            return 0;
        }
        GLuint prog = glCreateProgram();
        if (!prog) {
            glDeleteShader(vs);
            glDeleteShader(fs);
            return 0;
        }
        glAttachShader(prog, vs);
        glAttachShader(prog, fs);
        glLinkProgram(prog);
        GLint ok = 0;
        glGetProgramiv(prog, GL_LINK_STATUS, &ok);
        glDetachShader(prog, vs);
        glDetachShader(prog, fs);
        glDeleteShader(vs);
        glDeleteShader(fs);
        if (!ok) {
            char logBuf[1024];
            glGetProgramInfoLog(prog, sizeof(logBuf), nullptr, logBuf);
            LOGE("Program link error: %s", logBuf);
            glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }

    GLuint CreateExternalTexture() {
        GLuint tex = 0;
        glGenTextures(1, &tex);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
        return tex;
    }

    bool InitGLResources(JNIEnv* env) {
        dichopticProg = CreateProgram(kQuadVertexShader, kDichopticFragmentShader);
        controlProg = CreateProgram(kQuadVertexShader, kControlPanelFragmentShader);
        solidProg = CreateProgram(kSolidVertexShader, kSolidFragmentShader);
        if (!dichopticProg || !controlProg || !solidProg) {
            LOGE("Failed to create GL shader programs");
            return false;
        }

        // Cache uniform locations once instead of querying every frame
        uDichoptic.mvp = glGetUniformLocation(dichopticProg, "uMvp");
        uDichoptic.texMatrix = glGetUniformLocation(dichopticProg, "uTexMatrix");
        uDichoptic.tex = glGetUniformLocation(dichopticProg, "uTex");
        uDichoptic.eyeIndex = glGetUniformLocation(dichopticProg, "uEyeIndex");
        uDichoptic.therapyEnabled = glGetUniformLocation(dichopticProg, "uTherapyEnabled");
        uDichoptic.eyeBias = glGetUniformLocation(dichopticProg, "uEyeBias");
        uDichoptic.blobScale = glGetUniformLocation(dichopticProg, "uBlobScale");
        uDichoptic.blobGray = glGetUniformLocation(dichopticProg, "uBlobGray");
        uDichoptic.blobOffset = glGetUniformLocation(dichopticProg, "uBlobOffset");
        uDichoptic.blobSoftness = glGetUniformLocation(dichopticProg, "uBlobSoftness");
        uDichoptic.cursorUv = glGetUniformLocation(dichopticProg, "uCursorUv");
        uDichoptic.outputSrgb = glGetUniformLocation(dichopticProg, "uOutputSrgb");
        uDichoptic.sharpenStrength = glGetUniformLocation(dichopticProg, "uSharpenStrength");

        uControl.mvp = glGetUniformLocation(controlProg, "uMvp");
        uControl.texMatrix = glGetUniformLocation(controlProg, "uTexMatrix");
        uControl.tex = glGetUniformLocation(controlProg, "uTex");
        uControl.cursorUv = glGetUniformLocation(controlProg, "uCursorUv");
        uControl.outputSrgb = glGetUniformLocation(controlProg, "uOutputSrgb");

        uSolid.mvp = glGetUniformLocation(solidProg, "uMvp");
        uSolid.color = glGetUniformLocation(solidProg, "uColor");

        browserTexId = CreateExternalTexture();
        controlTexId = CreateExternalTexture();

        // Unit quad [-1..1] with UVs [0..1]
        const float quadVerts[] = {
            -1.0f, -1.0f, 0.0f,  0.0f, 0.0f,
             1.0f, -1.0f, 0.0f,  1.0f, 0.0f,
             1.0f,  1.0f, 0.0f,  1.0f, 1.0f,
            -1.0f, -1.0f, 0.0f,  0.0f, 0.0f,
             1.0f,  1.0f, 0.0f,  1.0f, 1.0f,
            -1.0f,  1.0f, 0.0f,  0.0f, 1.0f,
        };
        glGenVertexArrays(1, &quadVao);
        glGenBuffers(1, &quadVbo);
        glBindVertexArray(quadVao);
        glBindBuffer(GL_ARRAY_BUFFER, quadVbo);
        glBufferData(GL_ARRAY_BUFFER, sizeof(quadVerts), quadVerts, GL_STATIC_DRAW);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 5 * sizeof(float), (void*)0);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 5 * sizeof(float), (void*)(3 * sizeof(float)));
        glBindVertexArray(0);

        glGenVertexArrays(1, &lineVao);
        glGenBuffers(1, &lineVbo);
        glBindVertexArray(lineVao);
        glBindBuffer(GL_ARRAY_BUFFER, lineVbo);
        glBufferData(GL_ARRAY_BUFFER, 6 * sizeof(float), nullptr, GL_DYNAMIC_DRAW);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 3 * sizeof(float), (void*)0);
        glBindVertexArray(0);

        // Notify Kotlin to bind SurfaceTextures & VirtualDisplays
        env->CallVoidMethod(activityGlobalRef, midOnTexturesCreated,
                            static_cast<jint>(browserTexId),
                            static_cast<jint>(controlTexId));
        ClearJniException(env);
        return true;
    }

    bool InitOpenXR() {
        PFN_xrInitializeLoaderKHR xrInitializeLoaderKHR = nullptr;
        xrGetInstanceProcAddr(XR_NULL_HANDLE, "xrInitializeLoaderKHR",
                              reinterpret_cast<PFN_xrVoidFunction*>(&xrInitializeLoaderKHR));
        if (xrInitializeLoaderKHR) {
            XrLoaderInitInfoAndroidKHR loaderInfo{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR};
            loaderInfo.applicationVM = vm;
            loaderInfo.applicationContext = activityGlobalRef;
            XrResult res = xrInitializeLoaderKHR(reinterpret_cast<const XrLoaderInitInfoBaseHeaderKHR*>(&loaderInfo));
            if (XR_FAILED(res)) {
                LOGE("xrInitializeLoaderKHR failed: %d", res);
                return false;
            }
        }

        // XR_FB_composition_layer_settings is intentionally omitted: chaining it caused
        // xrEndFrame validation failures on some Quest runtimes.
        std::vector<const char*> extensions = {
            XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME,
            XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME
        };

        XrInstanceCreateInfoAndroidKHR androidCreateInfo{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR};
        androidCreateInfo.applicationVM = vm;
        androidCreateInfo.applicationActivity = activityGlobalRef;

        XrInstanceCreateInfo createInfo{XR_TYPE_INSTANCE_CREATE_INFO};
        createInfo.next = &androidCreateInfo;
        CopyBounded(createInfo.applicationInfo.applicationName, XR_MAX_APPLICATION_NAME_SIZE, "AmblyoBye Browser");
        createInfo.applicationInfo.applicationVersion = 1;
        CopyBounded(createInfo.applicationInfo.engineName, XR_MAX_ENGINE_NAME_SIZE, "AmblyoByeNativeXR");
        createInfo.applicationInfo.engineVersion = 1;
        createInfo.applicationInfo.apiVersion = XR_API_VERSION_1_0;
        createInfo.enabledExtensionCount = static_cast<uint32_t>(extensions.size());
        createInfo.enabledExtensionNames = extensions.data();

        XrResult res = xrCreateInstance(&createInfo, &xrInstance);
        if (XR_FAILED(res)) {
            LOGE("xrCreateInstance failed: %d", res);
            return false;
        }

        XrSystemGetInfo sysInfo{XR_TYPE_SYSTEM_GET_INFO};
        sysInfo.formFactor = XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
        res = xrGetSystem(xrInstance, &sysInfo, &xrSystemId);
        if (XR_FAILED(res)) {
            LOGE("xrGetSystem failed: %d", res);
            return false;
        }

        PFN_xrGetOpenGLESGraphicsRequirementsKHR pfnGetReqs = nullptr;
        xrGetInstanceProcAddr(xrInstance, "xrGetOpenGLESGraphicsRequirementsKHR",
                              reinterpret_cast<PFN_xrVoidFunction*>(&pfnGetReqs));
        if (pfnGetReqs) {
            XrGraphicsRequirementsOpenGLESKHR reqs{XR_TYPE_GRAPHICS_REQUIREMENTS_OPENGL_ES_KHR};
            pfnGetReqs(xrInstance, xrSystemId, &reqs);
        }

        XrGraphicsBindingOpenGLESAndroidKHR graphicsBinding{XR_TYPE_GRAPHICS_BINDING_OPENGL_ES_ANDROID_KHR};
        graphicsBinding.display = eglDisplay;
        graphicsBinding.config = eglConfig;
        graphicsBinding.context = eglContext;

        XrSessionCreateInfo sessionInfo{XR_TYPE_SESSION_CREATE_INFO};
        sessionInfo.next = &graphicsBinding;
        sessionInfo.systemId = xrSystemId;
        res = xrCreateSession(xrInstance, &sessionInfo, &xrSession);
        if (XR_FAILED(res)) {
            LOGE("xrCreateSession failed: %d", res);
            return false;
        }

        // Reference spaces
        XrReferenceSpaceCreateInfo spaceInfo{XR_TYPE_REFERENCE_SPACE_CREATE_INFO};
        spaceInfo.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_LOCAL;
        spaceInfo.poseInReferenceSpace = {{0, 0, 0, 1}, {0, 0, 0}};
        res = xrCreateReferenceSpace(xrSession, &spaceInfo, &appSpace);
        if (XR_FAILED(res)) {
            LOGE("xrCreateReferenceSpace(LOCAL) failed: %d", res);
            return false;
        }

        spaceInfo.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_VIEW;
        res = xrCreateReferenceSpace(xrSession, &spaceInfo, &viewSpace);
        if (XR_FAILED(res)) {
            LOGE("xrCreateReferenceSpace(VIEW) failed: %d", res);
            return false;
        }

        // Swapchains
        uint32_t viewCount = 0;
        res = xrEnumerateViewConfigurationViews(xrInstance, xrSystemId,
                                                XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, 0, &viewCount, nullptr);
        if (XR_FAILED(res) || viewCount == 0) {
            LOGE("No stereo views reported by OpenXR runtime: res=%d count=%u", res, viewCount);
            return false;
        }
        viewConfigViews.assign(viewCount, {XR_TYPE_VIEW_CONFIGURATION_VIEW});
        res = xrEnumerateViewConfigurationViews(xrInstance, xrSystemId,
                                                XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, viewCount, &viewCount,
                                                viewConfigViews.data());
        if (XR_FAILED(res) || viewCount == 0) {
            LOGE("xrEnumerateViewConfigurationViews(fill) failed: %d", res);
            return false;
        }

        uint32_t fmtCount = 0;
        res = xrEnumerateSwapchainFormats(xrSession, 0, &fmtCount, nullptr);
        if (XR_FAILED(res) || fmtCount == 0) {
            LOGE("xrEnumerateSwapchainFormats failed: res=%d count=%u", res, fmtCount);
            return false;
        }
        std::vector<int64_t> formats(fmtCount);
        res = xrEnumerateSwapchainFormats(xrSession, fmtCount, &fmtCount, formats.data());
        if (XR_FAILED(res) || formats.empty()) {
            LOGE("xrEnumerateSwapchainFormats(fill) failed: %d", res);
            return false;
        }

        int64_t chosenFormat = GL_SRGB8_ALPHA8;
        bool foundSrgb = false;
        for (int64_t f : formats) {
            if (f == GL_SRGB8_ALPHA8) { foundSrgb = true; break; }
        }
        if (!foundSrgb && !formats.empty()) chosenFormat = formats[0];
        isSrgbSwapchain = (chosenFormat == GL_SRGB8_ALPHA8);

        // Supersample eye buffer by 1.2x (clamped to maxImageRect & 2048px) for crisper 4K video playback
        constexpr float kSupersampleScale = 1.2f;
        constexpr uint32_t kMaxEyeDim = 2048u;

        swapchains.resize(viewCount);
        for (uint32_t i = 0; i < viewCount; ++i) {
            uint32_t recW = viewConfigViews[i].recommendedImageRectWidth;
            uint32_t recH = viewConfigViews[i].recommendedImageRectHeight;
            uint32_t maxW = std::min(viewConfigViews[i].maxImageRectWidth, kMaxEyeDim);
            uint32_t maxH = std::min(viewConfigViews[i].maxImageRectHeight, kMaxEyeDim);
            uint32_t targetW = std::max(recW, std::min(maxW, static_cast<uint32_t>(recW * kSupersampleScale)));
            uint32_t targetH = std::max(recH, std::min(maxH, static_cast<uint32_t>(recH * kSupersampleScale)));
            // Align to multiple of 4 for mobile GPU tile alignment
            targetW = (targetW + 3u) & ~3u;
            targetH = (targetH + 3u) & ~3u;
            targetW = std::min(targetW, viewConfigViews[i].maxImageRectWidth);
            targetH = std::min(targetH, viewConfigViews[i].maxImageRectHeight);

            XrSwapchainCreateInfo scInfo{XR_TYPE_SWAPCHAIN_CREATE_INFO};
            scInfo.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_SAMPLED_BIT;
            scInfo.format = chosenFormat;
            scInfo.sampleCount = 1;
            scInfo.width = targetW;
            scInfo.height = targetH;
            scInfo.faceCount = 1;
            scInfo.arraySize = 1;
            scInfo.mipCount = 1;

            res = xrCreateSwapchain(xrSession, &scInfo, &swapchains[i].handle);
            if (XR_FAILED(res)) {
                LOGW("Supersampled swapchain (%ux%u) failed (%d), falling back to recommended (%ux%u)",
                     targetW, targetH, res, recW, recH);
                scInfo.width = recW;
                scInfo.height = recH;
                res = xrCreateSwapchain(xrSession, &scInfo, &swapchains[i].handle);
                if (XR_FAILED(res)) {
                    LOGE("xrCreateSwapchain failed: %d", res);
                    return false;
                }
            }
            swapchains[i].width = static_cast<int32_t>(scInfo.width);
            swapchains[i].height = static_cast<int32_t>(scInfo.height);

            uint32_t imgCount = 0;
            res = xrEnumerateSwapchainImages(swapchains[i].handle, 0, &imgCount, nullptr);
            if (XR_FAILED(res) || imgCount == 0) {
                LOGE("xrEnumerateSwapchainImages failed: res=%d count=%u", res, imgCount);
                return false;
            }
            swapchains[i].images.assign(imgCount, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
            res = xrEnumerateSwapchainImages(swapchains[i].handle, imgCount, &imgCount,
                                             reinterpret_cast<XrSwapchainImageBaseHeader*>(swapchains[i].images.data()));
            if (XR_FAILED(res) || swapchains[i].images.empty()) {
                LOGE("xrEnumerateSwapchainImages(fill) failed: %d", res);
                return false;
            }

            glGenFramebuffers(1, &swapchains[i].fbo);
            glGenRenderbuffers(1, &swapchains[i].depthRbo);
            glBindRenderbuffer(GL_RENDERBUFFER, swapchains[i].depthRbo);
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, swapchains[i].width, swapchains[i].height);
            glBindRenderbuffer(GL_RENDERBUFFER, 0);
        }

        if (!InitActions()) {
            LOGE("InitActions failed");
            return false;
        }
        LOGI("OpenXR initialized! Views: %u (%dx%d, sRGB=%d)",
             viewCount, swapchains[0].width, swapchains[0].height,
             isSrgbSwapchain ? 1 : 0);
        return true;
    }

    bool InitActions() {
        XrActionSetCreateInfo asInfo{XR_TYPE_ACTION_SET_CREATE_INFO};
        CopyBounded(asInfo.actionSetName, XR_MAX_ACTION_SET_NAME_SIZE, "gameplay");
        CopyBounded(asInfo.localizedActionSetName, XR_MAX_LOCALIZED_ACTION_SET_NAME_SIZE, "Browser Controls");
        if (XR_FAILED(xrCreateActionSet(xrInstance, &asInfo, &actionSet))) return false;

        if (XR_FAILED(xrStringToPath(xrInstance, "/user/hand/left", &handPaths[0])) ||
            XR_FAILED(xrStringToPath(xrInstance, "/user/hand/right", &handPaths[1]))) {
            return false;
        }

        auto createAction = [&](const char* name, XrActionType type, bool subPaths, XrAction& out) -> bool {
            XrActionCreateInfo info{XR_TYPE_ACTION_CREATE_INFO};
            info.actionType = type;
            CopyBounded(info.actionName, XR_MAX_ACTION_NAME_SIZE, name);
            CopyBounded(info.localizedActionName, XR_MAX_LOCALIZED_ACTION_NAME_SIZE, name);
            if (subPaths) {
                info.countSubactionPaths = 2;
                info.subactionPaths = handPaths;
            }
            return XR_SUCCEEDED(xrCreateAction(actionSet, &info, &out));
        };

        if (!createAction("aim_pose", XR_ACTION_TYPE_POSE_INPUT, true, aimPoseAction) ||
            !createAction("trigger", XR_ACTION_TYPE_FLOAT_INPUT, true, triggerAction) ||
            !createAction("thumbstick", XR_ACTION_TYPE_VECTOR2F_INPUT, true, thumbstickAction) ||
            !createAction("thumbstick_click", XR_ACTION_TYPE_BOOLEAN_INPUT, true, thumbstickClickAction) ||
            !createAction("b_click", XR_ACTION_TYPE_BOOLEAN_INPUT, false, bClickAction) ||
            !createAction("y_click", XR_ACTION_TYPE_BOOLEAN_INPUT, false, yClickAction) ||
            !createAction("a_click", XR_ACTION_TYPE_BOOLEAN_INPUT, false, aClickAction)) {
            return false;
        }

        XrPath profilePath = XR_NULL_PATH;
        if (XR_FAILED(xrStringToPath(xrInstance, "/interaction_profiles/oculus/touch_controller", &profilePath))) {
            return false;
        }

        auto bind = [&](XrAction act, const char* pathStr) {
            XrPath p = XR_NULL_PATH;
            xrStringToPath(xrInstance, pathStr, &p);
            return XrActionSuggestedBinding{act, p};
        };

        std::vector<XrActionSuggestedBinding> bindings = {
            bind(aimPoseAction, "/user/hand/left/input/aim/pose"),
            bind(aimPoseAction, "/user/hand/right/input/aim/pose"),
            bind(triggerAction, "/user/hand/left/input/trigger/value"),
            bind(triggerAction, "/user/hand/right/input/trigger/value"),
            bind(thumbstickAction, "/user/hand/left/input/thumbstick"),
            bind(thumbstickAction, "/user/hand/right/input/thumbstick"),
            bind(thumbstickClickAction, "/user/hand/left/input/thumbstick/click"),
            bind(thumbstickClickAction, "/user/hand/right/input/thumbstick/click"),
            bind(bClickAction, "/user/hand/right/input/b/click"),
            bind(yClickAction, "/user/hand/left/input/y/click"),
            bind(aClickAction, "/user/hand/right/input/a/click"),
        };

        XrInteractionProfileSuggestedBinding suggested{XR_TYPE_INTERACTION_PROFILE_SUGGESTED_BINDING};
        suggested.interactionProfile = profilePath;
        suggested.countSuggestedBindings = static_cast<uint32_t>(bindings.size());
        suggested.suggestedBindings = bindings.data();
        if (XR_FAILED(xrSuggestInteractionProfileBindings(xrInstance, &suggested))) {
            LOGW("xrSuggestInteractionProfileBindings failed");
        }

        XrSessionActionSetsAttachInfo attachInfo{XR_TYPE_SESSION_ACTION_SETS_ATTACH_INFO};
        attachInfo.countActionSets = 1;
        attachInfo.actionSets = &actionSet;
        if (XR_FAILED(xrAttachSessionActionSets(xrSession, &attachInfo))) return false;

        for (int i = 0; i < 2; ++i) {
            XrActionSpaceCreateInfo spaceInfo{XR_TYPE_ACTION_SPACE_CREATE_INFO};
            spaceInfo.action = aimPoseAction;
            spaceInfo.subactionPath = handPaths[i];
            spaceInfo.poseInActionSpace = {{0, 0, 0, 1}, {0, 0, 0}};
            if (XR_FAILED(xrCreateActionSpace(xrSession, &spaceInfo, &aimSpaces[i]))) return false;
        }
        return true;
    }

    void PollEvents() {
        XrEventDataBuffer event{XR_TYPE_EVENT_DATA_BUFFER};
        while (xrPollEvent(xrInstance, &event) == XR_SUCCESS) {
            if (event.type == XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED) {
                auto* sc = reinterpret_cast<XrEventDataSessionStateChanged*>(&event);
                sessionState = sc->state;
                LOGI("OpenXR session state -> %d", sessionState);
                if (sessionState == XR_SESSION_STATE_READY) {
                    if (!stopRequested.load()) {
                        XrSessionBeginInfo beginInfo{XR_TYPE_SESSION_BEGIN_INFO};
                        beginInfo.primaryViewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
                        if (XR_SUCCEEDED(xrBeginSession(xrSession, &beginInfo))) {
                            sessionRunning.store(true);
                        }
                    }
                } else if (sessionState == XR_SESSION_STATE_STOPPING) {
                    if (sessionRunning.exchange(false)) {
                        xrEndSession(xrSession);
                    }
                } else if (sessionState == XR_SESSION_STATE_EXITING ||
                           sessionState == XR_SESSION_STATE_LOSS_PENDING) {
                    if (sessionRunning.exchange(false) && xrSession != XR_NULL_HANDLE) {
                        xrEndSession(xrSession);
                    }
                    exitRequestedByRuntime.store(true);
                    running.store(false);
                }
            }
            event = {XR_TYPE_EVENT_DATA_BUFFER};
        }
    }

    void UpdateScreenPlacement(XrTime displayTime) {
        if (!recenterRequested.load() && hasInitialPlacement) return;

        XrSpaceLocation headLoc{XR_TYPE_SPACE_LOCATION};
        if (XR_SUCCEEDED(xrLocateSpace(viewSpace, appSpace, displayTime, &headLoc)) &&
            (headLoc.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT) &&
            (headLoc.locationFlags & XR_SPACE_LOCATION_ORIENTATION_VALID_BIT)) {

            xrmath::Vec3 headPos{headLoc.pose.position.x, headLoc.pose.position.y, headLoc.pose.position.z};
            xrmath::Vec3 fwd = xrmath::RotateByQuat(headLoc.pose.orientation, {0.0f, 0.0f, -1.0f});
            fwd.y = 0.0f;
            if (xrmath::Dot(fwd, fwd) < 1e-4f) fwd = {0.0f, 0.0f, -1.0f};
            fwd = xrmath::Normalize(fwd);

            screenForward = fwd;
            screenRight = xrmath::Normalize(xrmath::Cross(screenForward, {0.0f, 1.0f, 0.0f}));
            screenAnchorPos = headPos + screenForward * 2.25f;
            screenAnchorPos.y = headPos.y + 0.12f;

            hasInitialPlacement = true;
            recenterRequested.store(false);
        }
    }

    void ComputeQuadGeometries(
        float screenWidth,
        xrmath::Vec3& bCenter, xrmath::Vec3& bRight, xrmath::Vec3& bUp, float& bW, float& bH,
        xrmath::Vec3& cCenter, xrmath::Vec3& cRight, xrmath::Vec3& cUp, float& cW, float& cH
    ) {
        bW = screenWidth;
        bH = screenWidth * (9.0f / 16.0f);
        bCenter = screenAnchorPos;
        bRight = screenRight;
        bUp = {0.0f, 1.0f, 0.0f};

        // Control panel sits comfortably below the cinema screen, slightly closer and tilted 18 deg up
        cW = 1.65f;
        cH = 0.75f;
        cCenter = screenAnchorPos - screenForward * 0.42f;
        cCenter.y = screenAnchorPos.y - (bH * 0.5f) - 0.36f;
        cRight = screenRight;
        float tiltRad = 18.0f * (3.14159265f / 180.0f);
        cUp = xrmath::Normalize(xrmath::Vec3{0.0f, std::cos(tiltRad), 0.0f} + screenForward * std::sin(tiltRad));
    }

    void ReleaseStuckTrigger(JNIEnv* env, int handIdx) {
        if (!handStates[handIdx].triggerDown) return;
        const int relTarget = handStates[handIdx].activeTarget;
        const float relX = handStates[handIdx].lastNormX;
        const float relY = handStates[handIdx].lastNormY;
        handStates[handIdx].triggerDown = false;
        handStates[handIdx].activeTarget = -1;
        if (relTarget >= 0) {
            env->CallVoidMethod(activityGlobalRef, midOnPointerEvent, relTarget, 2, relX, relY);
            ClearJniException(env);
        }
    }

    void ProcessInput(JNIEnv* env, XrTime displayTime, float screenWidth) {
        XrActiveActionSet activeSet{actionSet, XR_NULL_PATH};
        XrActionsSyncInfo syncInfo{XR_TYPE_ACTIONS_SYNC_INFO};
        syncInfo.countActiveActionSets = 1;
        syncInfo.activeActionSets = &activeSet;
        if (XR_FAILED(xrSyncActions(xrSession, &syncInfo))) return;

        xrmath::Vec3 bCenter, bRight, bUp, cCenter, cRight, cUp;
        float bW, bH, cW, cH;
        ComputeQuadGeometries(screenWidth, bCenter, bRight, bUp, bW, bH, cCenter, cRight, cUp, cW, cH);

        browserCursor = {-1.0f, -1.0f};
        controlCursor = {-1.0f, -1.0f};

        bool toggleTriggeredThisFrame = false;

        // Check B / Y buttons to toggle control panel
        XrActionStateBoolean bState{XR_TYPE_ACTION_STATE_BOOLEAN};
        XrActionStateGetInfo getInfo{XR_TYPE_ACTION_STATE_GET_INFO};
        getInfo.action = bClickAction;
        xrGetActionStateBoolean(xrSession, &getInfo, &bState);

        XrActionStateBoolean yState{XR_TYPE_ACTION_STATE_BOOLEAN};
        getInfo.action = yClickAction;
        xrGetActionStateBoolean(xrSession, &getInfo, &yState);

        bool byPressed = (bState.isActive && bState.currentState) || (yState.isActive && yState.currentState);
        if (byPressed && !handStates[0].prevTogglePressed) {
            toggleTriggeredThisFrame = true;
        }
        handStates[0].prevTogglePressed = byPressed;

        // Check A button to recenter
        XrActionStateBoolean aState{XR_TYPE_ACTION_STATE_BOOLEAN};
        getInfo.action = aClickAction;
        xrGetActionStateBoolean(xrSession, &getInfo, &aState);
        bool aPressed = (aState.isActive && aState.currentState);
        if (aPressed && !handStates[1].prevRecenterPressed) {
            recenterRequested.store(true);
        }
        handStates[1].prevRecenterPressed = aPressed;

        bool panelVis = controlPanelVisible.load();

        // Per-hand raycast & interaction (prioritize right hand second so right cursor wins if both hover)
        for (int i = 0; i < 2; ++i) {
            lasers[i].valid = false;
            int other = 1 - i;

            // Thumbstick click also toggles control panel (AmblyoBye convention)
            XrActionStateBoolean tsClick{XR_TYPE_ACTION_STATE_BOOLEAN};
            getInfo.action = thumbstickClickAction;
            getInfo.subactionPath = handPaths[i];
            xrGetActionStateBoolean(xrSession, &getInfo, &tsClick);
            if (tsClick.isActive && tsClick.changedSinceLastSync && tsClick.currentState) {
                toggleTriggeredThisFrame = true;
            }

            XrSpaceLocation aimLoc{XR_TYPE_SPACE_LOCATION};
            if (XR_FAILED(xrLocateSpace(aimSpaces[i], appSpace, displayTime, &aimLoc)) ||
                !(aimLoc.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT) ||
                !(aimLoc.locationFlags & XR_SPACE_LOCATION_ORIENTATION_VALID_BIT)) {
                ReleaseStuckTrigger(env, i);
                continue;
            }

            xrmath::Vec3 rayOrigin{aimLoc.pose.position.x, aimLoc.pose.position.y, aimLoc.pose.position.z};
            xrmath::Vec3 rayDir = xrmath::Normalize(xrmath::RotateByQuat(aimLoc.pose.orientation, {0.0f, 0.0f, -1.0f}));

            xrmath::QuadHit hitB = xrmath::RayIntersectQuad(rayOrigin, rayDir, bCenter, bRight, bUp, bW, bH);
            xrmath::QuadHit hitC;
            if (panelVis) {
                hitC = xrmath::RayIntersectQuad(rayOrigin, rayDir, cCenter, cRight, cUp, cW, cH);
            }

            int target = -1;
            xrmath::QuadHit bestHit;
            if (hitC.hit && (!hitB.hit || hitC.t < hitB.t)) {
                target = 1;
                bestHit = hitC;
                if (!(handStates[other].triggerDown && handStates[other].activeTarget == 1)) {
                    controlCursor = {bestHit.normX, bestHit.normY};
                }
            } else if (hitB.hit) {
                target = 0;
                bestHit = hitB;
                if (!(handStates[other].triggerDown && handStates[other].activeTarget == 0)) {
                    browserCursor = {bestHit.normX, bestHit.normY};
                }
            }

            lasers[i].valid = true;
            lasers[i].start = rayOrigin;
            lasers[i].end = bestHit.hit ? bestHit.hitPoint : (rayOrigin + rayDir * 2.5f);

            // Trigger press / drag / release
            XrActionStateFloat trigState{XR_TYPE_ACTION_STATE_FLOAT};
            getInfo.action = triggerAction;
            getInfo.subactionPath = handPaths[i];
            xrGetActionStateFloat(xrSession, &getInfo, &trigState);

            bool nowDown = handStates[i].triggerDown
                ? (trigState.isActive && trigState.currentState > 0.40f)
                : (trigState.isActive && trigState.currentState > 0.65f);

            bool otherDraggingSameTarget =
                (target >= 0 && handStates[other].triggerDown && handStates[other].activeTarget == target);

            if (nowDown && !handStates[i].triggerDown) {
                if (target >= 0 && !otherDraggingSameTarget) {
                    handStates[i].triggerDown = true;
                    handStates[i].activeTarget = target;
                    handStates[i].lastNormX = bestHit.normX;
                    handStates[i].lastNormY = bestHit.normY;
                    env->CallVoidMethod(activityGlobalRef, midOnPointerEvent, target, 0, bestHit.normX, bestHit.normY);
                    ClearJniException(env);
                }
            } else if (nowDown && handStates[i].triggerDown) {
                int actTarget = handStates[i].activeTarget;
                if (bestHit.hit && target == actTarget) {
                    handStates[i].lastNormX = bestHit.normX;
                    handStates[i].lastNormY = bestHit.normY;
                    if (actTarget == 0) browserCursor = {bestHit.normX, bestHit.normY};
                    else if (actTarget == 1) controlCursor = {bestHit.normX, bestHit.normY};
                    env->CallVoidMethod(activityGlobalRef, midOnPointerEvent, actTarget, 1, bestHit.normX, bestHit.normY);
                    ClearJniException(env);
                }
            } else if (!nowDown && handStates[i].triggerDown) {
                int relTarget = handStates[i].activeTarget;
                float relX = (bestHit.hit && target == relTarget) ? bestHit.normX : handStates[i].lastNormX;
                float relY = (bestHit.hit && target == relTarget) ? bestHit.normY : handStates[i].lastNormY;
                handStates[i].triggerDown = false;
                handStates[i].activeTarget = -1;
                env->CallVoidMethod(activityGlobalRef, midOnPointerEvent, relTarget, 2, relX, relY);
                ClearJniException(env);
            } else if (bestHit.hit && target >= 0 && !otherDraggingSameTarget) {
                const bool moved = (target != handStates[i].lastHoverTarget) ||
                    (std::fabs(bestHit.normX - handStates[i].lastHoverX) > 0.002f) ||
                    (std::fabs(bestHit.normY - handStates[i].lastHoverY) > 0.002f);
                if (moved) {
                    handStates[i].lastHoverTarget = target;
                    handStates[i].lastHoverX = bestHit.normX;
                    handStates[i].lastHoverY = bestHit.normY;
                    env->CallVoidMethod(activityGlobalRef, midOnPointerEvent, target, 3, bestHit.normX, bestHit.normY);
                    ClearJniException(env);
                }
            }

            // Thumbstick scrolling when pointing at Browser screen
            if (target == 0) {
                XrActionStateVector2f stick{XR_TYPE_ACTION_STATE_VECTOR2F};
                getInfo.action = thumbstickAction;
                getInfo.subactionPath = handPaths[i];
                xrGetActionStateVector2f(xrSession, &getInfo, &stick);
                if (stick.isActive && (std::fabs(stick.currentState.x) > 0.25f || std::fabs(stick.currentState.y) > 0.25f)) {
                    env->CallVoidMethod(activityGlobalRef, midOnScrollEvent, 0,
                                        stick.currentState.x, stick.currentState.y);
                    ClearJniException(env);
                }
            }
        }

        if (toggleTriggeredThisFrame) {
            const bool newVis = !controlPanelVisible.load();
            controlPanelVisible.store(newVis);
            env->CallVoidMethod(activityGlobalRef, midOnControlPanelToggled, static_cast<jboolean>(newVis));
            ClearJniException(env);
        }
    }

    void RenderFrame(JNIEnv* env) {
        XrFrameWaitInfo waitInfo{XR_TYPE_FRAME_WAIT_INFO};
        XrFrameState frameState{XR_TYPE_FRAME_STATE};
        const XrResult waitRes = xrWaitFrame(xrSession, &waitInfo, &frameState);
        if (XR_FAILED(waitRes)) {
            LOGW("xrWaitFrame failed: %d", waitRes);
            if (waitRes == XR_ERROR_SESSION_LOST || waitRes == XR_ERROR_INSTANCE_LOST) {
                exitRequestedByRuntime.store(true);
                running.store(false);
            } else if (waitRes == XR_ERROR_SESSION_NOT_RUNNING) {
                sessionRunning.store(false);
            }
            return;
        }

        XrFrameBeginInfo beginInfo{XR_TYPE_FRAME_BEGIN_INFO};
        const XrResult beginRes = xrBeginFrame(xrSession, &beginInfo);
        if (XR_FAILED(beginRes)) {
            LOGW("xrBeginFrame failed: %d", beginRes);
            if (beginRes == XR_ERROR_SESSION_LOST || beginRes == XR_ERROR_INSTANCE_LOST) {
                exitRequestedByRuntime.store(true);
                running.store(false);
            } else if (beginRes == XR_ERROR_SESSION_NOT_RUNNING) {
                sessionRunning.store(false);
            }
            return;
        }

        TherapyState curTherapy;
        {
            std::lock_guard<std::mutex> lk(therapyMutex);
            curTherapy = therapy;
        }

        // Update blob offset on timer (AmblyoBye RunBlobChangeTimer)
        const auto now = std::chrono::steady_clock::now();
        if (!paused.load()) {
            float elapsedSec = std::chrono::duration<float>(now - lastBlobShift).count();
            if (elapsedSec >= curTherapy.blobTimerSec) {
                lastBlobShift = now;
                std::uniform_real_distribution<float> dist(-200.0f, 200.0f);
                blobOffsetX = dist(rng);
                blobOffsetY = dist(rng);
            }
        } else {
            lastBlobShift = now;
        }

        std::vector<XrCompositionLayerBaseHeader*> layers;
        XrCompositionLayerProjection projLayer{XR_TYPE_COMPOSITION_LAYER_PROJECTION};
        std::vector<XrCompositionLayerProjectionView> projViews(swapchains.size(), {XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW});

        if (frameState.shouldRender && !swapchains.empty()) {
            // Pull latest WebView / Control Panel frames & transform matrices into GL external textures
            env->CallVoidMethod(activityGlobalRef, midUpdateSurfaceTextures);
            ClearJniException(env);

            UpdateScreenPlacement(frameState.predictedDisplayTime);
            ProcessInput(env, frameState.predictedDisplayTime, curTherapy.screenWidthMeters);

            XrViewLocateInfo locateInfo{XR_TYPE_VIEW_LOCATE_INFO};
            locateInfo.viewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
            locateInfo.displayTime = frameState.predictedDisplayTime;
            locateInfo.space = appSpace;

            XrViewState viewState{XR_TYPE_VIEW_STATE};
            uint32_t viewCount = static_cast<uint32_t>(swapchains.size());
            std::vector<XrView> views(viewCount, {XR_TYPE_VIEW});
            XrResult locRes = xrLocateViews(xrSession, &locateInfo, &viewState, viewCount, &viewCount, views.data());

            // Only require orientation: position may be invalid at startup / tracking loss,
            // and submitting zero layers then leaves the app stuck on a black/loading screen.
            bool viewsValid = XR_SUCCEEDED(locRes) &&
                              viewCount == swapchains.size() &&
                              (viewState.viewStateFlags & XR_VIEW_STATE_ORIENTATION_VALID_BIT);

            if (viewsValid) {
                float bTexMat[16], cTexMat[16];
                {
                    std::lock_guard<std::mutex> lk(texMatrixMutex);
                    std::memcpy(bTexMat, browserTexMatrix, sizeof(bTexMat));
                    std::memcpy(cTexMat, controlTexMatrix, sizeof(cTexMat));
                }

                xrmath::Vec3 bCenter, bRight, bUp, cCenter, cRight, cUp;
                float bW, bH, cW, cH;
                ComputeQuadGeometries(curTherapy.screenWidthMeters, bCenter, bRight, bUp, bW, bH, cCenter, cRight, cUp, cW, cH);

                xrmath::Mat4 browserModel = xrmath::CreateQuadModel(bCenter, bRight, bUp, bW, bH);
                xrmath::Mat4 controlModel = xrmath::CreateQuadModel(cCenter, cRight, cUp, cW, cH);

                const float outputSrgb = isSrgbSwapchain ? 1.0f : 0.0f;
                bool allEyesRendered = true;

                for (uint32_t eye = 0; eye < viewCount; ++eye) {
                    uint32_t imgIdx = 0;
                    XrSwapchainImageAcquireInfo acqInfo{XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO};
                    if (XR_FAILED(xrAcquireSwapchainImage(swapchains[eye].handle, &acqInfo, &imgIdx)) ||
                        imgIdx >= swapchains[eye].images.size()) {
                        allEyesRendered = false;
                        break;
                    }

                    XrSwapchainImageWaitInfo waitImg{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
                    waitImg.timeout = 100000000LL; // 100ms finite timeout prevents shutdown deadlock
                    if (xrWaitSwapchainImage(swapchains[eye].handle, &waitImg) != XR_SUCCESS) {
                        XrSwapchainImageReleaseInfo relInfo{XR_TYPE_SWAPCHAIN_IMAGE_RELEASE_INFO};
                        xrReleaseSwapchainImage(swapchains[eye].handle, &relInfo);
                        allEyesRendered = false;
                        break;
                    }

                    glBindFramebuffer(GL_FRAMEBUFFER, swapchains[eye].fbo);
                    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D,
                                           swapchains[eye].images[imgIdx].image, 0);
                    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER,
                                              swapchains[eye].depthRbo);

                    glViewport(0, 0, swapchains[eye].width, swapchains[eye].height);
                    glEnable(GL_DEPTH_TEST);
                    glEnable(GL_BLEND);
                    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

                    // Deep dark cinema background (linear values when swapchain is sRGB)
                    if (isSrgbSwapchain) {
                        glClearColor(0.0025f, 0.0035f, 0.006f, 1.0f);
                    } else {
                        glClearColor(0.03f, 0.04f, 0.06f, 1.0f);
                    }
                    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

                    xrmath::Mat4 proj = xrmath::CreateProjectionFov(views[eye].fov, 0.05f, 100.0f);
                    xrmath::Mat4 view = xrmath::InvertRigid(xrmath::FromPose(views[eye].pose));
                    xrmath::Mat4 vp = xrmath::Multiply(proj, view);

                    // 1. Draw Browser Cinema Screen with AmblyoBye Dichoptic Shader + 4K RGSS/CAS
                    {
                        xrmath::Mat4 mvp = xrmath::Multiply(vp, browserModel);
                        glUseProgram(dichopticProg);
                        glUniformMatrix4fv(uDichoptic.mvp, 1, GL_FALSE, mvp.m);
                        glUniformMatrix4fv(uDichoptic.texMatrix, 1, GL_FALSE, bTexMat);
                        glUniform1i(uDichoptic.eyeIndex, static_cast<GLint>(eye));
                        glUniform1f(uDichoptic.therapyEnabled, curTherapy.enabled ? 1.0f : 0.0f);
                        glUniform1f(uDichoptic.eyeBias, curTherapy.eyeBias);
                        glUniform1f(uDichoptic.blobScale, curTherapy.blobScale);
                        glUniform1f(uDichoptic.blobGray, curTherapy.blobGray);
                        glUniform2f(uDichoptic.blobOffset, blobOffsetX, blobOffsetY);
                        glUniform1f(uDichoptic.blobSoftness, curTherapy.blobSoftness);
                        glUniform2f(uDichoptic.cursorUv, browserCursor.x, browserCursor.y);
                        glUniform1f(uDichoptic.outputSrgb, outputSrgb);
                        glUniform1f(uDichoptic.sharpenStrength, curTherapy.sharpenStrength);

                        glActiveTexture(GL_TEXTURE0);
                        glBindTexture(GL_TEXTURE_EXTERNAL_OES, browserTexId);
                        glUniform1i(uDichoptic.tex, 0);

                        glBindVertexArray(quadVao);
                        glDrawArrays(GL_TRIANGLES, 0, 6);
                    }

                    // 2. Draw Control Panel (clean non-dichoptic shader)
                    if (controlPanelVisible.load()) {
                        xrmath::Mat4 mvp = xrmath::Multiply(vp, controlModel);
                        glUseProgram(controlProg);
                        glUniformMatrix4fv(uControl.mvp, 1, GL_FALSE, mvp.m);
                        glUniformMatrix4fv(uControl.texMatrix, 1, GL_FALSE, cTexMat);
                        glUniform2f(uControl.cursorUv, controlCursor.x, controlCursor.y);
                        glUniform1f(uControl.outputSrgb, outputSrgb);

                        glActiveTexture(GL_TEXTURE0);
                        glBindTexture(GL_TEXTURE_EXTERNAL_OES, controlTexId);
                        glUniform1i(uControl.tex, 0);

                        glBindVertexArray(quadVao);
                        glDrawArrays(GL_TRIANGLES, 0, 6);
                    }

                    // 3. Draw Controller Laser Beams
                    glUseProgram(solidProg);
                    glUniformMatrix4fv(uSolid.mvp, 1, GL_FALSE, vp.m);
                    if (isSrgbSwapchain) {
                        glUniform4f(uSolid.color, 0.04f, 0.51f, 0.93f, 0.85f);
                    } else {
                        glUniform4f(uSolid.color, 0.22f, 0.74f, 0.97f, 0.85f);
                    }
                    glLineWidth(3.0f);
                    glBindVertexArray(lineVao);
                    for (int h = 0; h < 2; ++h) {
                        if (!lasers[h].valid) continue;
                        float pts[6] = {
                            lasers[h].start.x, lasers[h].start.y, lasers[h].start.z,
                            lasers[h].end.x, lasers[h].end.y, lasers[h].end.z
                        };
                        glBindBuffer(GL_ARRAY_BUFFER, lineVbo);
                        glBufferSubData(GL_ARRAY_BUFFER, 0, sizeof(pts), pts);
                        glDrawArrays(GL_LINES, 0, 2);
                    }

                    glBindVertexArray(0);
                    const GLenum depthAttachment = GL_DEPTH_ATTACHMENT;
                    glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, &depthAttachment);
                    glBindFramebuffer(GL_FRAMEBUFFER, 0);

                    XrSwapchainImageReleaseInfo relInfo{XR_TYPE_SWAPCHAIN_IMAGE_RELEASE_INFO};
                    xrReleaseSwapchainImage(swapchains[eye].handle, &relInfo);

                    projViews[eye].pose = views[eye].pose;
                    projViews[eye].fov = views[eye].fov;
                    projViews[eye].subImage.swapchain = swapchains[eye].handle;
                    projViews[eye].subImage.imageRect.offset = {0, 0};
                    projViews[eye].subImage.imageRect.extent = {swapchains[eye].width, swapchains[eye].height};
                    projViews[eye].subImage.imageArrayIndex = 0;
                }

                if (allEyesRendered) {
                    projLayer.next = nullptr;
                    projLayer.space = appSpace;
                    projLayer.viewCount = viewCount;
                    projLayer.views = projViews.data();
                    layers.push_back(reinterpret_cast<XrCompositionLayerBaseHeader*>(&projLayer));
                }
            }
        }

        XrFrameEndInfo endInfo{XR_TYPE_FRAME_END_INFO};
        endInfo.displayTime = frameState.predictedDisplayTime;
        endInfo.environmentBlendMode = XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
        endInfo.layerCount = static_cast<uint32_t>(layers.size());
        endInfo.layers = layers.data();
        xrEndFrame(xrSession, &endInfo);
    }

    void Cleanup() {
        for (auto& sc : swapchains) {
            if (sc.fbo) { glDeleteFramebuffers(1, &sc.fbo); sc.fbo = 0; }
            if (sc.depthRbo) { glDeleteRenderbuffers(1, &sc.depthRbo); sc.depthRbo = 0; }
            if (sc.handle != XR_NULL_HANDLE) { xrDestroySwapchain(sc.handle); sc.handle = XR_NULL_HANDLE; }
        }
        swapchains.clear();
        viewConfigViews.clear();

        if (browserTexId) { glDeleteTextures(1, &browserTexId); browserTexId = 0; }
        if (controlTexId) { glDeleteTextures(1, &controlTexId); controlTexId = 0; }
        if (dichopticProg) { glDeleteProgram(dichopticProg); dichopticProg = 0; }
        if (controlProg) { glDeleteProgram(controlProg); controlProg = 0; }
        if (solidProg) { glDeleteProgram(solidProg); solidProg = 0; }
        if (quadVao) { glDeleteVertexArrays(1, &quadVao); quadVao = 0; }
        if (quadVbo) { glDeleteBuffers(1, &quadVbo); quadVbo = 0; }
        if (lineVao) { glDeleteVertexArrays(1, &lineVao); lineVao = 0; }
        if (lineVbo) { glDeleteBuffers(1, &lineVbo); lineVbo = 0; }

        uDichoptic = {};
        uControl = {};
        uSolid = {};

        for (int i = 0; i < 2; ++i) {
            if (aimSpaces[i] != XR_NULL_HANDLE) {
                xrDestroySpace(aimSpaces[i]);
                aimSpaces[i] = XR_NULL_HANDLE;
            }
            handPaths[i] = XR_NULL_PATH;
            handStates[i] = {};
            lasers[i] = {};
        }
        if (actionSet != XR_NULL_HANDLE) { xrDestroyActionSet(actionSet); actionSet = XR_NULL_HANDLE; }
        aimPoseAction = XR_NULL_HANDLE;
        triggerAction = XR_NULL_HANDLE;
        thumbstickAction = XR_NULL_HANDLE;
        thumbstickClickAction = XR_NULL_HANDLE;
        bClickAction = XR_NULL_HANDLE;
        yClickAction = XR_NULL_HANDLE;
        aClickAction = XR_NULL_HANDLE;

        if (appSpace != XR_NULL_HANDLE) { xrDestroySpace(appSpace); appSpace = XR_NULL_HANDLE; }
        if (viewSpace != XR_NULL_HANDLE) { xrDestroySpace(viewSpace); viewSpace = XR_NULL_HANDLE; }
        {
            std::lock_guard<std::mutex> slk(sessionMutex);
            if (xrSession != XR_NULL_HANDLE) {
                if (sessionRunning.exchange(false)) {
                    xrEndSession(xrSession);
                }
                xrDestroySession(xrSession);
                xrSession = XR_NULL_HANDLE;
            } else {
                sessionRunning.store(false);
            }
        }
        if (xrInstance != XR_NULL_HANDLE) { xrDestroyInstance(xrInstance); xrInstance = XR_NULL_HANDLE; }
        xrSystemId = XR_NULL_SYSTEM_ID;
        sessionState = XR_SESSION_STATE_UNKNOWN;
        isSrgbSwapchain = false;
        hasInitialPlacement = false;
        browserCursor = {-1.0f, -1.0f};
        controlCursor = {-1.0f, -1.0f};

        if (eglDisplay != EGL_NO_DISPLAY) {
            eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (eglSurface != EGL_NO_SURFACE) { eglDestroySurface(eglDisplay, eglSurface); eglSurface = EGL_NO_SURFACE; }
            if (eglContext != EGL_NO_CONTEXT) { eglDestroyContext(eglDisplay, eglContext); eglContext = EGL_NO_CONTEXT; }
            eglTerminate(eglDisplay);
            eglDisplay = EGL_NO_DISPLAY;
            eglConfig = nullptr;
        }
    }

    void SignalThreadExited() {
        {
            std::lock_guard<std::mutex> elk(exitMutex);
            threadExited = true;
        }
        exitCv.notify_all();
    }

    void ThreadMain() {
        JNIEnv* env = nullptr;
        if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            LOGE("AttachCurrentThread failed");
            running.store(false);
            SignalThreadExited();
            return;
        }

        if (!InitEGL()) {
            LOGE("InitEGL failed");
            Cleanup();
            running.store(false);
            vm->DetachCurrentThread();
            SignalThreadExited();
            return;
        }

        if (!InitOpenXR()) {
            LOGE("InitOpenXR failed");
            Cleanup();
            running.store(false);
            vm->DetachCurrentThread();
            SignalThreadExited();
            return;
        }

        if (!InitGLResources(env)) {
            LOGE("InitGLResources failed");
            Cleanup();
            running.store(false);
            vm->DetachCurrentThread();
            SignalThreadExited();
            return;
        }

        while (running.load() && !stopRequested.load()) {
            PollEvents();
            if (stopRequested.load() || !running.load()) break;
            if (sessionRunning.load()) {
                RenderFrame(env);
            } else {
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
            }
        }

        // Drain pending STOPPING event briefly so xrEndSession runs cleanly before destroying session
        if (stopRequested.load() && sessionRunning.load() && xrInstance != XR_NULL_HANDLE) {
            const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(300);
            while (sessionRunning.load() && std::chrono::steady_clock::now() < deadline) {
                PollEvents();
                if (!sessionRunning.load()) break;
                std::this_thread::sleep_for(std::chrono::milliseconds(15));
            }
        }

        Cleanup();
        running.store(false);
        if (exitRequestedByRuntime.load() && !stopRequested.load() && activityGlobalRef && midOnSessionEnded) {
            env->CallVoidMethod(activityGlobalRef, midOnSessionEnded);
            ClearJniException(env);
        }
        vm->DetachCurrentThread();
        SignalThreadExited();
    }
};

AmblyoByeVrEngine gEngine;

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeStart(JNIEnv* env, jobject, jobject activity) {
    gEngine.Start(env, activity);
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeStop(JNIEnv* env, jobject) {
    gEngine.Stop(env);
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativePause(JNIEnv*, jobject) {
    gEngine.paused.store(true);
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeResume(JNIEnv*, jobject) {
    gEngine.paused.store(false);
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeUpdateTherapyParams(
    JNIEnv*, jobject,
    jboolean enabled,
    jfloat eyeBias,
    jfloat blobScale,
    jfloat blobGray,
    jfloat blobTimerSec,
    jfloat blobSoftness,
    jfloat screenWidthMeters
) {
    std::lock_guard<std::mutex> lk(gEngine.therapyMutex);
    gEngine.therapy.enabled = (enabled == JNI_TRUE);
    gEngine.therapy.eyeBias = SanitizeFloat(eyeBias, 0.0f, 1.0f, 0.50f);
    gEngine.therapy.blobScale = SanitizeFloat(blobScale, 0.5f, 6.0f, 2.0f);
    gEngine.therapy.blobGray = SanitizeFloat(blobGray, 0.0f, 255.0f, 70.0f) / 255.0f;
    gEngine.therapy.blobTimerSec = SanitizeFloat(blobTimerSec, 1.0f, 30.0f, 5.0f);
    gEngine.therapy.blobSoftness = SanitizeFloat(blobSoftness, 0.0f, 0.15f, 0.03f);
    gEngine.therapy.screenWidthMeters = SanitizeFloat(screenWidthMeters, 1.5f, 4.0f, 2.6f);
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeSetControlPanelVisible(JNIEnv*, jobject, jboolean visible) {
    gEngine.controlPanelVisible.store(visible == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeRecenterScreen(JNIEnv*, jobject) {
    gEngine.recenterRequested.store(true);
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeSetSurfaceTexMatrix(
    JNIEnv* env, jobject, jint target, jfloatArray matrix
) {
    if (!matrix || env->GetArrayLength(matrix) < 16) return;
    jfloat elems[16];
    env->GetFloatArrayRegion(matrix, 0, 16, elems);
    gEngine.SetSurfaceTexMatrix(static_cast<int>(target), elems);
}

} // extern "C"
