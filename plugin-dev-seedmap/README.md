# 种子地图（示例插件）

一个**能真正跑起来**的算法型插件，用来验证宿主放宽后的能力边界：

- 输入种子 → Web Worker 里算地形 → Canvas 逐像素渲染
- 拖拽平移、双指/滚轮缩放、点按查坐标与群系
- 导出 PNG（系统「保存到…」）、系统分享、复制种子、隐藏顶栏全屏

## 打包与安装

```bash
# 在本目录内打包（plugin.json 必须在 zip 根）
zip -r ../../远程传输/verse-seedmap-plugin.zip . -x '.*'
```

装法：插件页 → `+` → **选择本地 zip 安装**。装完顶栏与资源中心左栏各出现一个「种子地图」，
不需要重启（宿主有失效通知）。

## 它演示了什么

| 能力 | 用在哪 |
|---|---|
| Web Worker（`blob:` URL） | `workerSrc` 字符串 → `new Worker(url)`，256×256 格地形在后台算 |
| Canvas 2D + `ImageData` | 逐像素写 `Uint8ClampedArray`，再 `putImageData` |
| `verse.saveFileAsync` | 「导出 PNG」：`canvas.toDataURL()` 去掉前缀就是 base64 |
| `verse.shareAsync` | 「分享」：PNG 经宿主落到缓存目录再由 FileProvider 交给系统 |
| `verse.copy` | 「复制种子」 |
| `verse.vibrate` | 点按查点时轻震一下 |
| `verse.fullscreen` | 全屏按钮，隐藏宿主顶栏 |
| `verse.theme` | 启动时读深浅色，覆盖 CSS 变量 |

## 算法说明（重要）

群系判定用的是**多层值噪声**（value noise + fbm），不是 Minecraft 的真实世界生成算法。
它只保证：同一个种子永远得到同一张图、画面有大陆/海洋/气候分带的地形感。

要做出和游戏一致的地图，把 `workerSrc` 里的 `fbm` / `classify` 换成
[cubiomes](https://github.com/Cubitect/cubiomes) 编译的 wasm 即可 ——
宿主已经放开了 WebAssembly（CSP 含 `'wasm-unsafe-eval'`，`.wasm` 按 `application/wasm`
下发），`instantiateStreaming` 能直接用：

```js
const { instance } = await WebAssembly.instantiateStreaming(
  fetch('./biomes.wasm'), {}
);
```

只需在 `plugin.json` 里不需要额外权限（wasm 是本地文件，不走网络）。

## 文件结构

```
plugin-dev-seedmap/
├── plugin.json
├── README.md
└── pages/
    └── map.html      # 全部逻辑在这一个文件里，便于直接改
```

## 已知取舍

- 覆盖范围固定 1024×1024 方块（256 格 × 每格 4 方块）。要更大就调 `SIZE`，
  代价是计算与内存线性增长；再大应该改成按视口分块计算。
- 导出固定 2 倍放大（512×512 px）。需要更清晰的图就改 `renderExport(2)` 的倍数。
- 没有做坐标定位跳转（比如输入坐标后居中）——需要地图 `offsetX/offsetY` 反算，
  是个纯前端的事，留给想做的人。
