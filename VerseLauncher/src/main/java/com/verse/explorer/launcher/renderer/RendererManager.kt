package com.verse.explorer.launcher.renderer

import android.content.Context
import android.util.Log
import java.io.File

object RendererManager {

    private const val TAG = "RendererManager"

    const val ID_GL4ES = "gl4es"
    const val ID_NGGL4ES = "nggl4es"
    const val ID_ZINK = "zink"
    const val ID_FREEDRENO = "freedreno"
    const val ID_VIRGL = "virgl"
    const val ID_VGPU = "vgpu"
    const val ID_MOBILEGLUES = "mobileglues"

    data class RendererConfig(
        val displayName: String,
        val id: String,
        val glName: String,
        val eglName: String,
        val pojavRenderer: String,
        val envVars: Map<String, String?>,
        val requiredLibs: List<String>,
        val minMcVersion: String = "",
        val maxMcVersion: String = "",
        /** 展示用的最高支持版本；为空时与 maxMcVersion 相同（判定上限与展示口径可分离） */
        val displayMaxMcVersion: String = "",
        /** 插件渲染器的 native 库目录；内置渲染器为空 */
        val nativeLibDir: String = "",
        /** 插件包名；非空表示来自渲染器插件 */
        val pluginPackage: String = "",
        /** 插件应用显示名（用于界面标注来源） */
        val pluginAppName: String = "",
        /** 需要预先 dlopen 的插件内库文件名 */
        val dlopenLibs: List<String> = emptyList()
    ) {
        /**
         * 下拉列表展示用标签：插件标注来源，并带上该渲染器声明的最高支持版本
         * （渲染器元数据里的 maxMCVer，与 FCL 渲染器列表的「支持版本」同源）。
         */
        fun displayLabel(): String {
            val base = if (pluginPackage.isNotEmpty()) "$displayName（插件）" else displayName
            val shown = displayMaxMcVersion.ifBlank { maxMcVersion }
            return if (shown.isNotBlank()) "$base · 最高支持 $shown" else base
        }
    }

    val GL4ES = RendererConfig(
        displayName = "Holy-GL4ES",
        id = ID_GL4ES,
        glName = "libgl4es_114.so",
        eglName = "libEGL.so",
        pojavRenderer = "opengles2",
        envVars = mapOf(
            "POJAV_RENDERER" to "opengles2",
            "LIBGL_ES" to "2",
            "LIBGL_MIPMAP" to "3",
            "LIBGL_NORMALIZE" to "1",
            "LIBGL_NOINTOVLHACK" to "1",
            "LIBGL_NOERROR" to "1",
            "LIBGL_NAME" to "libgl4es_114.so",
            "LIBEGL_NAME" to "libEGL.so"
        ),
        requiredLibs = listOf("libgl4es_114.so"),
        minMcVersion = "",
        maxMcVersion = "1.21.4"
    )

    // NGGL4ES：eglName="libEGL.so"（系统 Mali EGL），glName="libng_gl4es.so"。
    // 环境变量：LIBGL_USE_MC_COLOR=1, LIBGL_GL=31, LIBGL_ES=3, LIBGL_NORMALIZE=1, LIBGL_NOERROR=1,
    //           LIBGL_NAME=libng_gl4es.so, LIBEGL_NAME=libEGL.so,
    //           POJAVEXEC_EGL=eglName=libEGL.so, POJAV_RENDERER=opengles3, DLOPEN=libspirv-cross-c-shared.so。
    // 之前误用 ANGLE（libEGL_angle.so + libGLESv2_angle.so）作为 EGL/GLES，与系统 Mali 驱动不同；
    // libng_gl4es.so 必须使用较新构建，旧构建存在水面贴图错乱与滑动卡顿问题。
    val NGGL4ES = RendererConfig(
        displayName = "NGGL4ES/Krypton Wrapper",
        id = ID_NGGL4ES,
        glName = "libng_gl4es.so",
        eglName = "libEGL.so",
        pojavRenderer = "opengles3",
        envVars = mapOf(
            "POJAV_RENDERER" to "opengles3",
            "LIBGL_USE_MC_COLOR" to "1",
            "DLOPEN" to "libspirv-cross-c-shared.so",
            "LIBGL_GL" to "31",
            "LIBGL_ES" to "3",
            "LIBGL_NORMALIZE" to "1",
            "LIBGL_NOINTOVLHACK" to "1",
            "LIBGL_NOERROR" to "1",
            "POJAVEXEC_EGL" to "libEGL.so",
            "LIBGL_NAME" to "libng_gl4es.so",
            "LIBEGL_NAME" to "libEGL.so"
        ),
        requiredLibs = listOf("libng_gl4es.so", "libspirv-cross-c-shared.so"),
        minMcVersion = "",
        // 判定上限与展示口径分离：最高支持到 26.3-snapshot-3，界面展示 26.2。
        maxMcVersion = "26.3-snapshot-3",
        displayMaxMcVersion = "26.2"
    )

    val ZINK = RendererConfig(
        displayName = "Zink",
        id = ID_ZINK,
        glName = "libglxshim.so",
        eglName = "libEGL_mesa.so",
        pojavRenderer = "opengles3_desktopgl_zink_kopper",
        envVars = mapOf(
            "POJAV_RENDERER" to "opengles3_desktopgl_zink_kopper",
            "LIBGL_ES" to "3",
            "POJAVEXEC_EGL" to "libEGL_mesa.so",
            "MESA_GLSL_CACHE_DIR" to "",
            "MESA_GL_VERSION_OVERRIDE" to "4.6",
            "MESA_GLSL_VERSION_OVERRIDE" to "460",
            "force_glsl_extensions_warn" to "true",
            "allow_higher_compat_version" to "true",
            "allow_glsl_extension_directive_midshader" to "true",
            "MESA_LOADER_DRIVER_OVERRIDE" to "zink",
            "VTEST_SOCKET_NAME" to "",
            "LIBGL_NAME" to "libglxshim.so",
            "LIBEGL_NAME" to "libEGL_mesa.so"
        ),
        requiredLibs = listOf("libglxshim.so", "libEGL_mesa.so", "libcutils.so", "libglapi.so", "libzink_dri.so"),
        minMcVersion = "",
        maxMcVersion = "26.3-snapshot-3",
        displayMaxMcVersion = "26.2"
    )

    val FREEDRENO = RendererConfig(
        displayName = "Freedreno",
        id = ID_FREEDRENO,
        glName = "libOSMesa_8.so",
        eglName = "libEGL.so",
        pojavRenderer = "gallium_freedreno",
        envVars = mapOf(
            "POJAV_RENDERER" to "gallium_freedreno",
            "MESA_LOADER_DRIVER_OVERRIDE" to "zink",
            "MESA_GLSL_CACHE_DIR" to "",
            "MESA_GL_VERSION_OVERRIDE" to "4.6",
            "MESA_GLSL_VERSION_OVERRIDE" to "460",
            "force_glsl_extensions_warn" to "true",
            "allow_higher_compat_version" to "true",
            "allow_glsl_extension_directive_midshader" to "true",
            "VTEST_SOCKET_NAME" to "",
            "LIBGL_NAME" to "libOSMesa_8.so",
            "LIBEGL_NAME" to "libEGL.so"
        ),
        requiredLibs = listOf("libOSMesa_8.so", "libvulkan_freedreno.so"),
        minMcVersion = "",
        maxMcVersion = "26.3-snapshot-3",
        displayMaxMcVersion = "26.2"
    )

    val VIRGL = RendererConfig(
        displayName = "VirGL",
        id = ID_VIRGL,
        glName = "libOSMesa_81.so",
        eglName = "libEGL.so",
        pojavRenderer = "gallium_virgl",
        envVars = mapOf(
            "POJAV_RENDERER" to "gallium_virgl",
            "OSMESA_NO_FLUSH_FRONTBUFFER" to "1",
            "MESA_LOADER_DRIVER_OVERRIDE" to "zink",
            "MESA_GLSL_CACHE_DIR" to "",
            "MESA_GL_VERSION_OVERRIDE" to "4.3",
            "MESA_GLSL_VERSION_OVERRIDE" to "430",
            "force_glsl_extensions_warn" to "true",
            "allow_higher_compat_version" to "true",
            "allow_glsl_extension_directive_midshader" to "true",
            "VTEST_SOCKET_NAME" to "",
            "LIBGL_NAME" to "libOSMesa_81.so",
            "LIBEGL_NAME" to "libEGL.so"
        ),
        requiredLibs = listOf("libOSMesa_81.so"),
        minMcVersion = "",
        maxMcVersion = "26.3-snapshot-3",
        displayMaxMcVersion = "26.2"
    )

    val VGPU = RendererConfig(
        displayName = "VGPU",
        id = ID_VGPU,
        glName = "libvgpu.so",
        eglName = "libEGL.so",
        pojavRenderer = "opengles2_vgpu",
        envVars = mapOf(
            "POJAV_RENDERER" to "opengles2_vgpu",
            "LIBGL_ES" to "2",
            "LIBGL_MIPMAP" to "3",
            "LIBGL_NORMALIZE" to "1",
            "LIBGL_NOINTOVLHACK" to "1",
            "LIBGL_NOERROR" to "1",
            "LIBGL_NAME" to "libvgpu.so",
            "LIBEGL_NAME" to "libEGL.so"
        ),
        requiredLibs = listOf("libvgpu.so"),
        minMcVersion = "",
        maxMcVersion = "1.16.5"
    )

    // MobileGlues：内置的 GL→Vulkan 实现，EGL 与 GL 都是同一个 .so；
    // 驱动参数在 config.json（MG_DIR_PATH 下），由「渲染器配置」按用户选择写入。
    // 不设 maxMcVersion：官方已去掉版本上限判断，由驱动自身的能力协商决定。
    val MOBILEGLUES = RendererConfig(
        displayName = "MobileGlues",
        id = ID_MOBILEGLUES,
        glName = "libmobileglues.so",
        eglName = "libmobileglues.so",
        pojavRenderer = "opengles3",
        envVars = mapOf(
            "POJAV_RENDERER" to "opengles3",
            "POJAVEXEC_EGL" to "libmobileglues.so",
            "LIBGL_ES" to "3",
            "LIBGL_EGL" to "libmobileglues.so",
            "LIBGL_NAME" to "libmobileglues.so"
        ),
        requiredLibs = listOf("libmobileglues.so"),
        minMcVersion = "",
        maxMcVersion = ""
    )

    // 其它第三方渲染器（插件形式安装）统一由 RendererPluginManager 识别。
    private val allRenderers: List<RendererConfig> = listOf(
        GL4ES,
        NGGL4ES,
        ZINK,
        FREEDRENO,
        VIRGL,
        VGPU,
        MOBILEGLUES
    )

    fun allRenderers(): List<RendererConfig> = allRenderers

    fun availableRenderers(context: Context): List<RendererConfig> {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val builtins = allRenderers.filter { areRequiredLibsPresent(nativeLibDir, it) }
        return builtins + RendererPluginManager.ensureLoaded(context)
    }

    fun getRendererById(id: String): RendererConfig? {
        return allRenderers.find { it.id.equals(id, ignoreCase = true) }
            ?: RendererPluginManager.find(id)
    }

    /** 先确保插件已扫描，再按标识查找（启动前与设置页使用） */
    fun getRendererById(context: Context, id: String): RendererConfig? {
        RendererPluginManager.ensureLoaded(context)
        return getRendererById(id)
    }

    fun getDefaultRenderer(): RendererConfig = GL4ES

    fun areRequiredLibsPresent(nativeLibDir: String, renderer: RendererConfig): Boolean {
        if (renderer.pluginPackage.isNotEmpty()) {
            val pluginDir = renderer.nativeLibDir.ifEmpty { nativeLibDir }
            return File(pluginDir, renderer.glName).isFile
        }
        if (renderer.requiredLibs.isEmpty()) return true
        val dir = File(nativeLibDir)
        return renderer.requiredLibs.all { libName ->
            File(dir, libName).exists().also { exists ->
                Log.d(TAG, "Renderer ${renderer.id} lib check: $libName -> $exists")
            }
        }
    }

    fun areRequiredLibsPresent(context: Context, renderer: RendererConfig): Boolean {
        return areRequiredLibsPresent(context.applicationInfo.nativeLibraryDir, renderer)
    }

    fun resolveRendererWithFallback(context: Context, selectedId: String): RendererConfig {
        val selected = getRendererById(context, selectedId) ?: GL4ES
        return if (areRequiredLibsPresent(context, selected)) {
            selected
        } else {
            Log.w(TAG, "Renderer ${selected.displayName} library missing, fallback to GL4ES")
            GL4ES
        }
    }

    /** 插件渲染器构造 FCL Renderer 时的 pojavEnv 列表（DLOPEN 库名由 FCL 侧拼接插件目录） */
    fun toPojavEnvList(renderer: RendererConfig): List<String> {
        val result = mutableListOf<String>()
        val hasRendererKey = renderer.envVars.keys.any { it.equals("POJAV_RENDERER", ignoreCase = true) }
        if (!hasRendererKey && renderer.pojavRenderer.isNotEmpty()) {
            result.add("POJAV_RENDERER=${renderer.pojavRenderer}")
        }
        renderer.envVars.forEach { (key, value) ->
            if (!value.isNullOrEmpty()) result.add("$key=$value")
        }
        if (renderer.envVars.keys.none { it.equals("DLOPEN", ignoreCase = true) } &&
            renderer.dlopenLibs.isNotEmpty()
        ) {
            result.add("DLOPEN=${renderer.dlopenLibs.joinToString(",")}")
        }
        return result
    }

    fun applyRendererEnvironment(
        baseEnv: MutableMap<String, String?>,
        renderer: RendererConfig,
        mesaGlslCacheDir: String? = null,
        vtestSocketName: String? = null
    ) {
        baseEnv["POJAV_RENDERER"] = renderer.pojavRenderer
        renderer.envVars.forEach { (key, value) ->
            when {
                key == "MESA_GLSL_CACHE_DIR" && value.isNullOrEmpty() && !mesaGlslCacheDir.isNullOrEmpty() -> {
                    baseEnv[key] = mesaGlslCacheDir
                }
                key == "VTEST_SOCKET_NAME" && value.isNullOrEmpty() && !vtestSocketName.isNullOrEmpty() -> {
                    baseEnv[key] = vtestSocketName
                }
                !value.isNullOrEmpty() -> {
                    baseEnv[key] = value
                }
            }
        }
    }

    // 旧版兼容方法：GameWindow 仍调用，保留至迁移完成
                }
