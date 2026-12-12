# VerseApp 插件开发（扩展点版）

一个插件是一个 zip，有两种形态可以混用：

```
hello-plugin/
├── plugin.json          # 必需，清单
├── main.js              # 可选，脚本形态的入口（无界面）
└── pages/
    ├── main.html        # 页面入口（自包含，可带同目录 css/js/图片）
    └── settings.html
```

- **页面形态**：有 html，用户点开才跑，能力最全（联网、文件、分享、通知）。
- **脚本形态**：只有 main.js，宿主在特定时点（启动前/退出后/装完）替你跑一遍，没有界面。

两者可以同时存在：一个包既声明 `ui.pages` 又声明 `hooks`，打开时是页面，启动时是脚本。

打包时 zip 里可以直接放这些文件，也可以多包一层目录（宿主会自动下探一层）。
安装方式：资源中心 → 插件 → 顶栏 `+` → **选择本地 zip 安装**（不经过网络和索引）。

---

## 1. plugin.json

```json
{
  "id": "demo.hello",
  "name": "示例插件",
  "version": "1.0.0",
  "author": "你的名字",
  "description": "一句话说明",
  "permissions": ["ui.nav", "network"],
  "contributes": {
    "nav": [{ "id": "home", "title": "示例", "icon": "star", "page": "pages/main.html", "order": 50 }],
    "resourceTabs": [{ "id": "tools", "title": "示例工具", "icon": "bolt", "page": "pages/main.html", "order": 50 }],
    "settings": [{ "id": "prefs", "title": "示例插件设置", "summary": "副标题", "icon": "settings", "page": "pages/settings.html", "order": 50 }],
    "gameTabs": [{ "id": "pergame", "title": "本实例工具", "icon": "game", "page": "pages/main.html", "order": 30 }]
  },
  "ui": {
    "pages": [
      { "id": "main", "title": "示例", "entry": "pages/main.html" },
      { "id": "settings", "title": "设置", "entry": "pages/settings.html" }
    ]
  }
}
```

只要脚本、不要页面时：

```json
{
  "id": "demo.watchdog",
  "kind": "script",
  "script": "main.js",
  "hooks": ["onLaunchBefore", "onLaunchAfter"],
  "permissions": ["instances", "logs"]
}
```

`id` 只能用 `^[a-z0-9][a-z0-9._-]{0,47}$`（它同时是磁盘目录名）。

`ui.pages` 是「插件自己的页面」，`contributes` 是「往宿主界面里放的入口」。
两者可以指向同一个 html。

---

## 2. 扩展点（contributes）

宿主只认这四个槽位。**声明了还不够，对应权限必须被用户授予**，否则该项被静默忽略。

| 槽位 | 出现在哪 | 需要权限 |
|---|---|---|
| `nav` | 主界面顶部横向导航（一级入口） | `ui.nav` |
| `resourceTabs` | 资源中心左栏分类 | `ui.tabs` |
| `settings` | 设置页「插件设置」卡片 | `ui.settings` |
| `gameTabs` | **单个实例的详情页左栏**（跟着实例走） | `ui.gameTabs` |

`gameTabs` 和另外三个的区别：那三个是全局入口，点开和实例无关；`gameTabs` 是
**上下文入口** —— 宿主打开它时会把当前实例 id 带进去，`verse.info().instanceId`
就有值，于是插件知道「用户是在哪个存档上点进来的」。

每个条目的字段：

| 字段 | 说明 |
|---|---|
| `id` | 槽位内唯一，用于去重；不合法会用兜底值 |
| `title` | 显示文字，最长 16 字（超出截断） |
| `icon` | 内置图标名，见下表；不认识的退化成通用方块 |
| `page` | 本插件内的 html 路径，省略则用第一个页面 |
| `order` | 排序权重，越小越靠前，默认 100 |
| `summary` | 仅 `settings` 用，作为副标题 |

可用图标名：

`widgets` `extension` `play` `star` `book` `palette` `code` `game` `globe`
`search` `storage` `cloud` `download` `info` `music` `image` `folder` `link`
`chat` `translate` `settings` `bolt` `api` `map` `bug` `terminal` `science` `backup`

**注意**：`page` 指向的文件必须真实存在，否则这一项会被丢弃（不是整个包装不上）。

---

## 3. 权限

| 权限 | 能力 | 敏感 |
|---|---|---|
| `network` | 页面可请求 https；可用 `verse.httpAsync` 让宿主代发 | 否 |
| `external` | 经确认后打开 https 链接，或拉起另一个 App | 否 |
| `ui.nav` | 往顶栏加入口 | 是 |
| `ui.tabs` | 往资源中心加分类 | 是 |
| `ui.settings` | 往设置页加项 | 是 |
| `ui.gameTabs` | 往单个实例的详情页加项，并得知是哪个实例 | 是 |
| `clipboard` | 读写剪贴板（读取会提示） | 是 |
| `files` | 读你选中的那个文件、把内容另存为（走系统选择器，拿不到路径） | 是 |
| `share` | 调起系统分享面板 | 是 |
| `notify` | 发通知（没授通知权限时自动降级成页面提示） | 否 |
| `device` | 震动之类的小幅反馈 | 否 |
| `instances` | 读本机实例清单、模组文件列表（**只读**，改不了游戏数据） | 是 |
| `logs` | 读某个实例的日志与崩溃报告（**只读**，用于诊断） | 是 |

未授予的能力，运行期一律被拦住 —— 插件改自己 `plugin.json` 提不了权。
宿主还有总开关（设置 → 插件设置 → 允许插件修改界面），关掉后所有界面注入立刻失效。

---

## 4. 桥接 API（`window.verse`）

同步方法直接返回值；异步方法第一个参数是回调 id，宿主完成后调用
`window.__verseCb[callbackId](ok, payloadJson)`。

| 方法 | 返回 | 说明 |
|---|---|---|
| `verse.info()` | JSON 字符串 | 插件 id / 名称 / 应用版本 / 深色 / 已授权限 / `instanceId`（从实例页签打开时有值，否则 null） |
| `verse.app()` | JSON 字符串 | 版本、包名、SDK、机型、ABI、语言、密度、宽高 dp |
| `verse.theme()` | JSON 字符串 | `bg` `card` `text` `textSecondary` `textMuted` `accent` `border` `red` `green` `orange`（均为 `#RRGGBB`） |
| `verse.permissions()` | JSON 数组 | 已授予的权限 |
| `verse.toast(msg)` | — | 轻提示（最长 160 字） |
| `verse.getStorage(key)` | string \| null | key ≤ 80 字符 |
| `verse.setStorage(key, value)` | — | value ≤ 32 KB |
| `verse.removeStorage(key)` | — | |
| `verse.openExternal(url)` | — | 只认 https，会弹确认 |
| `verse.openAppAsync(cbId, target)` | 异步 `{opened}` | 打开另一 App（包名）或深链（`scheme://`），会弹确认 |
| `verse.close()` | — | 关闭当前页面 |
| `verse.copy(text)` | boolean | 写剪贴板，需 `clipboard` |
| `verse.pasteAsync(cbId)` | 异步 `{text}` | 读剪贴板，需 `clipboard` |
| `verse.httpAsync(cbId, reqJson)` | 异步 `{status, body, url, truncated}` | 宿主代发，需 `network` |
| `verse.dialogAsync(cbId, reqJson)` | 异步 `{confirmed, value}` | 原生对话框，比 `window.confirm` 可靠 |
| `verse.pickFileAsync(cbId, reqJson)` | 异步 `{name, size, mime, text\|base64}` | 选文件读入，需 `files`；取消时 `{cancelled}` |
| `verse.saveFileAsync(cbId, reqJson)` | 异步 `{saved, bytes}` | 另存为，需 `files`；取消时 `{cancelled}` |
| `verse.shareAsync(cbId, reqJson)` | 异步 `{shared}` | 系统分享（文字或图片/文件），需 `share` |
| `verse.notify(title, body)` | boolean | 通知，需 `notify` |
| `verse.vibrate(ms)` | boolean | 震动，≤800 ms，需 `device` |
| `verse.setTitle(title)` | — | 改宿主顶栏标题 |
| `verse.fullscreen(on)` | — | 隐藏顶栏与状态栏（返回键退出） |
| `verse.listPlugins()` | JSON 数组 | 已安装插件及其页面 |
| `verse.openPluginPage(pluginId, pageId)` | boolean | 跳到另一个已安装插件的页面 |
| `verse.instance()` | JSON \| null | 当前上下文实例（**需 `instances`**；不是从实例页签打开时为 null） |
| `verse.instances()` | JSON 数组 | 本机所有实例（需 `instances`） |
| `verse.instanceMods(id?)` | JSON 数组 | 实例的模组文件清单（需 `instances`） |
| `verse.instanceLog(id?, maxLines)` | string | 日志尾部若干行（需 `logs`，maxLines ≤ 2000） |
| `verse.instanceCrash(id?)` | string | 最新一份 crash-report 的开头（需 `logs`） |
| `verse.instanceWrite(name, text)` | boolean | 写进本插件在该实例下的抽屉（需 `instances`） |
| `verse.instanceRead(name)` | string \| null | 读回抽屉里的文件 |
| `verse.instanceFiles()` | JSON 数组 | 列出抽屉里的文件 |

实例对象长这样：

```js
{ id: "1.20.1-forge", loader: "forge", mcVersion: "1.20.1", modCount: 42, current: true }
```

`loader` 取自版本 json 里的库名（`vanilla` / `forge` / `neoforge` / `fabric` / `quilt`），
不是猜目录名。**不返回绝对路径** —— 要读内容，走 `instanceMods` / `instanceLog`。

`instanceWrite` 的落点固定是 `<实例目录>/.verse-plugin/<插件id>/`，文件名还会过一遍净化：
插件能留自己的配置和缓存，但碰不到存档、模组、日志。

`pickFileAsync` / `saveFileAsync` 的请求体：

```js
// 读文本
{ mime: "text/plain", asText: true, maxBytes: 1048576 }
// 读二进制（拿 base64）
{ mime: "image/*", asText: false }
// 另存为：text 与 base64 二选一
{ fileName: "map.png", mime: "image/png", base64: "iVBORw0…" }
```

单个文件上限 8 MB（读）、12 MB（写/分享）。没有「按路径读写」这种接口 ——
只能碰用户在系统选择器里亲手点中的那一个文件。

`shareAsync` 的请求体：

```js
{ text: "一段话" }
{ fileName: "map.png", mime: "image/png", base64: "….", text: "附带的说明" }
```

`httpAsync` 的请求体：

```js
{ url: "https://…", method: "GET", headers: { "Accept": "application/json" }, body: "…" }
```

限制（原生侧把住，插件改不了）：只允许 https、响应最多 2 MB（超出截断并置 `truncated`）、
连接 12s / 读取 20s 超时、重定向最多 3 跳且必须仍是 https、不允许设置
`Host` / `Cookie` / `Content-Length` 等头。

`dialogAsync` 的请求体：

```js
{ type: "confirm" | "alert" | "prompt", title: "…", message: "…", defaultValue: "…" }
```

---

## 5. 页面约束

- 页面跑在 `https://plugin.local/<插件id>/<路径>` 这个假域名下，**不是 `file://`**，
  所以读不到应用私有目录。
- 没有 `allowFileAccess`、没有跨源访问、混合内容一律拒绝。
- 页面自带 CSP：脚本/样式只认自己目录；`connect-src` 允许 https。
- **WebAssembly 可用**：CSP 里带了 `'wasm-unsafe-eval'`，`WebAssembly.instantiate`
  和 `instantiateStreaming` 都正常。`.wasm` 文件的 MIME 由宿主按 `application/wasm`
  返回，不用自己绕。所以算法重的插件（种子地图、编辑器、解码器）可以直接编译成 wasm 带上。
- **Web Worker 可用**（含 `new Worker(URL.createObjectURL(blob))`）：重计算放 Worker，
  否则算一张大地图主线程就卡死了。
- `blob:` 可用于 `canvas.toBlob()` 后的预览与 `img.src`。
- 想联网优先用 `verse.httpAsync` —— WebView 里的 `fetch` 会被第三方接口的 CORS 挡掉。
- 建议启动时读一次 `verse.theme()` 把颜色写进 CSS 变量，跟随宿主深浅色，不要写死配色。

---

## 6. 调试

1. 改完重新打成 zip；
2. 插件页 → `+` → 选择本地 zip 安装（同 id 会覆盖安装）；
3. `console.log` / `console.error` 会被宿主转发到 logcat，tag 是
   `PluginPage/<插件id>`：

   ```
   adb logcat -s "PluginPage:V"
   ```

   比往 DOM 里塞字方便，且异常堆栈不会丢。

---

## 7. 脚本形态（没有界面）

`kind: "script"` + `script` + `hooks` 就是脚本插件。宿主在对应时点建一个**不可见**
的 WebView 把你的 js 跑一遍，跑完立刻销毁。

### 钩子

| 钩子 | 什么时候跑 | 上下文 instanceId |
|---|---|---|
| `onAppStart` | 冷启动后 2.5 秒（转屏重建不重复跑） | 无 |
| `onLaunchBefore` | 点了启动、还没起 JVM | 有 |
| `onLaunchAfter` | 游戏进程退出后 | 有 |
| `onInstanceCreated` | 安装完一个新版本后 | 有 |

写错的名字会被**静默丢弃**（不是报错，也不是整包拒装）—— 因为钩子表以后可能扩，
旧插件不该因为多写一个名字就装不上。

### 脚本里能用的东西

```js
var bridge = window.__verseScript;

bridge.context()             // { pluginId, hook, instanceId, grants }
bridge.log(msg)              // 写 logcat，tag = PluginScript
bridge.instances()           // 同页面版的 verse.instances()，需 instances
bridge.instanceLog(id, n)    // 需 logs
bridge.write(name, text)     // 写插件目录下 .data/<name>，上限 256K 字符
bridge.read(name)
bridge.getStorage(k) / setStorage(k, v) / removeStorage(k)
```

**脚本没有**：网络、toast、弹窗、文件选择器、通知、分享。
原因很直接：用户看不见脚本在跑，任何「需要人点确认」的能力在这里都没法安全地做。
要这些就写页面形态。

### 执行约束

- 单次 **10 秒**硬超时，超时直接销毁 WebView；
- 脚本 > 512 KB 不执行；
- 抛异常会被捕获并写 logcat，**不会**影响启动器启动或游戏启动；
- 多个脚本串行跑，不并发（脚本多在改本机状态，并发容易互相覆盖）。

### 从哪看效果

脚本没有界面，验证靠两处：

```bash
adb logcat -s "PluginScript:V"
```

或者看它写下的文件：`/data/data/<包名>/files/plugin_packages/<插件id>/.data/`。

---

## 8. 能做什么、不能做什么

**能**：新增独立页面；往顶栏/资源中心/设置/实例详情页加自己的入口；
在自己的页面里放任意 HTML/CSS/JS；联网（宿主代发或页面直连 https）；
存自己的键值；弹原生对话框；跳别的插件页面；
**只读**地看实例清单、模组列表、日志与崩溃报告，并在实例目录下留自己的小抽屉；
在启动前后/装完实例后跑无界面脚本。

**不能**（这些需要改宿主代码，插件层做不到）：

- 修改宿主已有页面的内部布局、替换组件、给现有页面加按钮
- 读写存档、模组文件、任意路径（只能读日志/清单，只能写自己抽屉）
- 改实例配置、改游戏内存、加载 native so
- 后台常驻、开机自启、hook 其他应用
- 直接执行原生代码（没有 dex 动态加载）
- 让脚本影响本次启动参数（脚本只通知，不接管）

如果确实需要「改宿主页面内部」，正确的做法不是放宽插件权限，而是在宿主里
加一个新的扩展点（比如 `homeCards`），让插件往里填内容 —— 扩展点必须在宿主侧定义，
插件只能填。这是这套架构的边界，也是它能安全开放的原因。
