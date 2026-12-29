package dev.horizonlab.horizon;

import android.content.Context;
import android.util.Log;
import java.io.File;

/**
 * 把下载到 files/horizon-engine/libhorizon.so 的真实引擎注册进当前进程的 ClassLoader。
 *
 * APK 里的 libhorizon.so 只是装载壳（stub）；NativeActivity 通过它 dlopen 真实引擎，
 * Java 层的 native 方法（SetupActivity.native* / HorizonActivity.native*）则要求真实库
 * 也挂到本进程的 native 库列表里，System.load 同一绝对路径即复用已加载句柄。
 */
public final class EngineLibrary {
    private static final String TAG = "HorizonEngine";
    public static final String REL_PATH = "horizon-engine/libhorizon.so";

    private EngineLibrary() {}

    /** 引擎文件不存在时返回 false；加载失败会记录日志并抛出，避免后续 UnsatisfiedLinkError 难定位 */
    public static synchronized boolean ensureLoaded(Context context) {
        File f = new File(context.getFilesDir(), REL_PATH);
        if (!f.isFile()) return false;
        try {
            System.load(f.getAbsolutePath());
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "load engine failed: " + f, t);
            throw new UnsatisfiedLinkError("Horizon engine load failed: " + t);
        }
    }
}
