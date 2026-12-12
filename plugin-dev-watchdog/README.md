# 启动看门狗（脚本插件示例）

没有界面的插件。装完不会出现在任何导航里，只在游戏启动前后各跑一次。

## 它做什么

| 时机 | 动作 |
|---|---|
| 启动前 | 找到即将启动的实例，把加载器、版本、模组数写进 `.data/last-launch.json` |
| 退出后 | 读 `logs/latest.log` 尾部 400 行，把含 `Exception` / `Error` / `FATAL` 的行摘出来写进 `.data/last-exit.txt` |

结果不进 logcat 也能看：插件目录下的 `.data/`（`/data/data/<包名>/files/plugin_packages/demo.watchdog/.data/`）。

## 清单长什么样

```json
{
  "id": "demo.watchdog",
  "kind": "script",
  "script": "main.js",
  "hooks": ["onLaunchBefore", "onLaunchAfter"],
  "permissions": ["instances", "logs"]
}
```

- `kind: "script"` 表示没有页面；如果同时写了 `ui.pages`，那就是「页面 + 脚本」，两套都能用。
- `hooks` 只认四个名字，写错的名字会被静默丢弃：`onAppStart` / `onLaunchBefore` / `onLaunchAfter` / `onInstanceCreated`。
- 没有 `ui.pages` 时 `contributes` 里的所有槽位都落不了地（没有页面可跳）。

## 脚本能用的桥接

```js
var bridge = window.__verseScript;

bridge.context()          // { pluginId, hook, instanceId, grants }
bridge.instances()        // [{ id, loader, mcVersion, modCount, current }]
bridge.instanceLog(id, n) // 日志尾部 n 行（要 logs 权限）
bridge.write(name, text)  // 写 .data/<name>，上限 256K 字符
bridge.read(name)         // 读回来
bridge.getStorage(k) / setStorage(k, v) / removeStorage(k)
bridge.log(msg)           // 写 logcat，tag = PluginScript
```

执行约束：

- 单次 **10 秒**硬超时，超时后 WebView 直接销毁；
- 脚本 > 512 KB 直接不执行；
- 抛异常会被捕获并记进 logcat（`PluginScript` tag），**不会**影响启动器或游戏；
- 没有网络、没有 toast、没有弹窗 —— 需要这些就写页面插件。

## 什么时候别用脚本

需要用户看见结果、需要点确认、需要联网、需要画东西 —— 用页面插件（`kind: "page"`）。
脚本只适合「用户点了启动，我在背后默默干一件事」。
