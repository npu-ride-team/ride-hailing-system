import { serviceTypeLabels, type CityView } from '@rh/api';
import type { Eligibility } from '../../stores/workbench';

export function optionalTypes(vehicle?: string): string[] {
  if (vehicle === 'PREMIUM') return ['ECONOMY', 'STANDARD'];
  return vehicle === 'STANDARD' ? ['ECONOMY'] : [];
}

export function availableTypes(city: CityView, driver: Eligibility | null) {
  if (!driver?.eligible || !city.opened || (driver.cityCode && city.cityCode !== driver.cityCode)) return [];
  const extras = optionalTypes(driver.vehicleType).filter((type) => driver.additionalServiceTypes?.includes(type));
  const accepted = [driver.vehicleType, ...extras];
  return (city.carTypes || []).filter((type) => accepted.includes(type));
}

export function availabilityLabel(city: CityView, driver: Eligibility | null) {
  if (!driver) return '正在核对车辆资格';
  if (!driver.eligible) return '需先完成审核并绑定可运营车辆';
  if (!city.opened) return '城市暂未开通';
  if (driver.cityCode && city.cityCode !== driver.cityCode) return '与车辆运营城市不符';
  const available = availableTypes(city, driver);
  if (available.length) return '可接' + available.map((t) => serviceTypeLabels[t]).join('、');
  const own = serviceTypeLabels[driver.vehicleType || ''] || '本车车型';
  const alternatives = optionalTypes(driver.vehicleType).filter((t) => city.carTypes?.includes(t));
  const suggestion = alternatives.length
    ? '可勾选兼接' + alternatives.map((t) => serviceTypeLabels[t]).join('、')
    : '请联系管理员配置价格';
  return '未开通' + own + '，' + suggestion;
}
