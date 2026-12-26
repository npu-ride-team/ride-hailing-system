// 选区由当前城市运营中心和网格偏移决定，不能用列表顺序或旧的统计值定位。
function setupSupplyMap() {
  const { byId: $, el } = desk;
  const layer = $('mapLayer');
  const grid = $('geoGrid');
  const list = $('hotspots');
  const toggle = $('switchMap');
  const clear = $('clearRegion');
  const regions = new Map();
  let snapshot, selected, amap, map;
  let overlays = [];
  let preferGrid = false;
  let loading = false;
  let mapError = false;
  const value = (c) => (layer.value === 'gap' ? c.waiting - c.idle : c[layer.value]);
  const zone = (c) =>
    !c.east && !c.north
      ? '中心区'
      : [
          c.east ? (c.east > 0 ? '东' : '西') + Math.abs(c.east) + ' km' : '',
          c.north ? (c.north > 0 ? '北' : '南') + Math.abs(c.north) + ' km' : '',
        ]
          .filter(Boolean)
          .join(' ');
  const key = (c) => c.east + ',' + c.north;

  function center() {
    if (!map || preferGrid || !snapshot) return;
    const { area } = snapshot;
    const zoom = Math.min(14, Math.max(5, Math.floor(Math.log2(55000000 / area.radius))));
    map.setZoomAndCenter(zoom, [area.lng, area.lat]);
    if (overlays.length) map.setFitView(overlays, true, [60, 40, 60, 40], 14);
  }

  function highlight(region, on) {
    if (!region) return;
    for (const button of [region.row, region.dot]) {
      if (!button) continue;
      button.classList.toggle('selected', on);
      button.setAttribute('aria-pressed', String(on));
    }
    region.tile?.setOptions({ strokeWeight: on ? 3 : 1, strokeColor: on ? '#112f43' : '#ffffff' });
  }

  function select(id, reveal = false) {
    highlight(regions.get(selected), false);
    const region = regions.get(id);
    selected = region ? id : null;
    clear.hidden = !region;
    highlight(region, true);
    const legend = $('mapLegend');
    if (!region) {
      legend.textContent =
        layer.value === 'gap' ? '红色缺车，青色有余，灰色平衡' : layer.selectedOptions[0].text + '，颜色越深数量越多';
      return;
    }
    const { row, title, desc } = region;
    legend.replaceChildren(el('b', title), el('span', desc));
    if (reveal) list.scrollTop = row.offsetTop - list.offsetTop;
  }

  function tileFor(c, color, strength) {
    const x = 0.5 / (111.32 * Math.cos((snapshot.area.lat * Math.PI) / 180));
    const y = 0.5 / 111.32;
    const tile = new amap.Polygon({
      path: [
        [-x, -y],
        [x, -y],
        [x, y],
        [-x, y],
      ].map(([dx, dy]) => [c.lng + dx, c.lat + dy]),
      fillColor: color,
      fillOpacity: strength,
      strokeWeight: 1,
      strokeColor: '#ffffff',
    });
    tile.on('click', () => {
      if (regions.get(key(c))?.tile === tile) select(key(c), true);
    });
    overlays.push(tile);
    return tile;
  }

  function draw() {
    if (!snapshot) return;
    const { cells, area, excludedOrders, excludedDrivers } = snapshot;
    const items = [...cells].sort(
      (a, b) => value(b) - value(a) || b.waiting - a.waiting || b.north - a.north || a.east - b.east,
    );
    const peak = items.reduce((m, c) => Math.max(m, Math.abs(value(c))), 1);
    // 两个方向使用同一公里间距，窗口变化时由容器尺寸重新计算。
    const span = (axis) => items.reduce((m, c) => Math.max(m, Math.abs(c[axis])), 2);
    grid.style.setProperty(
      '--step',
      'min((50cqw - 32px) / ' + span('east') + ', (50cqh - 32px) / ' + span('north') + ')',
    );
    const useMap = !!map && !preferGrid;
    const focus = document.activeElement;
    const focusKey = focus.dataset.region;
    const wasGrid = grid.contains(focus);
    const scrollTop = list.scrollTop;
    grid.hidden = useMap;
    grid.setAttribute('aria-label', area.name + '运营中心相对位置网格，北向上');
    $('baseMap').hidden = !useMap;
    $('geoView').textContent = useMap ? '高德地图' : '相对位置网格';
    $('centerMap').hidden = !useMap;
    toggle.textContent = loading ? '底图加载中…' : useMap ? '切换网格' : mapError ? '重试底图' : '高德地图';
    toggle.disabled = loading;
    if (map && overlays.length) map.remove(overlays);
    overlays = [];
    regions.clear();
    const total = (k) => cells.reduce((sum, c) => sum + c[k], 0);
    $('geoTotals').replaceChildren(
      ...[
        ['等单', 'waiting'],
        ['空闲', 'idle'],
        ['服务中', 'busy'],
      ].map(([label, k]) => {
        const entry = el('span', label + ' ');
        entry.append(el('strong', total(k)));
        return entry;
      }),
    );
    $('regionHelp').textContent = '以' + area.name + '运营中心为原点，按' + layer.selectedOptions[0].text + '降序排列';
    $('geoNote').textContent = [
      mapError ? '高德底图暂不可用，已切换到相对位置网格。' : '',
      excludedDrivers ? '未计入定位无效、过期或超出范围的司机 ' + excludedDrivers + ' 名。' : '',
      excludedOrders ? '未计入上车点无效或超出范围的订单 ' + excludedOrders + ' 笔。' : '',
    ].join('');
    const rows = document.createDocumentFragment();
    const dots = document.createDocumentFragment();
    if (!items.length) {
      rows.append(el('p', '当前没有可展示的区域数据', 'muted'));
      dots.append(el('span', '暂无有效定位或等待订单'));
    }
    for (const c of items) {
      const id = key(c);
      const n = value(c);
      const color = !n
        ? '#647582'
        : n < 0 || layer.value === 'idle'
          ? '#007568'
          : layer.value === 'busy'
            ? '#315fa5'
            : '#bb402d';
      const strength = 0.27 + (0.67 * Math.abs(n)) / peak;
      const count = (layer.value === 'gap' && n > 0 ? '+' : '') + n;
      const desc = '等待 ' + c.waiting + '　空闲 ' + c.idle + '　服务中 ' + c.busy;
      const title = zone(c);
      const row = el('button', null, 'region');
      row.type = 'button';
      row.dataset.region = id;
      row.setAttribute('aria-pressed', 'false');
      row.append(el('b', title), el('strong', count), el('small', desc));
      row.style.setProperty('--heat', color);
      rows.append(row);
      const region = { row, title, desc };
      regions.set(id, region);
      if (useMap) {
        region.tile = tileFor(c, color, strength);
      } else {
        const dot = el('button', count, 'grid-cell');
        dot.type = 'button';
        dot.classList.toggle('strong', strength > 0.75);
        dot.title = title + '　' + desc;
        dot.dataset.region = id;
        dot.setAttribute('aria-label', dot.title);
        dot.setAttribute('aria-pressed', 'false');
        dot.style.setProperty('--digits', String(count.length));
        dot.style.setProperty('--heat', color);
        dot.style.setProperty('--intensity', Math.round(strength * 100) + '%');
        dot.style.left = 'calc(50% + var(--step) * ' + c.east + ')';
        dot.style.top = 'calc(50% - var(--step) * ' + c.north + ')';
        dot.onclick = () => select(id, true);
        dots.append(dot);
        region.dot = dot;
      }
      row.onclick = () => {
        select(id);
        if (useMap) map.setZoomAndCenter(14, [c.lng, c.lat]);
      };
    }
    list.replaceChildren(rows);
    grid.replaceChildren(dots);
    if (useMap && overlays.length) map.add(overlays);
    list.scrollTop = scrollTop;
    select(selected);
    // 仅在原焦点来自这个网格或列表时恢复焦点，轮询不能打断其他操作。
    const next = regions.get(focusKey);
    if (next) (wasGrid && next.dot ? next.dot : next.row).focus({ preventScroll: true });
  }

  async function startMap() {
    if (loading || !snapshot) return;
    loading = toggle.disabled = true;
    toggle.textContent = '底图加载中…';
    try {
      const loader = await import(mapError ? '/personal-map.js?retry=' + Date.now() : '/personal-map.js');
      amap = await loader.loadAmap();
      if (!snapshot || $('map').hidden) return;
      $('baseMap').hidden = false;
      map = new amap.Map('baseMap', { zoom: 11, viewMode: '2D', resizeEnable: true });
      preferGrid = mapError = false;
    } catch {
      preferGrid = mapError = true;
    } finally {
      loading = false;
      if (snapshot && !$('map').hidden) {
        draw();
        center();
      }
    }
  }

  function update(data) {
    const last = snapshot?.area;
    const changed = !last || last.code !== data.area.code || last.lng !== data.area.lng || last.lat !== data.area.lat;
    if (changed) selected = null;
    snapshot = data;
    draw();
    if (changed) center();
    if (!map && !preferGrid) void startMap();
  }
  function reset() {
    snapshot = selected = null;
    regions.clear();
    if (map && overlays.length) map.remove(overlays);
    overlays = [];
    for (const id of ['geoTotals', 'regionHelp', 'hotspots', 'geoGrid', 'mapLegend', 'geoNote'])
      $(id).replaceChildren();
    grid.removeAttribute('aria-label');
    grid.style.removeProperty('--step');
    list.scrollTop = 0;
    grid.hidden = false;
    $('baseMap').hidden = clear.hidden = $('centerMap').hidden = true;
    $('geoView').textContent = '区域供需';
    toggle.disabled = true;
    toggle.textContent = '高德地图';
  }
  function resize() {
    if (map && !preferGrid) map.resize?.();
  }
  layer.onchange = draw;
  clear.onclick = () => {
    const row = regions.get(selected)?.row;
    select(null);
    row?.focus({ preventScroll: true });
  };
  $('centerMap').onclick = center;
  toggle.onclick = () => {
    if (!map) return startMap();
    preferGrid = !preferGrid;
    draw();
    resize();
    center();
  };
  $('projection').onclick = () => {
    const on = document.body.classList.toggle('projecting');
    $('projection').textContent = on ? '退出投屏' : '投屏模式';
    resize();
  };
  return { update, reset, resize };
}
