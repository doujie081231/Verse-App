// Rust 版引擎（Horizon）的装载壳：APK 里只带这一个极小的 libhorizon.so，
// 真正的 145MB 引擎由应用下载到 files/horizon-engine/libhorizon.so 后在这里 dlopen。
//
// 系统 NativeActivity 通过 meta-data android.app.lib_name=horizon 加载本库并调用
// ANativeActivity_onCreate；本壳转去加载下载好的真实引擎，把 ANativeActivity 原样交给它，
// 之后所有窗口/输入/生命周期回调仍由真实引擎照常接管，对引擎完全透明。
#include <android/log.h>
#include <android/native_activity.h>
#include <dlfcn.h>
#include <stdio.h>
#include <unistd.h>

#ifndef RTLD_DEEPBIND
#define RTLD_DEEPBIND 0x8
#endif

#define TAG "HorizonLoader"
#define ENGINE_REL "horizon-engine/libhorizon.so"

typedef void (*CreateFn)(ANativeActivity *, void *, size_t);

static void *g_handle = NULL;
static CreateFn g_create = NULL;

__attribute__((visibility("default")))
void ANativeActivity_onCreate(ANativeActivity *activity, void *savedState, size_t savedStateSize) {
    if (!g_create) {
        const char *base = (activity && activity->internalDataPath) ? activity->internalDataPath : "";
        char path[4096];
        // internalDataPath 在不同 Android 版本上是 files 目录或应用数据目录，两个位置都试
        snprintf(path, sizeof(path), "%s/" ENGINE_REL, base);
        if (access(path, R_OK) != 0) {
            snprintf(path, sizeof(path), "%s/files/" ENGINE_REL, base);
        }
        if (access(path, R_OK) != 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "engine missing: %s/%s", base, ENGINE_REL);
            return;
        }
        void *handle = dlopen(path, RTLD_NOW | RTLD_LOCAL | RTLD_DEEPBIND);
        if (!handle) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "dlopen %s failed: %s", path, dlerror());
            return;
        }
        void *sym = dlsym(handle, "ANativeActivity_onCreate");
        if (!sym) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "dlsym ANativeActivity_onCreate failed: %s", dlerror());
            dlclose(handle);
            return;
        }
        g_handle = handle;
        g_create = (CreateFn) sym;
    }
    g_create(activity, savedState, savedStateSize);
}
