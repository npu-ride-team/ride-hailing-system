import type { LocateFailure } from '@rh/map';

/**
 * 把定位失败原因翻译成"下一步该做什么"。
 *
 * 只说"定位失败"用户无从下手：是权限、是访问方式、还是系统位置服务没开？
 * 这三类在国内桌面 Chrome 上非常常见，直接给动作指令最省事。
 */
export function describeLocateFailure(reason?: LocateFailure | string): string {
  switch (reason) {
    case 'inaccurate':
      return '定位精度不足或坐标无效，请开启精确定位并移至开阔处重试。精度需在 200 米内。';
    case 'stale':
      return '定位已过期，请重新获取 60 秒内的位置。';
    case 'insecure':
      return '请用 localhost 打开：非 HTTPS / IP 访问时浏览器会禁用定位';
    case 'denied':
      return '定位权限被拒绝：点击地址栏左侧图标允许定位后刷新';
    case 'unsupported':
      return '当前浏览器不支持定位';
    case 'timeout':
      return '定位超时：请确认 Windows「设置 → 隐私 → 位置」已开启';
    default:
      return '无法获取位置：系统「位置服务」可能未开启';
  }
}
