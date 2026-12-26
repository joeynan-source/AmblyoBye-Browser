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
    float browserTexWidth = 1920.0f;
    float browserTexHeight = 1080.0f;
    float xrRenderScale = 1.0f;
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
    bool prevTogglePressed = false;
    bool prevRecenterPressed = false;
};

class AmblyoByeVrEngine {
public:
    JavaVM* vm = nullptr;
    jobject activityGlobalRef = nullptr;
    jmethodID midOnTexturesCreated = nullptr;
    jmethodID midUpdateSurfaceTextures = nullptr;
    jmethodID midOnPointerEvent = nullptr;
    jmethodID midOnScrollEvent = nullptr;
    jmethodID midOnControlPanelToggled = nullptr;

    std::atomic<bool> running{false};
    std::atomic<bool> paused{false};
    std::atomic<bool> controlPanelVisible{true};
    std::atomic<bool> recenterRequested{true};
    std::atomic<bool> swapchainRebuildRequested{false};
    std::thread renderThread;

    std::mutex therapyMutex;
    TherapyState therapy;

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
    bool sessionRunning = false;

    std::vector<XrViewConfigurationView> viewConfigViews;
    std::vector<SwapchainInfo> swapchains;
    int64_t chosenSwapchainFormat = GL_SRGB8_ALPHA8;
    float currentSwapchainScale = 1.0f;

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

    bool Start(JNIEnv* env, jobject activity) {
        if (running.load()) return true;
        env->GetJavaVM(&vm);
        activityGlobalRef = env->NewGlobalRef(activity);
        jclass cls = env->GetObjectClass(activity);
        midOnTexturesCreated = env->GetMethodID(cls, "onNativeTexturesCreated", "(II)V");
        midUpdateSurfaceTextures = env->GetMethodID(cls, "updateSurfaceTextures", "()V");
        midOnPointerEvent = env->GetMethodID(cls, "onPointerEvent", "(IIFF)V");
        midOnScrollEvent = env->GetMethodID(cls, "onScrollEvent", "(IFF)V");
        midOnControlPanelToggled = env->GetMethodID(cls, "onControlPanelToggled", "(Z)V");
        env->DeleteLocalRef(cls);

        running.store(true);
        renderThread = std::thread(&AmblyoByeVrEngine::ThreadMain, this);
        return true;
    }

    void Stop(JNIEnv* env) {
        running.store(false);
        if (renderThread.joinable()) {
            renderThread.join();
        }
        if (activityGlobalRef) {
            env->DeleteGlobalRef(activityGlobalRef);
            activityGlobalRef = nullptr;
        }
    }

private:
    struct Vec2 { float x, y; };

    bool InitEGL() {
        eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL_NO_DISPLAY) return false;
        if (!eglInitialize(eglDisplay, nullptr, nullptr)) return false;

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
        glShaderSource(sh, 1, &src, nullptr);
        glCompileShader(sh);
        GLint ok = 0;
        glGetShaderiv(sh, GL_COMPILE_STATUS, &ok);
        if (!ok) {
            char logBuf[1024];
            glGetShaderInfoLog(sh, sizeof(logBuf), nullptr, logBuf);
            LOGE("Shader compile error: %s", logBuf);
        }
        return sh;
    }

    GLuint CreateProgram(const char* vsSrc, const char* fsSrc) {
        GLuint vs = CompileShader(GL_VERTEX_SHADER, vsSrc);
        GLuint fs = CompileShader(GL_FRAGMENT_SHADER, fsSrc);
        GLuint prog = glCreateProgram();
        glAttachShader(prog, vs);
        glAttachShader(prog, fs);
        glLinkProgram(prog);
        GLint ok = 0;
        glGetProgramiv(prog, GL_LINK_STATUS, &ok);
        if (!ok) {
            char logBuf[1024];
            glGetProgramInfoLog(prog, sizeof(logBuf), nullptr, logBuf);
            LOGE("Program link error: %s", logBuf);
        }
        glDeleteShader(vs);
        glDeleteShader(fs);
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

    void InitGLResources(JNIEnv* env) {
        dichopticProg = CreateProgram(kQuadVertexShader, kDichopticFragmentShader);
        controlProg = CreateProgram(kQuadVertexShader, kControlPanelFragmentShader);
        solidProg = CreateProgram(kSolidVertexShader, kSolidFragmentShader);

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

        const char* extensions[] = {
            XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME,
            XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME
        };

        XrInstanceCreateInfoAndroidKHR androidCreateInfo{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR};
        androidCreateInfo.applicationVM = vm;
        androidCreateInfo.applicationActivity = activityGlobalRef;

        XrInstanceCreateInfo createInfo{XR_TYPE_INSTANCE_CREATE_INFO};
        createInfo.next = &androidCreateInfo;
        std::strncpy(createInfo.applicationInfo.applicationName, "AmblyoBye Browser", XR_MAX_APPLICATION_NAME_SIZE - 1);
        createInfo.applicationInfo.applicationVersion = 1;
        std::strncpy(createInfo.applicationInfo.engineName, "AmblyoByeNativeXR", XR_MAX_ENGINE_NAME_SIZE - 1);
        createInfo.applicationInfo.engineVersion = 1;
        createInfo.applicationInfo.apiVersion = XR_API_VERSION_1_0;
        createInfo.enabledExtensionCount = 2;
        createInfo.enabledExtensionNames = extensions;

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
        xrCreateReferenceSpace(xrSession, &spaceInfo, &appSpace);

        spaceInfo.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_VIEW;
        xrCreateReferenceSpace(xrSession, &spaceInfo, &viewSpace);

        // Swapchains
        uint32_t viewCount = 0;
        xrEnumerateViewConfigurationViews(xrInstance, xrSystemId,
                                          XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, 0, &viewCount, nullptr);
        viewConfigViews.resize(viewCount, {XR_TYPE_VIEW_CONFIGURATION_VIEW});
        xrEnumerateViewConfigurationViews(xrInstance, xrSystemId,
                                          XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, viewCount, &viewCount,
                                          viewConfigViews.data());

        uint32_t fmtCount = 0;
        xrEnumerateSwapchainFormats(xrSession, 0, &fmtCount, nullptr);
        std::vector<int64_t> formats(fmtCount);
        xrEnumerateSwapchainFormats(xrSession, fmtCount, &fmtCount, formats.data());

        chosenSwapchainFormat = GL_SRGB8_ALPHA8;
        bool foundSrgb = false;
        for (int64_t f : formats) {
            if (f == GL_SRGB8_ALPHA8) { foundSrgb = true; break; }
        }
        if (!foundSrgb && !formats.empty()) chosenSwapchainFormat = formats[0];

        float initialScale = 1.0f;
        {
            std::lock_guard<std::mutex> lk(therapyMutex);
            initialScale = therapy.xrRenderScale;
        }
        if (!CreateSwapchains(initialScale)) {
            LOGW("Scaled swapchain creation failed, falling back to 1.0x");
            if (!CreateSwapchains(1.0f)) {
                return false;
            }
        }

        InitActions();
        LOGI("OpenXR initialized successfully! Views: %zu (%dx%d, %.2fx)",
             swapchains.size(), swapchains[0].width, swapchains[0].height, currentSwapchainScale);
        return true;
    }

    void DestroySwapchains() {
        for (auto& sc : swapchains) {
            if (sc.fbo) glDeleteFramebuffers(1, &sc.fbo);
            if (sc.depthRbo) glDeleteRenderbuffers(1, &sc.depthRbo);
            if (sc.handle != XR_NULL_HANDLE) xrDestroySwapchain(sc.handle);
        }
        swapchains.clear();
    }

    bool CreateSwapchains(float renderScale) {
        DestroySwapchains();
        const uint32_t viewCount = static_cast<uint32_t>(viewConfigViews.size());
        if (viewCount == 0) return false;

        const float clampedScale = std::max(0.8f, std::min(renderScale, 1.5f));
        swapchains.resize(viewCount);

        for (uint32_t i = 0; i < viewCount; ++i) {
            uint32_t targetW = static_cast<uint32_t>(
                std::lround(viewConfigViews[i].recommendedImageRectWidth * clampedScale)
            );
            uint32_t targetH = static_cast<uint32_t>(
                std::lround(viewConfigViews[i].recommendedImageRectHeight * clampedScale)
            );
            if (viewConfigViews[i].maxImageRectWidth > 0) {
                targetW = std::min(targetW, viewConfigViews[i].maxImageRectWidth);
            }
            if (viewConfigViews[i].maxImageRectHeight > 0) {
                targetH = std::min(targetH, viewConfigViews[i].maxImageRectHeight);
            }
            // Align down to multiple of 4 for optimal Adreno GPU tiling
            targetW = std::max<uint32_t>(64u, targetW & ~3u);
            targetH = std::max<uint32_t>(64u, targetH & ~3u);

            XrSwapchainCreateInfo scInfo{XR_TYPE_SWAPCHAIN_CREATE_INFO};
            scInfo.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_SAMPLED_BIT;
            scInfo.format = chosenSwapchainFormat;
            scInfo.sampleCount = 1;
            scInfo.width = targetW;
            scInfo.height = targetH;
            scInfo.faceCount = 1;
            scInfo.arraySize = 1;
            scInfo.mipCount = 1;

            XrResult res = xrCreateSwapchain(xrSession, &scInfo, &swapchains[i].handle);
            if (XR_FAILED(res)) {
                LOGE("xrCreateSwapchain failed (%ux%u): %d", targetW, targetH, res);
                DestroySwapchains();
                return false;
            }
            swapchains[i].width = static_cast<int32_t>(scInfo.width);
            swapchains[i].height = static_cast<int32_t>(scInfo.height);

            uint32_t imgCount = 0;
            xrEnumerateSwapchainImages(swapchains[i].handle, 0, &imgCount, nullptr);
            swapchains[i].images.resize(imgCount, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
            xrEnumerateSwapchainImages(swapchains[i].handle, imgCount, &imgCount,
                                       reinterpret_cast<XrSwapchainImageBaseHeader*>(swapchains[i].images.data()));

            glGenFramebuffers(1, &swapchains[i].fbo);
            glGenRenderbuffers(1, &swapchains[i].depthRbo);
            glBindRenderbuffer(GL_RENDERBUFFER, swapchains[i].depthRbo);
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, swapchains[i].width, swapchains[i].height);
            glBindRenderbuffer(GL_RENDERBUFFER, 0);
        }

        currentSwapchainScale = clampedScale;
        LOGI("Created OpenXR swapchains (%.2fx): %dx%d per eye",
             currentSwapchainScale, swapchains[0].width, swapchains[0].height);
        return true;
    }

    void InitActions() {
        XrActionSetCreateInfo asInfo{XR_TYPE_ACTION_SET_CREATE_INFO};
        std::strcpy(asInfo.actionSetName, "gameplay");
        std::strcpy(asInfo.localizedActionSetName, "Browser Controls");
        xrCreateActionSet(xrInstance, &asInfo, &actionSet);

        xrStringToPath(xrInstance, "/user/hand/left", &handPaths[0]);
        xrStringToPath(xrInstance, "/user/hand/right", &handPaths[1]);

        auto createAction = [&](const char* name, XrActionType type, bool subPaths, XrAction& out) {
            XrActionCreateInfo info{XR_TYPE_ACTION_CREATE_INFO};
            info.actionType = type;
            std::strcpy(info.actionName, name);
            std::strcpy(info.localizedActionName, name);
            if (subPaths) {
                info.countSubactionPaths = 2;
                info.subactionPaths = handPaths;
            }
            xrCreateAction(actionSet, &info, &out);
        };

        createAction("aim_pose", XR_ACTION_TYPE_POSE_INPUT, true, aimPoseAction);
        createAction("trigger", XR_ACTION_TYPE_FLOAT_INPUT, true, triggerAction);
        createAction("thumbstick", XR_ACTION_TYPE_VECTOR2F_INPUT, true, thumbstickAction);
        createAction("thumbstick_click", XR_ACTION_TYPE_BOOLEAN_INPUT, true, thumbstickClickAction);
        createAction("b_click", XR_ACTION_TYPE_BOOLEAN_INPUT, false, bClickAction);
        createAction("y_click", XR_ACTION_TYPE_BOOLEAN_INPUT, false, yClickAction);
        createAction("a_click", XR_ACTION_TYPE_BOOLEAN_INPUT, false, aClickAction);

        XrPath profilePath;
        xrStringToPath(xrInstance, "/interaction_profiles/oculus/touch_controller", &profilePath);

        auto bind = [&](XrAction act, const char* pathStr) {
            XrPath p;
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
        xrSuggestInteractionProfileBindings(xrInstance, &suggested);

        XrSessionActionSetsAttachInfo attachInfo{XR_TYPE_SESSION_ACTION_SETS_ATTACH_INFO};
        attachInfo.countActionSets = 1;
        attachInfo.actionSets = &actionSet;
        xrAttachSessionActionSets(xrSession, &attachInfo);

        for (int i = 0; i < 2; ++i) {
            XrActionSpaceCreateInfo spaceInfo{XR_TYPE_ACTION_SPACE_CREATE_INFO};
            spaceInfo.action = aimPoseAction;
            spaceInfo.subactionPath = handPaths[i];
            spaceInfo.poseInActionSpace = {{0, 0, 0, 1}, {0, 0, 0}};
            xrCreateActionSpace(xrSession, &spaceInfo, &aimSpaces[i]);
        }
    }

    void PollEvents() {
        XrEventDataBuffer event{XR_TYPE_EVENT_DATA_BUFFER};
        while (xrPollEvent(xrInstance, &event) == XR_SUCCESS) {
            if (event.type == XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED) {
                auto* sc = reinterpret_cast<XrEventDataSessionStateChanged*>(&event);
                sessionState = sc->state;
                LOGI("OpenXR session state -> %d", sessionState);
                if (sessionState == XR_SESSION_STATE_READY) {
                    XrSessionBeginInfo beginInfo{XR_TYPE_SESSION_BEGIN_INFO};
                    beginInfo.primaryViewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
                    if (XR_SUCCEEDED(xrBeginSession(xrSession, &beginInfo))) {
                        sessionRunning = true;
                    }
                } else if (sessionState == XR_SESSION_STATE_STOPPING) {
                    sessionRunning = false;
                    xrEndSession(xrSession);
                } else if (sessionState == XR_SESSION_STATE_EXITING ||
                           sessionState == XR_SESSION_STATE_LOSS_PENDING) {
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
            bool newVis = !controlPanelVisible.load();
            controlPanelVisible.store(newVis);
            env->CallVoidMethod(activityGlobalRef, midOnControlPanelToggled, static_cast<jboolean>(newVis));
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

        // Per-hand raycast & interaction (prioritize right hand second so right cursor wins if both point)
        for (int i = 0; i < 2; ++i) {
            lasers[i].valid = false;

            // Thumbstick click also toggles control panel (AmblyoBye convention)
            XrActionStateBoolean tsClick{XR_TYPE_ACTION_STATE_BOOLEAN};
            getInfo.action = thumbstickClickAction;
            getInfo.subactionPath = handPaths[i];
            xrGetActionStateBoolean(xrSession, &getInfo, &tsClick);
            if (tsClick.isActive && tsClick.changedSinceLastSync && tsClick.currentState) {
                bool newVis = !controlPanelVisible.load();
                controlPanelVisible.store(newVis);
                env->CallVoidMethod(activityGlobalRef, midOnControlPanelToggled, static_cast<jboolean>(newVis));
            }

            XrSpaceLocation aimLoc{XR_TYPE_SPACE_LOCATION};
            if (XR_FAILED(xrLocateSpace(aimSpaces[i], appSpace, displayTime, &aimLoc))) continue;
            if (!(aimLoc.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT) ||
                !(aimLoc.locationFlags & XR_SPACE_LOCATION_ORIENTATION_VALID_BIT)) continue;

            xrmath::Vec3 rayOrigin{aimLoc.pose.position.x, aimLoc.pose.position.y, aimLoc.pose.position.z};
            xrmath::Vec3 rayDir = xrmath::Normalize(xrmath::RotateByQuat(aimLoc.pose.orientation, {0.0f, 0.0f, -1.0f}));

            xrmath::QuadHit hitB = xrmath::RayIntersectQuad(rayOrigin, rayDir, bCenter, bRight, bUp, bW, bH);
            xrmath::QuadHit hitC;
            if (controlPanelVisible.load()) {
                hitC = xrmath::RayIntersectQuad(rayOrigin, rayDir, cCenter, cRight, cUp, cW, cH);
            }

            int target = -1;
            xrmath::QuadHit bestHit;
            if (hitC.hit && (!hitB.hit || hitC.t < hitB.t)) {
                target = 1;
                bestHit = hitC;
                controlCursor = {bestHit.normX, bestHit.normY};
            } else if (hitB.hit) {
                target = 0;
                bestHit = hitB;
                browserCursor = {bestHit.normX, bestHit.normY};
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

            if (nowDown && !handStates[i].triggerDown) {
                if (target >= 0) {
                    handStates[i].triggerDown = true;
                    handStates[i].activeTarget = target;
                    env->CallVoidMethod(activityGlobalRef, midOnPointerEvent, target, 0, bestHit.normX, bestHit.normY);
                }
            } else if (nowDown && handStates[i].triggerDown) {
                if (bestHit.hit && target == handStates[i].activeTarget) {
                    env->CallVoidMethod(activityGlobalRef, midOnPointerEvent, target, 1, bestHit.normX, bestHit.normY);
                }
            } else if (!nowDown && handStates[i].triggerDown) {
                int relTarget = handStates[i].activeTarget;
                handStates[i].triggerDown = false;
                handStates[i].activeTarget = -1;
                env->CallVoidMethod(activityGlobalRef, midOnPointerEvent, relTarget, 2,
                                    bestHit.hit ? bestHit.normX : 0.5f,
                                    bestHit.hit ? bestHit.normY : 0.5f);
            } else if (bestHit.hit && target >= 0) {
                env->CallVoidMethod(activityGlobalRef, midOnPointerEvent, target, 3, bestHit.normX, bestHit.normY);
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
                }
            }
        }
    }

    void RenderFrame(JNIEnv* env) {
        if (swapchainRebuildRequested.exchange(false)) {
            float targetScale = 1.0f;
            {
                std::lock_guard<std::mutex> lk(therapyMutex);
                targetScale = therapy.xrRenderScale;
            }
            if (std::fabs(targetScale - currentSwapchainScale) > 0.01f) {
                if (!CreateSwapchains(targetScale)) {
                    LOGW("Dynamic swapchain rebuild failed (%.2fx), restoring 1.0x", targetScale);
                    CreateSwapchains(1.0f);
                }
            }
        }
        if (swapchains.empty()) return;

        XrFrameWaitInfo waitInfo{XR_TYPE_FRAME_WAIT_INFO};
        XrFrameState frameState{XR_TYPE_FRAME_STATE};
        if (XR_FAILED(xrWaitFrame(xrSession, &waitInfo, &frameState))) return;

        XrFrameBeginInfo beginInfo{XR_TYPE_FRAME_BEGIN_INFO};
        if (XR_FAILED(xrBeginFrame(xrSession, &beginInfo))) return;

        TherapyState curTherapy;
        {
            std::lock_guard<std::mutex> lk(therapyMutex);
            curTherapy = therapy;
        }

        // Update blob offset on timer (AmblyoBye RunBlobChangeTimer)
        auto now = std::chrono::steady_clock::now();
        float elapsedSec = std::chrono::duration<float>(now - lastBlobShift).count();
        if (elapsedSec >= curTherapy.blobTimerSec) {
            lastBlobShift = now;
            std::uniform_real_distribution<float> dist(-200.0f, 200.0f);
            blobOffsetX = dist(rng);
            blobOffsetY = dist(rng);
        }

        // Pull latest WebView / Control Panel frames into GL external textures
        env->CallVoidMethod(activityGlobalRef, midUpdateSurfaceTextures);

        std::vector<XrCompositionLayerBaseHeader*> layers;
        XrCompositionLayerProjection projLayer{XR_TYPE_COMPOSITION_LAYER_PROJECTION};
        std::vector<XrCompositionLayerProjectionView> projViews(swapchains.size(), {XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW});

        if (frameState.shouldRender) {
            UpdateScreenPlacement(frameState.predictedDisplayTime);
            ProcessInput(env, frameState.predictedDisplayTime, curTherapy.screenWidthMeters);

            XrViewLocateInfo locateInfo{XR_TYPE_VIEW_LOCATE_INFO};
            locateInfo.viewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
            locateInfo.displayTime = frameState.predictedDisplayTime;
            locateInfo.space = appSpace;

            XrViewState viewState{XR_TYPE_VIEW_STATE};
            uint32_t viewCount = static_cast<uint32_t>(swapchains.size());
            std::vector<XrView> views(viewCount, {XR_TYPE_VIEW});
            xrLocateViews(xrSession, &locateInfo, &viewState, viewCount, &viewCount, views.data());

            xrmath::Vec3 bCenter, bRight, bUp, cCenter, cRight, cUp;
            float bW, bH, cW, cH;
            ComputeQuadGeometries(curTherapy.screenWidthMeters, bCenter, bRight, bUp, bW, bH, cCenter, cRight, cUp, cW, cH);

            xrmath::Mat4 browserModel = xrmath::CreateQuadModel(bCenter, bRight, bUp, bW, bH);
            xrmath::Mat4 controlModel = xrmath::CreateQuadModel(cCenter, cRight, cUp, cW, cH);

            for (uint32_t eye = 0; eye < viewCount; ++eye) {
                uint32_t imgIdx = 0;
                XrSwapchainImageAcquireInfo acqInfo{XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO};
                xrAcquireSwapchainImage(swapchains[eye].handle, &acqInfo, &imgIdx);

                XrSwapchainImageWaitInfo waitImg{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
                waitImg.timeout = XR_INFINITE_DURATION;
                xrWaitSwapchainImage(swapchains[eye].handle, &waitImg);

                glBindFramebuffer(GL_FRAMEBUFFER, swapchains[eye].fbo);
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D,
                                       swapchains[eye].images[imgIdx].image, 0);
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER,
                                          swapchains[eye].depthRbo);

                glViewport(0, 0, swapchains[eye].width, swapchains[eye].height);
                glEnable(GL_DEPTH_TEST);
                glEnable(GL_BLEND);
                glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

                // Relaxing dark cinema background
                glClearColor(0.03f, 0.04f, 0.06f, 1.0f);
                glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

                xrmath::Mat4 proj = xrmath::CreateProjectionFov(views[eye].fov, 0.05f, 100.0f);
                xrmath::Mat4 view = xrmath::InvertRigid(xrmath::FromPose(views[eye].pose));
                xrmath::Mat4 vp = xrmath::Multiply(proj, view);

                // 1. Draw Browser Cinema Screen with AmblyoBye Dichoptic Shader
                {
                    xrmath::Mat4 mvp = xrmath::Multiply(vp, browserModel);
                    glUseProgram(dichopticProg);
                    glUniformMatrix4fv(glGetUniformLocation(dichopticProg, "uMvp"), 1, GL_FALSE, mvp.m);
                    glUniform1i(glGetUniformLocation(dichopticProg, "uEyeIndex"), static_cast<GLint>(eye));
                    glUniform1f(glGetUniformLocation(dichopticProg, "uTherapyEnabled"), curTherapy.enabled ? 1.0f : 0.0f);
                    glUniform1f(glGetUniformLocation(dichopticProg, "uEyeBias"), curTherapy.eyeBias);
                    glUniform1f(glGetUniformLocation(dichopticProg, "uBlobScale"), curTherapy.blobScale);
                    glUniform1f(glGetUniformLocation(dichopticProg, "uBlobGray"), curTherapy.blobGray);
                    glUniform2f(glGetUniformLocation(dichopticProg, "uBlobOffset"), blobOffsetX, blobOffsetY);
                    glUniform1f(glGetUniformLocation(dichopticProg, "uBlobSoftness"), curTherapy.blobSoftness);
                    glUniform2f(glGetUniformLocation(dichopticProg, "uCursorUv"), browserCursor.x, browserCursor.y);
                    glUniform2f(glGetUniformLocation(dichopticProg, "uBrowserTexSize"),
                                curTherapy.browserTexWidth, curTherapy.browserTexHeight);

                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_EXTERNAL_OES, browserTexId);
                    glUniform1i(glGetUniformLocation(dichopticProg, "uTex"), 0);

                    glBindVertexArray(quadVao);
                    glDrawArrays(GL_TRIANGLES, 0, 6);
                }

                // 2. Draw Control Panel (clean non-dichoptic shader)
                if (controlPanelVisible.load()) {
                    xrmath::Mat4 mvp = xrmath::Multiply(vp, controlModel);
                    glUseProgram(controlProg);
                    glUniformMatrix4fv(glGetUniformLocation(controlProg, "uMvp"), 1, GL_FALSE, mvp.m);
                    glUniform2f(glGetUniformLocation(controlProg, "uCursorUv"), controlCursor.x, controlCursor.y);

                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_EXTERNAL_OES, controlTexId);
                    glUniform1i(glGetUniformLocation(controlProg, "uTex"), 0);

                    glBindVertexArray(quadVao);
                    glDrawArrays(GL_TRIANGLES, 0, 6);
                }

                // 3. Draw Controller Laser Beams
                glUseProgram(solidProg);
                glUniformMatrix4fv(glGetUniformLocation(solidProg, "uMvp"), 1, GL_FALSE, vp.m);
                glUniform4f(glGetUniformLocation(solidProg, "uColor"), 0.22f, 0.74f, 0.97f, 0.85f);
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

            projLayer.space = appSpace;
            projLayer.viewCount = viewCount;
            projLayer.views = projViews.data();
            layers.push_back(reinterpret_cast<XrCompositionLayerBaseHeader*>(&projLayer));
        }

        XrFrameEndInfo endInfo{XR_TYPE_FRAME_END_INFO};
        endInfo.displayTime = frameState.predictedDisplayTime;
        endInfo.environmentBlendMode = XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
        endInfo.layerCount = static_cast<uint32_t>(layers.size());
        endInfo.layers = layers.data();
        xrEndFrame(xrSession, &endInfo);
    }

    void Cleanup() {
        DestroySwapchains();

        if (browserTexId) glDeleteTextures(1, &browserTexId);
        if (controlTexId) glDeleteTextures(1, &controlTexId);
        if (dichopticProg) glDeleteProgram(dichopticProg);
        if (controlProg) glDeleteProgram(controlProg);
        if (solidProg) glDeleteProgram(solidProg);
        if (quadVao) glDeleteVertexArrays(1, &quadVao);
        if (quadVbo) glDeleteBuffers(1, &quadVbo);
        if (lineVao) glDeleteVertexArrays(1, &lineVao);
        if (lineVbo) glDeleteBuffers(1, &lineVbo);

        for (int i = 0; i < 2; ++i) {
            if (aimSpaces[i] != XR_NULL_HANDLE) xrDestroySpace(aimSpaces[i]);
        }
        if (actionSet != XR_NULL_HANDLE) xrDestroyActionSet(actionSet);
        if (appSpace != XR_NULL_HANDLE) xrDestroySpace(appSpace);
        if (viewSpace != XR_NULL_HANDLE) xrDestroySpace(viewSpace);
        if (xrSession != XR_NULL_HANDLE) xrDestroySession(xrSession);
        if (xrInstance != XR_NULL_HANDLE) xrDestroyInstance(xrInstance);

        if (eglDisplay != EGL_NO_DISPLAY) {
            eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (eglSurface != EGL_NO_SURFACE) eglDestroySurface(eglDisplay, eglSurface);
            if (eglContext != EGL_NO_CONTEXT) eglDestroyContext(eglDisplay, eglContext);
            eglTerminate(eglDisplay);
        }
    }

    void ThreadMain() {
        JNIEnv* env = nullptr;
        if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            LOGE("AttachCurrentThread failed");
            return;
        }

        if (!InitEGL()) {
            LOGE("InitEGL failed");
            vm->DetachCurrentThread();
            return;
        }

        if (!InitOpenXR()) {
            LOGE("InitOpenXR failed");
            Cleanup();
            vm->DetachCurrentThread();
            return;
        }

        InitGLResources(env);

        while (running.load()) {
            PollEvents();
            if (sessionRunning) {
                RenderFrame(env);
            } else {
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
            }
        }

        Cleanup();
        vm->DetachCurrentThread();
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
    gEngine.therapy.eyeBias = eyeBias;
    gEngine.therapy.blobScale = blobScale;
    gEngine.therapy.blobGray = blobGray / 255.0f;
    gEngine.therapy.blobTimerSec = blobTimerSec;
    gEngine.therapy.blobSoftness = blobSoftness;
    gEngine.therapy.screenWidthMeters = screenWidthMeters;
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeUpdateResolutionConfig(
    JNIEnv*, jobject,
    jint browserTexWidth,
    jint browserTexHeight,
    jfloat xrRenderScale
) {
    bool needRebuild = false;
    {
        std::lock_guard<std::mutex> lk(gEngine.therapyMutex);
        gEngine.therapy.browserTexWidth = static_cast<float>(browserTexWidth);
        gEngine.therapy.browserTexHeight = static_cast<float>(browserTexHeight);
        if (std::fabs(gEngine.therapy.xrRenderScale - xrRenderScale) > 0.01f) {
            gEngine.therapy.xrRenderScale = xrRenderScale;
            needRebuild = true;
        }
    }
    if (needRebuild) {
        gEngine.swapchainRebuildRequested.store(true);
    }
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeSetControlPanelVisible(JNIEnv*, jobject, jboolean visible) {
    gEngine.controlPanelVisible.store(visible == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_amblyobye_browser_NativeBridge_nativeRecenterScreen(JNIEnv*, jobject) {
    gEngine.recenterRequested.store(true);
}

} // extern "C"
