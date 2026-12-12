/**
 * 启动看门狗 —— 脚本插件最小示例。
 *
 * 没有界面，只在两个时点被宿主叫起来：
 *   onLaunchBefore  记下这次要启动的实例长什么样
 *   onLaunchAfter   扫一遍日志尾部，把异常行摘出来
 *
 * 可用的桥接只有 window.__verseScript 上的几个：
 *   context() / instances() / instanceLog() / write() / read() / getStorage()
 *   setStorage() / removeStorage() / log()
 * 注意这里没有 toast、没有弹窗、没有网络 —— 脚本跑在用户看不见的地方，
 * 凡是需要用户确认的能力都不给。
 */
(function () {
  var bridge = window.__verseScript;
  var ctx = JSON.parse(bridge.context());

  if (ctx.hook === 'onLaunchBefore') {
    var list = JSON.parse(bridge.instances());
    var target = null;
    for (var i = 0; i < list.length; i++) {
      if (list[i].id === ctx.instanceId) { target = list[i]; break; }
    }
    if (!target) {
      bridge.log('启动前：找不到实例 ' + ctx.instanceId);
      return;
    }
    bridge.write('last-launch.json', JSON.stringify({
      at: new Date().toISOString(),
      instance: target
    }, null, 2));
    bridge.log('启动前快照：' + target.id + ' · ' + target.loader + ' · ' + target.mcVersion + ' · ' + target.modCount + ' 个模组');
    return;
  }

  if (ctx.hook === 'onLaunchAfter') {
    var log = bridge.instanceLog(ctx.instanceId, 400);
    if (!log) {
      bridge.log('退出后：没读到日志（实例可能还没跑过）');
      return;
    }
    var lines = log.split('\n');
    var hits = [];
    for (var j = 0; j < lines.length; j++) {
      if (/Exception|Error|FATAL/i.test(lines[j])) hits.push(lines[j]);
    }
    bridge.write('last-exit.txt',
      '时间 ' + new Date().toISOString() + '\n' +
      '异常行 ' + hits.length + ' 条\n\n' +
      hits.slice(-40).join('\n')
    );
    bridge.log('退出后：扫到 ' + hits.length + ' 行异常');
    return;
  }
})();
