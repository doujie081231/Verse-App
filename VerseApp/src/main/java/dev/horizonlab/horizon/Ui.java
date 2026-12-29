package dev.horizonlab.horizon;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.util.Locale;
import java.util.Random;

/**
 * Shared look of the setup and profile screens, in the style of the game's own menus: square
 * stone buttons with a light top edge and a dark bottom edge, dark see-through panels, a pixel
 * font (Monocraft, SIL OFL, bundled in assets/fonts) with a drop shadow, and the title
 * panorama behind everything.
 *
 * Nothing of Mojang's ships in the APK: the panorama is read at run time from the files the
 * player's own game download put in the game folder, and without them a background drawn here
 * (a dirt-like pixel pattern) stands in.
 */
final class Ui {

    /**
     * Full screen for the launcher's windows: the status and navigation bars stay hidden, a swipe
     * from the edge shows them for a moment. Call again when the window regains focus.
     */
    @SuppressWarnings("deprecation")
    static void immersive(android.app.Activity a) {
        android.view.Window w = a.getWindow();
        HorizonActivity.applyCutout(a);
        // Called from onCreate before setContentView: the decor does not exist yet and
        // PhoneWindow.getInsetsController() dereferences it (NullPointerException on Android 16,
        // the launcher closed at start). getDecorView() installs it.
        w.getDecorView();
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(android.view.WindowInsets.Type.systemBars());
            }
        } else {
            w.getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }
    static final int BG = Color.rgb(18, 18, 22);
    static final int CARD = Color.argb(200, 16, 16, 20);
    static final int EDGE = Color.rgb(0, 0, 0);
    static final int GREEN = Color.rgb(85, 255, 85);
    static final int GREEN_DARK = Color.rgb(44, 110, 40);
    static final int TEXT = Color.rgb(255, 255, 255);
    static final int MUTED = Color.rgb(170, 170, 170);
    static final int WARN = Color.rgb(255, 255, 85);
    static final int SHADOW = Color.rgb(40, 40, 40);

    private static Typeface font;

    private Ui() {}

    static boolean ru() {
        return "ru".equals(Locale.getDefault().getLanguage());
    }

    /** 中文文案表：按英文原文映射，未覆盖的条目自动回落英文（上游更新不会因此报错） */
    private static final java.util.Map<String, String> ZH = new java.util.HashMap<>();

    static {
        ZH.put("No access to the Horizon folder", "无法访问 Horizon 文件夹");
        ZH.put("Grant access", "授予权限");
        ZH.put("App folder", "使用应用目录");
        ZH.put("First launch", "首次启动");
        ZH.put("The game needs the Minecraft 26.3 files. They will be downloaded automatically, about 700 MB. Wi-Fi is best.", "游戏需要 Minecraft 26.3 的文件，将自动下载，约 700 MB。建议连接 Wi-Fi。");
        ZH.put("Download game files", "下载游戏文件");
        ZH.put("Pick horizon-derived.zip", "选择 horizon-derived.zip");
        ZH.put("No file picker app found.", "没有找到文件选择器应用。");
        ZH.put("Copy the error text", "复制错误信息");
        ZH.put("Copied ✓", "已复制 ✓");
        ZH.put("Vulkan driver (experimental)", "Vulkan 驱动（实验性）");
        ZH.put("Profile: name and skin", "档案：名称与皮肤");
        ZH.put("This build has no Horizon data pack address. Put horizon-derived.zip in the game folder (Android/data/dev.horizonlab.horizon/files) or install a build that has one.", "此构建没有内置 Horizon 数据包地址。请把 horizon-derived.zip 放到游戏目录（Android/data/com.verse.explorer/files/horizon），或安装带地址的构建。");
        ZH.put("Copying the archive…", "正在复制压缩包…");
        ZH.put("the file did not open", "文件无法打开");
        ZH.put("this is not a zip archive", "这不是 zip 压缩包");
        ZH.put("The archive is in place. Tap Download game files.", "压缩包已就位，点「下载游戏文件」继续。");
        ZH.put("Could not copy the archive: ", "复制压缩包失败：");
        ZH.put("Not enough space. About 1.5 GB is needed, free: ", "存储空间不足：需要约 1.5 GB，当前可用：");
        ZH.put(" MB.", "MB。");
        ZH.put("Mobile data", "移动数据");
        ZH.put("You are not on Wi-Fi. Download about 700 MB over mobile data?", "当前不是 Wi-Fi 网络，要用移动数据下载约 700 MB 吗？");
        ZH.put("Download", "下载");
        ZH.put("Cancel", "取消");
        ZH.put("Preparing", "准备中");
        ZH.put("Downloading the game", "正在下载游戏");
        ZH.put("Unpacking", "正在解包");
        ZH.put("Sounds, fonts and languages", "音效、字体与语言");
        ZH.put("Horizon data", "Horizon 数据");
        ZH.put("Ready", "就绪");
        ZH.put("The phone ran out of space.", "手机存储空间不足。");
        ZH.put("The Horizon data pack was not found. Put horizon-derived.zip in the game folder and tap Retry.", "未找到 Horizon 数据包。请把 horizon-derived.zip 放进游戏目录后点重试。");
        ZH.put("A file is missing on the server (404). This build's link is out of date: update Horizon.", "服务器上缺少文件（404）。此构建的链接已过期，请更新 Horizon。");
        ZH.put("The server refused the file. Wait a few minutes or switch networks (VPN or mobile data).", "服务器拒绝了请求。请稍等几分钟，或切换网络（VPN 或移动数据）。");
        ZH.put("The download server is down for now. Try again later.", "下载服务器暂时不可用，请稍后再试。");
        ZH.put("A secure connection failed. Check the phone's date and time, or switch networks.", "安全连接失败。请检查手机日期时间，或切换网络。");
        ZH.put("The data pack is damaged. Delete horizon-derived.zip from the game folder and tap Retry.", "数据包已损坏。请从游戏目录删除 horizon-derived.zip 后点重试。");
        ZH.put("A file arrived damaged. Tap Retry.", "有文件下载损坏，请点重试。");
        ZH.put("Could not reach the server. Check the connection and tap Retry.", "无法连接服务器。请检查网络后点重试。");
        ZH.put("Something went wrong. Tap Retry, the download continues where it stopped.", "出错了。点重试会从断点继续下载。");
        ZH.put(" MB", "MB");
        ZH.put(" MB/s", "MB/s");
        ZH.put(" files", "个文件");
        ZH.put("The download stopped", "下载已停止");
        ZH.put("Details: ", "详情：");
        ZH.put("Retry", "重试");
        ZH.put("Name", "名称");
        ZH.put("Skin…", "皮肤…");
        ZH.put("PLAY", "开始游戏");
        ZH.put("Settings", "设置");
        ZH.put("Beta", "测试版");
        ZH.put("Microsoft account", "Microsoft 账户");
        ZH.put("For licensed servers. Sign in with your email and password once: it renews by itself.", "用于正版验证服务器。用邮箱和密码登录一次即可，之后自动续期。");
        ZH.put("Sign in with Microsoft", "使用 Microsoft 登录");
        ZH.put("Copy code", "复制代码");
        ZH.put("Open browser", "打开浏览器");
        ZH.put("Sign out", "退出登录");
        ZH.put("Other sign-in ▾", "其他登录方式 ▾");
        ZH.put("Code sign-in with your own Azure client ID approved by Mojang (aka.ms/mce-reviewappid). Only needed if the sign-in above fails.", "用自己的 Azure 客户端 ID 进行代码登录（需经 Mojang 审核，见 aka.ms/mce-reviewappid）。仅当上面的登录失败时才需要。");
        ZH.put("Sign in with a code", "使用代码登录");
        ZH.put("Vulkan driver · experimental", "Vulkan 驱动 · 实验性");
        ZH.put("The custom driver did not start last time, so the game went back to the system one. Try another Turnip build.", "上次自定义驱动没有启动成功，游戏已回退到系统驱动。可以换一个 Turnip 版本再试。");
        ZH.put("A Turnip zip (libvulkan_freedreno.so). Faster than the system driver on some Snapdragons. If the game fails to start with it, the next launch uses the system one.", "Turnip 压缩包（含 libvulkan_freedreno.so）。在部分骁龙设备上比系统驱动更快。如果装上后启动失败，下次启动会自动改用系统驱动。");
        ZH.put("Install Turnip", "安装 Turnip");
        ZH.put("System", "系统");
        ZH.put("Safe start: Vulkan did not start, so the game runs on OpenGL ES and can be slower.", "安全模式：Vulkan 没有启动成功，游戏正在用 OpenGL ES 运行，可能更慢。");
        ZH.put("Try Vulkan again", "重试 Vulkan");
        ZH.put("Restart the game", "重启游戏");
        ZH.put("Screen", "屏幕");
        ZH.put("Takes effect the next time the game starts.", "下次启动游戏时生效。");
        ZH.put("Mods", "模组");
        ZH.put("A .hnmod with an Android build, or a .hmod. Or drop the file into mods/ in the game folder.", "带安卓构建的 .hnmod，或 .hmod；也可以把文件放进游戏目录的 mods/ 里。");
        ZH.put("Install a mod", "安装模组");
        ZH.put("Game folder", "游戏目录");
        ZH.put("Logs", "日志");
        ZH.put("For a bug report: the logs, crash reports and the phone model in one zip.", "反馈问题用：日志、崩溃报告和手机型号打成一个压缩包。");
        ZH.put("Share logs", "分享日志");
        ZH.put("Could not collect the logs: ", "收集日志失败：");
        ZH.put("To Downloads", "保存到下载目录");
        ZH.put("Saved: ", "已保存：");
        ZH.put("Could not save: ", "保存失败：");
        ZH.put("Arms: ", "手臂：");
        ZH.put("slim (Alex)", "纤细（Alex）");
        ZH.put("classic (Steve)", "经典（Steve）");
        ZH.put("● Offline (no license)", "● 离线（无正版）");
        ZH.put("● Licensed: ", "● 已登录正版：");
        ZH.put("Name: 3–16 characters, letters, digits and _ only.", "名称：3–16 个字符，只能包含字母、数字和下划线。");
        ZH.put("Could not save.", "保存失败。");
        ZH.put("System driver. Restart the game.", "已改用系统驱动，请重启游戏。");
        ZH.put("No browser. Open ", "没有浏览器。请打开 ");
        ZH.put("No WebView on this phone: sign in with a code below.", "这台手机没有 WebView，请在下方用代码登录。");
        ZH.put("Signed out.", "已退出登录。");
        ZH.put("Open ", "打开 ");
        ZH.put(", enter the code and sign in. This screen notices by itself.", "，输入代码并登录。本页面会自动检测结果。");
        ZH.put("Waiting for sign-in…", "等待登录…");
        ZH.put("Signed in: ", "已登录：");
        ZH.put("Paste your own Azure client ID.", "粘贴你自己的 Azure 客户端 ID。");
        ZH.put("Could not save the client ID.", "客户端 ID 保存失败。");
        ZH.put("Requesting a code…", "正在获取代码…");
        ZH.put("Minecraft version", "Minecraft 版本");
        ZH.put("Horizon is Minecraft 26.3 for now. Other versions are in the works.", "目前 Horizon 对应 Minecraft 26.3，其它版本还在开发中。");
        ZH.put("(selected)", "（已选中）");
        ZH.put("— Soon", "— 即将支持");
        ZH.put("Join servers of other versions: 1.20.2 to 26.2. The server's version is detected by itself. Experimental: some things may not work right. Servers older than 1.20.2 (1.7–1.20.1) aren't supported yet.", "可以加入其它版本的服务器：1.20.2 到 26.2，服务器版本会自动识别。实验性功能：部分内容可能不正常。低于 1.20.2 的服务器（1.7–1.20.1）暂不支持。");
        ZH.put("Glowing outline: off (faster)", "发光描边：关（更快）");
        ZH.put("Glowing outline: on", "发光描边：开");
        ZH.put("ViaHorizon: on", "ViaHorizon：开");
        ZH.put("ViaHorizon: off", "ViaHorizon：关");
        ZH.put("Now: ", "当前：");
        ZH.put("Move back to the app folder", "移回应用目录");
        ZH.put("Move to the Horizon folder", "移到 Horizon 文件夹");
        ZH.put("Move the worlds, mods, logs and game files back to Android/data? The Horizon folder will be empty.", "要把存档、模组、日志和游戏文件移回 Android/data 吗？Horizon 文件夹会被清空。");
        ZH.put("Move", "移动");
        ZH.put("The Horizon folder", "Horizon 文件夹");
        ZH.put("The game can keep its files (saves, mods, resourcepacks, logs…) in a Horizon folder in the root of the storage, next to Download and Android. Any file manager sees it, and it stays when the app is uninstalled.\n\nAndroid will ask for \"All files access\" for that. Without it everything stays in Android/data/dev.horizonlab.horizon/files, as before. What's already downloaded moves over, nothing is lost.", "游戏可以把存档、模组、资源包、日志等放在存储根目录的 Horizon 文件夹里（和 Download、Android 同级）。任何文件管理器都能看到它，卸载应用也不会丢失。\\n\\n系统会为此索要「所有文件访问权限」。不给的话，一切仍留在 Android/data/dev.horizonlab.horizon/files，和以前一样。已经下载好的内容会一并迁移过去，不会丢。");
        ZH.put("Keep it as is", "保持现状");
        ZH.put("No access: the files stay in Android/data.", "没有权限：文件仍留在 Android/data。");
        ZH.put("Could not create ", "创建失败：");
        ZH.put("Moving the files…", "正在迁移文件…");
        ZH.put("Moving the files… ", "正在迁移文件… ");
        ZH.put("Done. The game folder: ", "完成。游戏目录：");
        ZH.put("The move stopped (", "迁移中断（");
        ZH.put("). Press it again; what moved already is safe.", "）。请再点一次，已迁移的部分是安全的。");
        ZH.put("Cutout: stay clear of the camera", "挖孔屏：避开摄像头");
        ZH.put("Cutout: draw under the camera", "挖孔屏：绘制到摄像头下方");
        ZH.put("Cutout: short edges", "挖孔屏：短边");
        ZH.put("Not connected", "未连接");
        ZH.put("Account: ", "账户：");
        ZH.put("Sign-in cancelled: ", "登录已取消：");
        ZH.put("Signing in to Xbox and Minecraft…", "正在登录 Xbox 与 Minecraft…");
        ZH.put("Signing in…", "正在登录…");
        ZH.put("Driver installed: ", "驱动已安装：");
        ZH.put(". Fully close the game and open it again.", "。请完全关闭游戏后重新打开。");
        ZH.put("The archive has no driver .so (a zip with libvulkan_freedreno.so is needed).", "压缩包里没有驱动 .so（需要含 libvulkan_freedreno.so 的 zip）。");
        ZH.put("A skin is needed: a 64×64 or 64×32 PNG (HD 128/256… works too).", "需要皮肤文件：64×64 或 64×32 的 PNG（128/256 等高清尺寸也可以）。");
        ZH.put("Skin applied.", "皮肤已应用。");
        ZH.put("Could not read the file.", "文件读取失败。");
        ZH.put("Sign-in cancelled.", "登录已取消。");
        ZH.put("Wait for sign-in to finish.", "请等待登录完成。");
        ZH.put("Nothing to renew the sign-in with.", "没有可用于续期的登录信息。");
        ZH.put("The sign-in has expired; sign in with Microsoft again.", "登录已过期，请重新用 Microsoft 登录。");
        ZH.put("No network; the sign-in renews later.", "网络不可用，登录会在之后再续期。");
        ZH.put("Could not renew the sign-in.", "登录续期失败。");
        ZH.put("No network. Check the connection and try again.", "网络不可用，请检查网络后重试。");
        ZH.put("The code expired. Start again.", "代码已过期，请重新开始。");
        ZH.put("Xbox Live refused the sign-in.", "Xbox Live 拒绝了本次登录。");
        ZH.put("Mojang has not approved this Azure app yet. Register your own client ID and submit it at aka.ms/mce-reviewappid.", "Mojang 还没有批准这个 Azure 应用。请注册自己的客户端 ID 并提交到 aka.ms/mce-reviewappid。");
        ZH.put("The Minecraft services refused the sign-in.", "Minecraft 服务拒绝了本次登录。");
        ZH.put("This account doesn't own Minecraft: Java Edition.", "该账户没有 Minecraft：Java 版。");
        ZH.put("Create a Minecraft profile at minecraft.net first.", "请先在 minecraft.net 创建 Minecraft 档案。");
        ZH.put("No Xbox profile yet. Sign in once at xbox.com.", "还没有 Xbox 档案，请先在 xbox.com 登录一次。");
        ZH.put("A child account needs an adult in a Microsoft family.", "儿童账户需要在 Microsoft 家庭组里有成年人。");
        ZH.put("Sign-in was declined in the browser.", "浏览器中取消了登录。");
        ZH.put("Microsoft refused this client ID. Enable public client flows.", "Microsoft 拒绝了这个客户端 ID，请开启「公共客户端流」。");
        ZH.put("Microsoft sign-in failed.", "Microsoft 登录失败。");
        ZH.put("Share the mod to Horizon, or use the button on the profile screen.", "把模组分享给 Horizon，或在档案页用按钮安装。");
        ZH.put("Install this mod?", "要安装这个模组吗？");
        ZH.put("A mod gets full access to the game and your Microsoft sign-in. Only install mods you trust.", "模组可以完全访问游戏和你的 Microsoft 登录信息。只安装你信任的模组。");
        ZH.put("Install", "安装");
        ZH.put("Not a Horizon mod (.hnmod or .hmod): ", "不是 Horizon 模组（.hnmod 或 .hmod）：");
        ZH.put("Could not install the mod: ", "模组安装失败：");
        ZH.put("Mod installed: ", "模组已安装：");
        ZH.put(". Restart the game; it is in Options > Mods.", "。请重启游戏，它在「选项 > 模组」里。");
        ZH.put("Game files download", "游戏文件下载");
        ZH.put("Game files are ready", "游戏文件已就绪");
        ZH.put("Now: the system Qualcomm driver", "当前：系统高通驱动");
        // --- 0.4.9 新增页面（崩溃窗口 / 启动器 / 档案 / 模组导入）的补充译文 ---
        ZH.put("The game ended with an error", "游戏异常结束");
        ZH.put("An unexpected error occurred. You can view the log or close this window.", "发生了意外错误。可以查看日志，或关闭此窗口。");
        ZH.put("Show details", "查看详情");
        ZH.put("Copy log", "复制日志");
        ZH.put("Open logs folder", "打开日志目录");
        ZH.put("Close", "关闭");
        ZH.put("Log copied", "日志已复制");
        ZH.put("Could not open the logs: ", "无法打开日志：");
        ZH.put("Download the game files first.", "请先下载游戏文件。");
        ZH.put("Could not save the name.", "保存名称失败。");
        ZH.put("A 64×64 or 64×32 PNG skin is needed.", "需要 64×64 或 64×32 的 PNG 皮肤。");
        ZH.put("Could not save the skin.", "保存皮肤失败。");
        ZH.put("Could not write the setting.", "写入设置失败。");
        ZH.put("Could not switch the mod.", "切换模组失败。");
        ZH.put("Could not delete the file.", "删除文件失败。");
        ZH.put("No Files app. The folder: ", "没有文件管理器。目录：");
        ZH.put("A 64×64 or 64×32 PNG is needed.", "需要 64×64 或 64×32 的 PNG 图片。");
        ZH.put("bad file name", "文件名不合法");
        ZH.put("Mod installed. Restart the game.", "模组已安装，重启游戏后生效。");
        ZH.put("Mod installed. Turn it on here.", "模组已安装，可在此处启用。");
        ZH.put("Shader pack installed. Restart the game.", "光影包已安装，重启游戏后生效。");
        ZH.put("Resource pack installed. Restart the game.", "资源包已安装，重启游戏后生效。");
        ZH.put("the zip holds no mod, shader or resource pack", "压缩包里没有模组、光影或资源包");
        ZH.put("not a .hnmod, .hmod, .hshader or zip", "不是 .hnmod、.hmod、.hshader 或 zip");
        ZH.put("could not write the file", "写入文件失败");
        ZH.put("The archive is in place. Tap Download.", "压缩包已就位，请点「下载」。");
        ZH.put("the selection holds no world (level.dat)", "所选内容里没有世界（level.dat）");
        ZH.put("World imported: ", "世界已导入：");
        ZH.put("the folder did not open", "目录无法打开");
        ZH.put("Invalid world name", "世界名称不合法");
        ZH.put("World not found", "找不到该世界");
        ZH.put("World exported: ", "世界已导出：");
        ZH.put("Could not delete the world.", "删除世界失败。");
        ZH.put("A world with that name already exists.", "已存在同名世界。");
        ZH.put("Could not rename the world.", "重命名世界失败。");
        ZH.put("Could not save the layout: ", "保存布局失败：");
        ZH.put("the file is too big", "文件过大");
        ZH.put("All-files access is unavailable.", "没有「所有文件访问」权限。");
        ZH.put("No access to the folder. Give Horizon all files access in Android settings or keep the Android/data folder. No files were lost.", "无法访问该目录。请在 Android 设置里授予 Horizon「所有文件访问」权限，或继续使用 Android/data 目录。文件没有丢失。");
        ZH.put("Share the file to Horizon, or use the button on the profile screen.", "请把文件分享到 Horizon，或用档案页的按钮安装。");
        ZH.put("Install this shader pack?", "安装这个光影包？");
        ZH.put("Install this resource pack?", "安装这个资源包？");
        ZH.put("Install this file?", "安装这个文件？");
        ZH.put("The file will be copied into the game folder. Horizon website shaders are a .hshader or a zip with a shaders/ folder.", "文件会被复制到游戏目录。Horizon 官网的光影是 .hshader，或含 shaders/ 目录的 zip。");
        ZH.put("Could not install: bad file name: ", "安装失败：文件名不合法：");
        ZH.put("Could not install: ", "安装失败：");
        ZH.put("That is a web page, not a pack. Download the file again from the Horizon website (a .hshader or a zip).", "这是网页而不是资源包。请从 Horizon 官网重新下载文件（.hshader 或 zip）。");
        ZH.put("Not a Horizon mod or shader (.hnmod, .hmod, .hshader, or a zip with a shaders/ folder): ", "不是 Horizon 的模组或光影（.hnmod、.hmod、.hshader，或含 shaders/ 目录的 zip）：");
        ZH.put("Mods and packs", "模组与资源包");
        ZH.put("A .hnmod, a .hmod, a .hshader or shaders/ folder zip, or a resource pack .zip. Or drop the file into mods/, shaderpacks/ or resourcepacks/ in the game folder.", "支持 .hnmod、.hmod、.hshader，含 shaders/ 目录的 zip，或资源包 .zip；也可以直接把文件放进游戏目录的 mods/、shaderpacks/、resourcepacks/。");
        ZH.put("Install a mod or pack", "安装模组或资源包");
        ZH.put("Horizon is Minecraft 26.3. You can already join 1.21.1 servers; other versions are in the works.", "Horizon 对应 Minecraft 26.3。目前已能进入 1.21.1 服务器，其他版本仍在开发中。");
        ZH.put("(main)", "（主版本）");
        ZH.put("1.21.1: join 1.21–1.21.1 servers (and every version up to 26.2) through ViaHorizon. Singleplayer stays 26.3.", "1.21.1：通过 ViaHorizon 进入 1.21–1.21.1（以及直到 26.2 的各版本）服务器。单人模式仍为 26.3。");
        ZH.put("(servers, on)", "（服务器：开）");
        ZH.put("— servers, tap to turn on", "— 服务器，点击开启");
        ZH.put("Move the worlds, mods, logs and settings back to Android/data? The Horizon folder will be empty.", "要把世界、模组、日志和设置移回 Android/data 吗？Horizon 目录会变空。");
        ZH.put("The Horizon folder in the root of the storage can hold worlds, mods, packs, logs and settings, next to Download and Android. The game files (resources and textures) stay in Android/data and won't show up in the gallery.\n\nAndroid will ask for \"All files access\" for that. Without it everything stays in Android/data/dev.horizonlab.horizon/files, as before. What's already downloaded moves over, nothing is lost.", "存储根目录的 Horizon 文件夹可以放世界、模组、资源包、日志和设置，与 Download、Android 并列。游戏文件（资源与纹理）仍留在 Android/data，不会出现在相册里。\n\n为此 Android 会申请「所有文件访问」权限。不授予的话，一切仍留在 Android/data/dev.horizonlab.horizon/files，和以前一样。已下载的内容会一起迁移，不会丢失。");
            ZH.put("horizon-derived.zip is for another game version. Delete it from the game folder (or import the right one) and tap Retry.", "horizon-derived.zip 是为其他游戏版本生成的。请从游戏目录删除（或导入正确的版本），然后点「重试」。");
        ZH.put("The Horizon folder in the root of the storage can hold worlds, mods, packs, logs and settings, next to Download and Android. The game files (resources and textures) stay in Android/data and won't show up in the gallery.\n\nAndroid will ask for \"All files access\" for that. Without it everything stays in Android/data/dev.horizonlab.horizon/files, as before. What's already downloaded moves over, nothing is lost.", "存储根目录的 Horizon 文件夹可以放世界、模组、资源包、日志和设置，与 Download、Android 并列。游戏文件（资源与纹理）仍留在 Android/data，不会出现在相册里。\n\n为此 Android 会申请「所有文件访问」权限。不授予的话，一切仍留在 Android/data/dev.horizonlab.horizon/files，和以前一样。已下载的内容会一起迁移，不会丢失。");
        ZH.put("The mod's files are still downloading…", "模组所需文件仍在下载中…");
        ZH.put("The button style changed: the game restarts.", "按钮样式已变更，游戏将重新启动。");
        ZH.put("The game is still closing…", "游戏仍在关闭中…");
        ZH.put("A PNG is needed.", "需要一个 PNG 文件。");
        ZH.put("Could not apply the button textures: ", "无法应用按钮贴图：");
        ZH.put("The file will be copied into shaderpacks/.", "文件将复制到 shaderpacks/。");
        ZH.put("Install into Horizon?", "安装到 Horizon？");
        ZH.put("Horizon will detect the file type (mod, shader pack, or resource pack). Mods get full access to the game and your Microsoft sign-in - only install files you trust.", "Horizon 会自动识别文件类型（模组、光影包或资源包）。模组拥有对游戏和微软登录凭据的完全访问权限——请只安装可信的文件。");
        ZH.put("File is empty: ", "文件为空：");
        ZH.put("This is an HTML error page, not a mod or shader file. Download the file itself again: ", "这是 HTML 错误页面，不是模组或光影文件。请重新下载文件本体：");
        ZH.put("Corrupted shader pack archive: ", "光影包压缩包已损坏：");
        ZH.put("Unsupported file (expected .hnmod, .hmod, .hshader, or a shader/resource pack .zip): ", "不支持的文件（需要 .hnmod、.hmod、.hshader，或含光影/资源包的 .zip）：");
        ZH.put("Could not install the file: ", "无法安装该文件：");
        ZH.put("Shader pack installed: ", "光影包已安装：");
        ZH.put(". Select it in Options > Horizon Settings > Shader Packs.", "。请在 选项 > Horizon 设置 > 光影包 中选中它。");
        ZH.put("Resource pack installed: ", "资源包已安装：");
        ZH.put(". Select it in Options > Resource Packs.", "。请在 选项 > 资源包 中选中它。");
    }

    /** 系统语言为中文时优先用中文表 */
    private static boolean zhLocale() {
        String lang = java.util.Locale.getDefault().getLanguage();
        return lang != null && lang.toLowerCase(java.util.Locale.ROOT).startsWith("zh");
    }

    static String t(String ru, String en) {
        if (ru()) return ru;
        if (zhLocale()) {
            String zh = ZH.get(en);
            if (zh != null) return zh;
        }
        return en;
    }

    static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** The pixel font; the system's monospace when the asset can't be read. */
    static Typeface font(Context c) {
        if (font == null) {
            try {
                font = Typeface.createFromAsset(c.getAssets(), "fonts/Monocraft.ttf");
            } catch (Exception e) {
                font = Typeface.MONOSPACE;
            }
        }
        return font;
    }

    /** One "game pixel" on screen. */
    static int px(Context c) {
        return Math.max(2, dp(c, 2));
    }

    /**
     * A panel or field: `fill` with a one-pixel `stroke` rim (none for 0) and, for a field, the
     * sunken look of the game's text boxes. The radius is ignored: everything is square here.
     */
    static Drawable rounded(Context c, int fill, int stroke, float radius) {
        return new Panel(px(c) / 2 + 1, fill, stroke);
    }

    /** A full-screen panorama with a centered panel; returns the panel to fill. */
    static LinearLayout card(android.app.Activity a) {
        FrameLayout root = new FrameLayout(a);
        root.addView(new Panorama(a), new FrameLayout.LayoutParams(-1, -1));
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        scroll.setFillViewport(true);
        FrameLayout center = new FrameLayout(a);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = dp(a, 20);
        card.setPadding(p, p, p, p);
        card.setBackground(rounded(a, CARD, Color.rgb(90, 90, 90), 0));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Math.min(dp(a, 540), a.getResources().getDisplayMetrics().widthPixels - dp(a, 32)),
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        lp.setMargins(0, dp(a, 16), 0, dp(a, 16));
        center.addView(card, lp);
        scroll.addView(center);
        root.addView(scroll);
        a.setContentView(root);
        return card;
    }

    static TextView text(Context c, String s, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        // The pixel font reads larger than the system one at the same size.
        t.setTextSize(size * 0.92f);
        t.setTextColor(color);
        t.setTypeface(font(c));
        t.getPaint().setFakeBoldText(bold && size >= 18);
        t.setShadowLayer(0.01f, px(c) / 2f + 0.5f, px(c) / 2f + 0.5f, shade(color));
        t.setLineSpacing(0, 1.15f);
        t.setPadding(0, dp(c, 4), 0, dp(c, 4));
        return t;
    }

    /** The text's drop shadow: a quarter of its colour, as the game draws it. */
    static int shade(int color) {
        return Color.rgb(Color.red(color) / 4, Color.green(color) / 4, Color.blue(color) / 4);
    }

    static Button button(Context c, String s, boolean primary) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(primary ? 16 : 14);
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {Color.rgb(160, 160, 160), primary ? Color.WHITE : Color.rgb(224, 224, 224)}));
        b.setTypeface(font(c));
        b.setShadowLayer(0.01f, px(c) / 2f + 0.5f, px(c) / 2f + 0.5f, Color.rgb(56, 56, 56));
        b.setBackground(new StoneButton(px(c), primary));
        b.setMinHeight(dp(c, primary ? 52 : 42));
        b.setStateListAnimator(null);
        b.setSoundEffectsEnabled(true);
        return b;
    }

    static LinearLayout.LayoutParams gap(Context c, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, top);
        return lp;
    }

    /** A section header: a pixel divider and a caption (empty title: divider only). */
    static void section(LinearLayout card, String title) {
        Context c = card.getContext();
        View line = new View(c);
        line.setBackgroundColor(Color.argb(160, 120, 120, 120));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(c) / 2 + 1);
        lp.topMargin = dp(c, 16);
        lp.bottomMargin = dp(c, 6);
        card.addView(line, lp);
        if (title.isEmpty()) return;
        TextView t = text(c, title, 13, WARN, false);
        card.addView(t);
    }

    /** A square panel with a dark rim and a faint inner light line. */
    static final class Panel extends Drawable {
        private final Paint paint = new Paint();
        private final int unit, fill, stroke;

        Panel(int unit, int fill, int stroke) {
            this.unit = unit;
            this.fill = fill;
            this.stroke = stroke;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            paint.setColor(fill);
            c.drawRect(b, paint);
            if (stroke == 0) return;
            paint.setColor(Color.BLACK);
            edges(c, b.left, b.top, b.right, b.bottom, unit);
            paint.setColor(stroke);
            edges(c, b.left + unit, b.top + unit, b.right - unit, b.bottom - unit, unit);
        }

        private void edges(Canvas c, int l, int t, int r, int bo, int w) {
            c.drawRect(l, t, r, t + w, paint);
            c.drawRect(l, bo - w, r, bo, paint);
            c.drawRect(l, t, l + w, bo, paint);
            c.drawRect(r - w, t, r, bo, paint);
        }

        @Override
        public boolean getPadding(Rect padding) {
            return false;
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /**
     * The game's button, drawn: a black outline, a stone face with a lighter top-left edge and a
     * darker bottom-right one; lighter with a white outline while pressed or focused, flat grey
     * when disabled. The primary button (Play) is green.
     */
    static final class StoneButton extends Drawable {
        private final Paint paint = new Paint();
        private final int unit;
        private final boolean primary;
        private boolean pressed, focused, enabled = true;

        StoneButton(int unit, boolean primary) {
            this.unit = unit;
            this.primary = primary;
        }

        @Override
        public boolean isStateful() {
            return true;
        }

        @Override
        protected boolean onStateChange(int[] state) {
            boolean p = false, f = false, e = false;
            for (int s : state) {
                if (s == android.R.attr.state_pressed) p = true;
                if (s == android.R.attr.state_focused || s == android.R.attr.state_hovered) f = true;
                if (s == android.R.attr.state_enabled) e = true;
            }
            boolean changed = p != pressed || f != focused || e != enabled;
            pressed = p;
            focused = f;
            enabled = e;
            if (changed) invalidateSelf();
            return changed;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            int u = unit;
            int face, hi, lo;
            if (!enabled) {
                face = Color.rgb(44, 44, 44);
                hi = Color.rgb(60, 60, 60);
                lo = Color.rgb(34, 34, 34);
            } else if (primary) {
                face = pressed || focused ? Color.rgb(84, 168, 60) : Color.rgb(60, 133, 39);
                hi = pressed || focused ? Color.rgb(132, 214, 102) : Color.rgb(99, 178, 72);
                lo = Color.rgb(30, 82, 22);
            } else {
                face = pressed || focused ? Color.rgb(126, 136, 191) : Color.rgb(111, 111, 111);
                hi = pressed || focused ? Color.rgb(170, 180, 230) : Color.rgb(164, 164, 164);
                lo = pressed || focused ? Color.rgb(78, 86, 140) : Color.rgb(78, 78, 78);
            }
            paint.setColor(pressed || focused ? Color.WHITE : Color.BLACK);
            c.drawRect(b, paint);
            paint.setColor(lo);
            c.drawRect(b.left + u, b.top + u, b.right - u, b.bottom - u, paint);
            paint.setColor(hi);
            c.drawRect(b.left + u, b.top + u, b.right - 2 * u, b.bottom - 2 * u, paint);
            paint.setColor(face);
            c.drawRect(b.left + 2 * u, b.top + 2 * u, b.right - 2 * u, b.bottom - 2 * u, paint);
        }

        @Override
        public boolean getPadding(Rect padding) {
            int p = unit * 4;
            padding.set(p, unit * 2, p, unit * 2);
            return true;
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /**
     * The title screen's background: the panorama's four side faces in a row, blurred and
     * darkened, panning slowly (as the 1.12 title menu did). The faces come from the game
     * folder (`resources/assets/minecraft/textures/gui/title/background/panorama_0..3.png`, put
     * there by the player's game download); a pixel pattern drawn here stands in without them.
     */
    static final class Panorama extends View {
        private Bitmap strip;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect src = new Rect(), dst = new Rect();
        private final long start = android.os.SystemClock.uptimeMillis();
        private boolean loaded;

        Panorama(Context c) {
            super(c);
        }

        private void load() {
            loaded = true;
            File dir = new File(SetupActivity.dataHome(getContext()), "resources/assets/minecraft/textures/gui/title/background");
            Bitmap[] faces = new Bitmap[4];
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            try {
                for (int i = 0; i < 4; i++) {
                    faces[i] = BitmapFactory.decodeFile(new File(dir, "panorama_" + i + ".png").getPath(), o);
                    if (faces[i] == null) throw new Exception("face " + i);
                }
                // Small first: scaling up a small copy with filtering is the blur.
                int s = 96;
                strip = Bitmap.createBitmap(s * 5, s, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(strip);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                for (int i = 0; i < 5; i++) {
                    Bitmap f = faces[i % 4];
                    c.drawBitmap(f, new Rect(0, 0, f.getWidth(), f.getHeight()), new Rect(i * s, 0, (i + 1) * s, s), p);
                }
                for (Bitmap f : faces) f.recycle();
            } catch (Throwable t) {
                strip = pattern();
            }
        }

        /** A dirt-like pattern of brown pixels, drawn here: no game file needed. */
        private static Bitmap pattern() {
            int s = 16;
            Bitmap tile = Bitmap.createBitmap(s * 5, s, Bitmap.Config.ARGB_8888);
            Random r = new Random(7);
            int[] tones = {Color.rgb(89, 61, 41), Color.rgb(108, 76, 52), Color.rgb(72, 50, 34), Color.rgb(121, 85, 58), Color.rgb(96, 96, 96)};
            for (int y = 0; y < s; y++) {
                for (int x = 0; x < s; x++) {
                    int v = r.nextInt(100);
                    int tone = v < 4 ? tones[4] : v < 30 ? tones[2] : v < 70 ? tones[0] : v < 92 ? tones[1] : tones[3];
                    for (int k = 0; k < 5; k++) tile.setPixel(k * s + x, y, tone);
                }
            }
            return tile;
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            postInvalidateOnAnimation();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (!loaded) load();
            int w = getWidth(), h = getHeight();
            int sh = strip.getHeight();
            boolean pixelArt = sh <= 16;
            paint.setFilterBitmap(!pixelArt);
            if (pixelArt) {
                // Tiles of the pattern at 4 screen pixels a texel, like the old options background.
                int cell = Math.max(32, dp(getContext(), 32));
                src.set(0, 0, sh, sh);
                for (int y = 0; y < h; y += cell) {
                    for (int x = 0; x < w; x += cell) {
                        dst.set(x, y, x + cell, y + cell);
                        c.drawBitmap(strip, src, dst, paint);
                    }
                }
                c.drawColor(Color.argb(150, 0, 0, 0));
            } else {
                // The strip fills the height; it pans one face every 40 seconds and wraps.
                float scale = h / (float) sh;
                float face = sh * scale;
                float t = ((android.os.SystemClock.uptimeMillis() - start) % 160_000L) / 40_000f;
                float off = t * face;
                float viewInStrip = w / scale;
                int left = (int) (off / scale) % (sh * 4);
                int right = Math.min(strip.getWidth(), left + (int) Math.ceil(viewInStrip));
                src.set(left, 0, right, sh);
                dst.set(0, 0, (int) ((right - left) * scale), h);
                c.drawBitmap(strip, src, dst, paint);
                if (dst.right < w) {
                    src.set(0, 0, (int) Math.ceil((w - dst.right) / scale) + 1, sh);
                    dst.set(dst.right, 0, w + (int) scale, h);
                    c.drawBitmap(strip, src, dst, paint);
                }
                c.drawColor(Color.argb(110, 0, 0, 0));
                postInvalidateOnAnimation();
            }
        }
    }

    /** A square progress bar, 0..1000, in the game's green. */
    static final class Bar extends View {
        private final Paint paint = new Paint();
        private int value;

        Bar(Context c) {
            super(c);
            setMinimumHeight(dp(c, 14));
        }

        void set(int permille) {
            value = Math.max(0, Math.min(1000, permille));
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(getContext(), 14));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int u = px(getContext()) / 2 + 1;
            int w = getWidth(), h = getHeight();
            paint.setColor(Color.BLACK);
            canvas.drawRect(0, 0, w, h, paint);
            paint.setColor(Color.rgb(50, 50, 50));
            canvas.drawRect(u, u, w - u, h - u, paint);
            if (value > 0) {
                int end = u + (int) ((w - 2 * u) * value / 1000f);
                paint.setColor(Color.rgb(60, 133, 39));
                canvas.drawRect(u, u, end, h - u, paint);
                paint.setColor(Color.rgb(99, 178, 72));
                canvas.drawRect(u, u, end, u + (h - 2 * u) / 3, paint);
            }
        }
    }
}
