// Tang Xiaotian: articulated toy horse. All meshes use local geometry, no CDN or model downloads.
import * as T from 'three';

export function horse(canvas) {
  const gl = canvas.getContext('webgl2', { alpha: true, antialias: true, powerPreference: 'low-power' });
  if (!gl) throw Error('WebGL2 unavailable');
  const renderer = new T.WebGLRenderer({ canvas, context: gl, alpha: true, antialias: true });
  const size = canvas.id === 'fittingHorse' ? 512 : Math.min(320, Math.max(176, Math.ceil(110 * devicePixelRatio)));
  renderer.setSize(size, size, false);
  renderer.outputColorSpace = T.SRGBColorSpace;
  const scene = new T.Scene();
  const camera = new T.OrthographicCamera(-2, 2, 2, -2, 0.1, 30);
  camera.position.set(0, 0.5, 9);
  camera.lookAt(0, 0, 0);
  const group = (parent, x = 0, y = 0, z = 0) => {
    const g = new T.Group();
    g.position.set(x, y, z);
    parent.add(g);
    return g;
  };
  const root = group(scene),
    body = group(root, 0, -0.75),
    head = group(root, 0, 0.31, 0.09);
  const ivory = 0xfff5de,
    milk = 0xfffdf6,
    rose = 0xff9277,
    pink = 0xffc4ad,
    espresso = 0x351723,
    brown = 0x773726,
    vermilion = 0xdf3323,
    ruby = 0x9e1522,
    gold = 0xffbb43,
    pale = 0xffdf88,
    jade = 0x00887f,
    ink = 0x20203e,
    blue = 0x333354;
  const sphere = new T.SphereGeometry(1, 32, 24);
  const mats = new Map();
  function material(c) {
    if (!mats.has(c))
      mats.set(
        c,
        new T.MeshStandardMaterial({
          color: c,
          roughness: c === espresso ? 0.21 : 0.54,
          metalness: c === gold || c === pale ? 0.32 : 0,
        }),
      );
    return mats.get(c);
  }
  function mesh(parent, geometry, color, x, y, z) {
    const part = new T.Mesh(geometry, material(color));
    part.position.set(x, y, z);
    parent.add(part);
    return part;
  }
  function egg(p, c, x, y, z, a, b = a, d = a, tilt = 0) {
    const m = mesh(p, sphere, c, x, y, z);
    m.scale.set(a, b, d);
    m.rotation.z = tilt;
    return m;
  }
  function stroke(p, c, r, ...points) {
    const path = new T.CatmullRomCurve3(points.map((a) => new T.Vector3(...a)));
    return mesh(p, new T.TubeGeometry(path, Math.max(10, points.length * 4), r, 8, false), c, 0, 0, 0);
  }
  function band(p, c, y, w, d, r) {
    const m = mesh(p, new T.TorusGeometry(w, r, 10, 56), c, 0, y, 0);
    m.rotation.x = Math.PI / 2;
    m.scale.y = d / w;
    return m;
  }
  // Silk robe, crossed lapels, jade clasp, pleated sleeves, gilt boots.
  egg(body, ruby, 0, -0.23, 0, 0.66, 0.36, 0.49);
  egg(body, vermilion, 0, 0.11, 0, 0.63, 0.7, 0.49);
  band(body, gold, -0.34, 0.61, 0.47, 0.036);
  band(body, ink, -0.19, 0.644, 0.5, 0.071);
  band(body, gold, -0.13, 0.64, 0.5, 0.019);
  egg(body, gold, 0, -0.18, 0.53, 0.14, 0.112, 0.04);
  egg(body, jade, 0, -0.18, 0.562, 0.082, 0.071, 0.027);
  for (const s of [-1, 1]) {
    stroke(body, pale, 0.069, [s * 0.43, 0.48, 0.27], [s * 0.28, 0.28, 0.44], [0, 0.08, 0.485]);
    stroke(body, ruby, 0.038, [s * 0.47, 0.45, 0.27], [s * 0.34, 0.24, 0.44], [s * 0.03, 0.02, 0.49]);
    egg(body, ivory, s * 0.313, -0.49, 0.024, 0.2, 0.286, 0.205, s * 0.12);
    egg(body, espresso, s * 0.34, -0.694, 0.12, 0.224, 0.178, 0.235);
    egg(body, gold, s * 0.34, -0.6, 0.12, 0.218, 0.055, 0.23);
    const arm = group(body, s * 0.47, 0.308, 0);
    arm.name = s === -1 ? 'wave' : 'rest';
    egg(arm, ruby, 0, -0.22, 0, 0.223, 0.36, 0.25);
    egg(arm, vermilion, 0, -0.29, 0.055, 0.235, 0.285, 0.25);
    egg(arm, pale, 0, -0.465, 0.066, 0.249, 0.094, 0.254);
    egg(arm, jade, 0, -0.513, 0.066, 0.239, 0.062, 0.232);
    egg(arm, ivory, 0, -0.598, 0.08, 0.166, 0.172, 0.178);
    egg(arm, brown, 0, -0.699, 0.096, 0.151, 0.108, 0.157);
    // Curled cloud motif.
    stroke(
      body,
      pale,
      0.018,
      [s * 0.17, -0.03, 0.503],
      [s * 0.29, 0.01, 0.473],
      [s * 0.39, 0.086, 0.411],
      [s * 0.35, 0.132, 0.42],
      [s * 0.31, 0.095, 0.439],
    );
    arm.rotation.x = -0.52;
    arm.rotation.z = s * 0.55;
  }
  // Broad cheek line, soft muzzle and raised nose bridge.
  egg(head, ivory, 0, 0.014, 0, 1.006, 0.917, 0.808);
  egg(head, milk, 0, -0.174, 0.093, 0.979, 0.726, 0.787);
  egg(head, ivory, 0, -0.33, 0.58, 0.648, 0.554, 0.481);
  egg(head, pink, 0, -0.41, 0.79, 0.592, 0.377, 0.331);
  const ears = [],
    eyes = [],
    irises = [];
  for (const s of [-1, 1]) {
    const ear = group(head, s * 0.739, 0.499, -0.102);
    ears.push(ear);
    egg(ear, ivory, 0, 0.235, 0, 0.208, 0.46, 0.185);
    egg(ear, rose, 0, 0.26, 0.11, 0.138, 0.331, 0.088);
    egg(ear, pink, 0, 0.22, 0.16, 0.084, 0.21, 0.049);
    egg(head, rose, s * 0.685, -0.218, 0.663, 0.145, 0.075, 0.037, s * 0.105);
    for (let i = 0; i < 2; i++) egg(head, pink, s * (0.655 + i * 0.057), -0.2, 0.701, 0.012, 0.032, 0.01, -0.35);
    const eye = group(head, s * 0.474, 0.058, 0.709);
    eye.rotation.y = s * 0.37;
    eyes.push(eye);
    egg(eye, brown, 0, 0.016, 0, 0.2, 0.257, 0.102);
    egg(eye, milk, 0, -0.001, 0.006, 0.193, 0.241, 0.111);
    const iris = group(eye, -s * 0.013, 0, 0.047);
    irises.push(iris);
    egg(iris, espresso, 0, 0.006, 0, 0.165, 0.229, 0.101);
    egg(iris, 0xb95c21, 0, -0.097, 0.046, 0.132, 0.118, 0.052);
    egg(iris, 0x211321, 0, 0.034, 0.038, 0.146, 0.18, 0.079);
    egg(iris, 0xffffff, -0.066, 0.115, 0.104, 0.064, 0.067, 0.025);
    egg(iris, 0xfff5e2, 0.075, 0.008, 0.115, 0.029, 0.031, 0.014);
    stroke(head, brown, 0.029, [s * 0.355, 0.364, 0.734], [s * 0.475, 0.416, 0.65], [s * 0.59, 0.362, 0.606]);
    egg(head, 0xb25e50, s * 0.212, -0.339, 1.092, 0.048, 0.069, 0.024, s * 0.42);
    egg(head, 0xffd4b6, s * 0.207, -0.318, 1.115, 0.016, 0.018, 0.008);
  }
  const mouth = group(head, 0, -0.536, 1.092);
  stroke(
    mouth,
    0x73242b,
    0.02,
    [-0.143, 0.018, -0.022],
    [-0.069, -0.024, 0.002],
    [0, -0.038, 0.002],
    [0.069, -0.024, 0.002],
    [0.143, 0.018, -0.022],
  );
  egg(mouth, 0x822532, 0, -0.033, -0.014, 0.116, 0.056, 0.035);
  egg(mouth, 0xff7063, 0, -0.059, 0.012, 0.071, 0.026, 0.015);
  // Swept mane peeks out under the court cap.
  for (const s of [-1, 1]) {
    egg(head, 0xf1c47f, s * 0.815, 0.347, 0.29, 0.164, 0.307, 0.214, s * 0.29);
    egg(head, ivory, s * 0.797, 0.37, 0.332, 0.152, 0.28, 0.218, s * 0.29);
  }
  egg(head, 0xf8cb88, 0.014, 0.549, 0.588, 0.251, 0.319, 0.134, -0.65);
  egg(head, ivory, 0.022, 0.582, 0.61, 0.236, 0.318, 0.135, -0.65);
  egg(head, milk, -0.127, 0.603, 0.574, 0.15, 0.303, 0.136, -0.72);
  const cap = group(head, 0, 0.79, -0.055);
  for (const s of [-1, 1]) {
    egg(cap, ink, s * 0.174, 0.204, -0.052, 0.465, 0.363, 0.49);
    egg(cap, blue, s * 0.188, 0.227, -0.046, 0.416, 0.342, 0.473);
    egg(cap, ink, s * 0.844, 0.063, -0.23, 0.574, 0.121, 0.115, s * 0.19);
    egg(cap, gold, s * 1.366, 0.166, -0.225, 0.067, 0.096, 0.11, s * 0.19);
    egg(cap, vermilion, s * 1.366, 0.166, -0.129, 0.035, 0.051, 0.023);
  }
  egg(cap, ink, 0, 0.047, 0, 0.791, 0.21, 0.643);
  band(cap, gold, 0.01, 0.783, 0.641, 0.03);
  band(cap, vermilion, 0.103, 0.75, 0.61, 0.05);
  egg(cap, gold, 0, 0.072, 0.716, 0.158, 0.16, 0.057);
  egg(cap, jade, 0, 0.071, 0.764, 0.103, 0.107, 0.046);
  egg(cap, 0x9effdb, -0.033, 0.109, 0.808, 0.023);
  egg(cap, gold, 0, 0.57, -0.064, 0.125, 0.108, 0.125);
  egg(cap, vermilion, 0, 0.649, -0.064, 0.079);
  const tassel = group(cap, 1.358, 0.115, -0.19);
  stroke(tassel, gold, 0.016, [0, 0, 0], [0, -0.073, 0], [0, -0.16, 0.01]);
  egg(tassel, jade, 0, -0.128, 0, 0.063);
  egg(tassel, vermilion, 0, -0.275, 0.01, 0.073, 0.146, 0.065);
  egg(tassel, gold, 0, -0.205, 0.013, 0.077, 0.028, 0.068);
  const flower = group(head, 0.55, 0.84, 0.55),
    party = group(head, 0, 0.87, 0),
    crown = group(head, 0, 0.82, 0.01);
  for (let i = 0; i < 6; i++) {
    const a = (i * Math.PI) / 3;
    egg(flower, 0xff7290, 0.17 * Math.cos(a), 0.17 * Math.sin(a), 0.08, 0.137, 0.104, 0.072, a);
  }
  egg(flower, gold, 0, 0, 0.16, 0.108);
  egg(flower, 0x349674, -0.27, -0.09, 0, 0.225, 0.076, 0.06, 0.4);
  mesh(party, new T.ConeGeometry(0.46, 0.765, 36), 0x5996d6, 0, 0.34, 0);
  for (let i = 0; i < 3; i++)
    band(party, i === 1 ? pink : pale, 0.06 + 0.18 * i, 0.41 - 0.105 * i, 0.41 - 0.105 * i, 0.037);
  egg(party, gold, 0, 0.75, 0, 0.105);
  band(crown, gold, 0.07, 0.63, 0.55, 0.085);
  for (let i = -2; i <= 2; i++) {
    const z = 0.54 * Math.cos(i * 0.54),
      x = 0.63 * Math.sin(i * 0.54);
    mesh(crown, new T.ConeGeometry(0.17, 0.43 - 0.055 * Math.abs(i), 6), gold, x, 0.22, z);
    egg(crown, jade, x, 0.43 - 0.028 * Math.abs(i), z, 0.065);
  }
  let motion = true,
    turn = 0;
  const palettes = {
    red: [vermilion, ruby],
    jade: [0x048b86, 0x004b56],
    blue: [0x3769b6, 0x19265a],
    purple: [0x9e58ae, 0x592569],
    honey: [0xffa526, 0x984118],
  };
  function dress(style = {}) {
    const [a, b] = palettes[style.outfit] || palettes.red;
    material(vermilion).color.setHex(a);
    material(ruby).color.setHex(b);
    const hat = style.hat || 'court';
    cap.visible = hat === 'court';
    flower.visible = hat === 'flower';
    party.visible = hat === 'party';
    crown.visible = hat === 'crown';
    motion = style.motion !== false;
  }
  dress();
  const tail = group(body, 0.36, -0.25, -0.34);
  for (let i = 0; i < 3; i++)
    egg(
      tail,
      i === 1 ? 0xffd195 : ivory,
      0.39 + i * 0.104,
      0.03 + i * 0.084,
      -0.12,
      0.186,
      0.432,
      0.173,
      -0.99 + i * 0.14,
    );
  const hand = body.getObjectByName('wave'),
    rest = body.getObjectByName('rest');
  scene.add(new T.HemisphereLight(0xf4f8ff, 0xffdfce, 1.42));
  for (const [x, y, z, p, c] of [
    [-4, 6, 5, 1.72, 0xfff6eb],
    [4, 3, -4, 2.75, 0xffe4af],
    [3, 1, 4, 0.4, 0xc5dfff],
  ]) {
    const lamp = new T.DirectionalLight(c, p);
    lamp.position.set(x, y, z);
    scene.add(lamp);
  }
  let state = 'wave',
    since = performance.now(),
    px = 0,
    py = 0,
    next = 0,
    raf,
    shown = true;
  const reduce = matchMedia('(prefers-reduced-motion: reduce)');
  function draw(now) {
    const t = reduce.matches || !motion ? 0 : now / 1000,
      age = (now - since) / 1000;
    const wave = state === 'wave' && age < 2.2,
      happy = state === 'happy' && age < 1.6;
    const think = state === 'thinking',
      listen = state === 'listen',
      drag = state === 'drag';
    const k = Math.sin(t * 2.7),
      shake = reduce.matches || !motion ? 0 : Math.sin(age * 8);
    root.position.y = -0.022 + 0.044 * k + (happy ? 0.14 * Math.abs(shake) : 0);
    root.rotation.y = -0.2 + 0.078 * Math.sin(t * 1.2);
    root.rotation.z = drag ? 0.2 * shake : 0.025 * k;
    head.rotation.y = 0.12 + 0.09 * Math.sin(t * 1.42) + px * 0.31 + (think ? -0.25 : 0);
    head.rotation.x = 0.026 + 0.04 * k + py * 0.16 + (happy ? 0.14 * shake : think ? -0.17 : 0);
    head.rotation.z = (listen || think ? 0.155 : 0.042) * Math.sin(t * 1.73) + (listen ? 0.19 : 0);
    head.position.y = 0.31 + 0.022 * k;
    const blink = Math.min(1, Math.abs(((t + 1.5) % 3.7) - 1.85) * 10 + 0.045);
    eyes.forEach((eye, i) => {
      eye.scale.y = blink;
      irises[i].position.x = (i ? -0.013 : 0.013) + px * 0.025;
      irises[i].position.y = -py * 0.018 + (think ? 0.023 : 0);
      ears[i].rotation.z =
        (i ? -1 : 1) * (0.47 + 0.052 * Math.sin(4 * t + i) + 0.146 * Math.pow(Math.cos(t * 1.3 + i), 18));
    });
    mouth.scale.y = happy ? 1.7 : listen ? 0.48 : 1 + 0.13 * k;
    hand.rotation.z = T.MathUtils.lerp(
      hand.rotation.z,
      wave || happy ? -1.91 + 0.28 * shake : drag ? -1.35 : -0.57 + 0.12 * k,
      0.27,
    );
    hand.position.z = wave || happy ? 0.22 : 0;
    rest.rotation.z = T.MathUtils.lerp(
      rest.rotation.z,
      happy ? 1.92 + 0.3 * shake : drag ? 1.35 : 0.51 - 0.13 * k,
      0.24,
    );
    tassel.rotation.z = 0.23 * Math.sin(t * 3.6);
    tail.rotation.z = 0.28 * Math.sin(t * 3.49);
    const progress = Math.min(1, age / 1.7),
      arc = reduce.matches || !motion ? 0 : Math.sin(progress * Math.PI);
    root.rotation.y += turn;
    if (state === 'spin' && motion && !reduce.matches)
      root.rotation.y += Math.PI * 2 * progress * progress * (3 - 2 * progress);
    if (state === 'sleep') {
      head.rotation.x += arc * 0.38;
      eyes.forEach((e) => (e.scale.y = Math.max(0.04, e.scale.y - arc)));
      mouth.scale.y += arc * 2;
    }
    if (state === 'pet') {
      head.rotation.z += arc * 0.24;
      head.rotation.x += arc * Math.sin(age * 12) * 0.11;
      tail.rotation.z += arc * Math.sin(age * 15) * 0.42;
    }
    if (state === 'stretch') {
      hand.rotation.z -= arc * 1.6;
      rest.rotation.z += arc * 1.6;
      head.rotation.x -= arc * 0.22;
    }
    renderer.render(scene, camera);
  }
  function frame(n) {
    if (!shown || document.hidden || gl.isContextLost()) return;
    if (n >= next) {
      draw(n);
      next = n + (state === 'idle' ? 80 : 42);
    }
    if (!(reduce.matches || !motion)) raf = requestAnimationFrame(frame);
  }
  function restart() {
    cancelAnimationFrame(raf);
    next = 0;
    frame(performance.now());
  }
  document.addEventListener('visibilitychange', restart);
  canvas.addEventListener('webglcontextrestored', restart);
  reduce.addEventListener('change', restart);
  new IntersectionObserver(([e]) => {
    shown = e.isIntersecting;
    restart();
  }).observe(canvas);
  restart();
  return {
    dress(style) {
      dress(style);
      restart();
    },
    turn(angle) {
      turn = angle;
      restart();
    },
    pose(name) {
      state = name;
      since = performance.now();
      restart();
    },
    look(x, y) {
      if (!(reduce.matches || !motion)) {
        px = x;
        py = y;
      }
    },
  };
}
