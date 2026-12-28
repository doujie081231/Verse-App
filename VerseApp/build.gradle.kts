import com.android.build.api.variant.FilterConfiguration.FilterType.ABI
import com.android.build.gradle.tasks.MergeSourceSetFolders
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val localProperties = Properties().apply {
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.exists()) {
        localPropsFile.inputStream().use { load(it) }
    }
}
// 架构过滤:可通过 -Darch=arm64 或 local.properties 中的 arch=arm64 指定
if (System.getProperty("arch") == null) {
    localProperties.getProperty("arch")?.let { System.setProperty("arch", it) }
}

android {
    namespace = "com.verse.explorer.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.verse.explorer"
        minSdk = 26
        targetSdk = 35
        versionCode = 298
        versionName = "1.8.6-test1"

        // 把打包时选定的目标架构写进 BuildConfig，启动时与设备 ABI 比对，
        // 装错架构的包（例如 arm64 包跑在 32 位设备上）直接进错误页而不是闪退
        val buildArch = System.getProperty("arch", "all")
        buildConfigField("String", "BUILD_ARCH", "\"$buildArch\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    splits {
        val arch = System.getProperty("arch", "all")
        if (arch != "all") {
            abi {
                isEnable = true
                reset()
                when (arch) {
                    "arm" -> include("armeabi-v7a")
                    "arm64" -> include("arm64-v8a")
                    "x86" -> include("x86")
                    "x86_64" -> include("x86_64")
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 发布/真机测试包不可调试：可调试标记会让 Android 16+ 弹出
            // 「可调试应用 / 16 KB 对齐」兼容性警告；崩溃分析仍通过应用内
            // 日志与系统生成的 hs_err 文件完成
            isDebuggable = false
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // 单元测试跑在本地 JVM：android.jar 为桩实现，默认调用抛 "not mocked"。
        // 开启后桩方法返回默认值（0/null/false），使触及 android.util.Log 等的
        // 生产代码可在纯 JVM 测试中运行
        unitTests.isReturnDefaultValues = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // backdrop 2.0.0 的依赖会触发 lifecycle lint 误报,曾导致 lint 检查直接崩溃
    // (IncompatibleClassChangeError: NonNullableMutableLiveDataDetector),因此关闭 lint 检查
    lint {
        checkReleaseBuilds = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // 必须保留解压安装:运行时需要直接访问 nativeLibraryDir 下的 so 文件
        // 1) 渲染器枚举 availableRenderers 依赖 File.exists() 判断(压缩在 APK 内无法判断)
        // 2) NativesDeployer 需要从 nativeLibraryDir 部署动态库到游戏目录(无法读取压缩包)
        jniLibs {
            useLegacyPackaging = true
            // lwjgl 动态库存在多来源重复(lwjgl-glfw-classes.jar + liblwjgl*.so):
            // lwjgl3-natives-release.aar 自带的 lwjgl native 与 jniLibs 中的产物重复,按列表去重
            // rive-android 与 VerseLauncher 各带一份 libc++_shared.so（同一 NDK ABI，仅构建版本差几个字节）
            pickFirsts += listOf("**/liblwjgl*.so", "**/libfreetype.so", "**/libshaderc.so", "**/libc++_shared.so")
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            if (output is com.android.build.api.variant.impl.VariantOutputImpl) {
                val abi = output.getFilter(ABI)?.identifier ?: "all"
                output.outputFileName =
                    "Verse-${android.defaultConfig.versionName}-${variant.buildType}-${abi}.apk"

                val variantName = variant.name.replaceFirstChar { it.uppercaseChar() }
                afterEvaluate {
                    val task =
                        tasks.named("merge${variantName}Assets").get() as MergeSourceSetFolders
                    // 指定 arch 时,把该属性声明为 merge assets 的输入,使 JRE 运行时按架构重新过滤
                    task.inputs.property("verseArch", System.getProperty("arch", "all"))
                    task.doLast {
                        val arch = System.getProperty("arch", "all")
                        val assetsDir = task.outputDir.get().asFile
                        val jreList = listOf("jre8", "jre11", "jre17", "jre21", "jre25")
                        jreList.forEach { jre ->
                            val runtimeDir = File(assetsDir, "app_runtime/java/$jre")
                            runtimeDir.listFiles()?.forEach { file ->
                                if (arch != "all" &&
                                    file.name != "version" &&
                                    !file.name.contains("universal") &&
                                    file.name != "bin-${arch}.tar.xz"
                                ) {
                                    file.delete()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

// MaterialKolor 传递引入的 JB Compose Multiplatform material3 会抬高 androidx material3 的解析版本，
// 强制回 Compose BOM 2025.12.00 锚定的 1.4.0，避免既有 UI 代码（AlertDialog 等 API）漂移
configurations.all {
    resolutionStrategy {
        force("androidx.compose.material3:material3:1.4.0")
        force("androidx.compose.material3:material3-android:1.4.0")
    }
}

tasks.named("preBuild") {
    dependsOn(":VerseLauncher:copyBootstrapJarToAssets")
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar", "*.aar"))))

    implementation(project(":VerseCore"))
    implementation(project(":VerseLibrary"))
    implementation(project(":VerseLauncher"))
    implementation(project(":JvmLauncher"))
    implementation(project(":LayerController"))
    implementation(project(":Terracotta"))
    implementation(project(":CardGrid"))
    implementation(project(":FclCore"))

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    // Apple Liquid Glass(Kyant0/AndroidLiquidGlass Backdrop 2.0.0,Apache 2.0):
    // 液态玻璃渲染依赖(背景+模糊+折射+高光的组合效果)
    implementation("io.github.kyant0:backdrop-android:2.0.0")
    implementation("io.github.kyant0:shapes-android:1.2.0")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // 背景视频播放（ExoPlayer + PlayerView：裁剪铺满、循环、音量调节）
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    // 背景图片支持 GIF 动图（Coil GIF 解码器）
    implementation("io.coil-kt:coil-gif:2.7.0")
    // 自定义取色主题：按种子颜色与配色风格生成完整 Material 配色方案
    // （4.1.1 与本工程 AGP 8.13.2 / Compose BOM 2025.12.00 兼容；5.x 需 AGP 9.1+）
    implementation("com.materialkolor:material-kolor:4.1.1")
    // TouchController 模组控制代理（fifthlight/TouchController，LGPL 3.0）：
    // 通过 Unix 套接字把触摸坐标转发给游戏内模组，由模组绘制并处理虚拟按键
    implementation("top.fifthlight.touchcontroller:proxy-client-android:0.0.5")
    // 页面切换动效库（fornewid/material-motion-compose，Apache 2.0）：
    // Material 动效规范的 Compose 实现（FadeThrough/SharedAxis），用于导航过渡
    implementation("io.github.fornewid:material-motion-compose-core:1.2.1")
    // SVG 渲染支持(用于矢量图标):coil-svg 与 androidsvg 均在运行时解析,无需预转换资源
    implementation("io.coil-kt:coil-svg:2.7.0")
    // ===== UI 动效组件库（先全部接入做效果验证）=====
    // 骨架屏微光
    implementation("com.valentinilk.shimmer:compose-shimmer:1.4.0")
    // 纯 Kotlin 渲染的 Lottie 动效（不依赖原生 lottie）
    implementation("io.github.alexzhirkevich:compottie:2.1.0")
    // 彩带庆祝动效
    implementation("io.github.vinceglb:confettikit:0.8.0")
    // 列表/网格拖拽排序
    implementation("sh.calvin.reorderable:reorderable:3.1.0")
    // Lottie 动效（airbnb/lottie-android 的 Compose 模块）
    implementation("com.airbnb.android:lottie-compose:6.7.1")
    // 动态形状转场（skydoves/Orbital）：遮罩/形状滚动过渡
    implementation("com.github.skydoves:orbital:0.4.0")
    // 气泡提示（skydoves/Balloon）：带箭头与弹性动画的 tooltip
    implementation("com.github.skydoves:balloon-compose:1.6.13")
    // 可分段拖拽 BottomSheet（skydoves/FlexibleBottomSheet）
    implementation("com.github.skydoves:flexible-bottomsheet-material3:0.4.0")
    // 模糊/液态玻璃动效（skydoves/Cloudy）；0.7+ 需 Kotlin 2.4，锁定 0.6.1
    implementation("com.github.skydoves:cloudy:0.6.1")
    // 聚光引导/教练标记（svenjacobs/reveal）；5.x 需 Kotlin 2.4，锁定 4.2.0
    implementation("com.svenjacobs.reveal:reveal-core:4.2.0")
    // 占位加载效果（RevenueCat/placeholder-compose）
    implementation("com.revenuecat.purchases:placeholder:1.0.4")
    // 手势缩放/平移/下拉关闭（usuiat/Zoomable）；2.13+ 需 Kotlin 2.4，锁定 2.12.0
    implementation("net.engawapg.lib:zoomable:2.12.0")
    // 图片缩放/媒体组件（saket/telephoto）
    implementation("me.saket.telephoto:zoomable:1.0.0-alpha02")
    // iOS 风格动效组件：连续圆角 + 玻璃质感（feice11/mochi-compose）
    // 其自带的 backdrop 1.0.6 与项目已用的 backdrop-android 2.0.0 类重复，排除后共用 2.0.0
    implementation("io.github.feice11:mochi-compose:0.8.5") {
        exclude(group = "io.github.kyant0", module = "backdrop")
    }
    // Canvas 粒子物理动效（PiotrPrus/ParticleEmitter）；1.1.0 需 Compose 1.11，锁定 1.0.5
    implementation("io.github.piotrprus:particle-emitter:1.0.5")
    // 动画编排 DSL（sagar-viradiya/koreography）
    implementation("io.github.sagar-viradiya:koreography:0.3.0")
    // 前后对比/过渡（SmartToolFactory/Compose-BeforeAfter，经 JitPack）
    implementation("com.github.SmartToolFactory:Compose-BeforeAfter:1.2.1")
    // Rive 矢量状态动画（muazkadan/Rive-CMP）；0.5+ 需 Kotlin 2.4，锁定 0.4.0
    implementation("dev.muazkadan:rive-cmp:0.4.0")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    // 文件管理器的 ZIP 读写：commons-compress 不支持加密 ZIP，zip4j 补上 AES-256 与密码
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    // Markdown 渲染(与 PC 端一致:Modrinth body 使用 CommonMark 规则)
    implementation("io.noties.markwon:core:4.6.2")
    // 游戏内虚拟操控依赖
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("com.github.Mathias-Boulay:virtual-joystick-android:1.14")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
