function setupAvatar() {
  const get = (name) => document.getElementById(name);
  const dialog = get('cropper');
  const picker = get('avatarFile');
  const canvas = get('preview');
  const zoom = get('zoom');
  const axes = [get('horizontal'), get('vertical')];
  const reset = get('resetCrop');
  const upload = get('upload');
  const retry = get('avatarRetry');
  const status = get('cropStatus');
  let source, drag;
  let busy = false;

  function feedback(message = '', reload = false) {
    get('avatarStatus').textContent = message;
    retry.hidden = !reload;
    get('avatarFeedback').hidden = !message;
    if (reload) get('avatarFeedback').scrollIntoView({ block: 'nearest' });
  }

  function lock(active) {
    busy = active;
    for (const button of document.querySelectorAll('#chooseAvatar, #customPhoto, #portraits button')) {
      button.disabled = active;
    }
    picker.disabled = retry.disabled = active;
    if (!dialog.open && active) return;
    drag = null;
    zoom.disabled = reset.disabled = upload.disabled = get('closeCrop').disabled = active;
    dialog.setAttribute('aria-busy', String(active));
    upload.textContent = active ? '正在保存…' : '保存头像';
    if (dialog.open) render();
  }

  function bounds() {
    const edge = Math.min(source.width, source.height) / Number(zoom.value);
    return { edge, space: [source.width - edge, source.height - edge] };
  }

  function render() {
    const { edge, space } = bounds();
    get('zoomValue').value = Math.round(Number(zoom.value) * 100) + '%';
    const [x, y] = axes.map((slider, i) => {
      slider.disabled = busy || !space[i];
      return (space[i] * (Number(slider.value) + 1)) / 2;
    });
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = 'white';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.drawImage(source, x, y, edge, edge, 0, 0, canvas.width, canvas.height);
  }

  canvas.onpointerdown = (event) => {
    if (busy || !event.isPrimary || event.button !== 0) return;
    canvas.setPointerCapture(event.pointerId);
    drag = { id: event.pointerId, start: [event.clientX, event.clientY], values: axes.map((s) => Number(s.value)) };
  };
  canvas.onpointermove = (event) => {
    if (drag?.id !== event.pointerId) return;
    const { edge, space } = bounds();
    const coords = [event.clientX, event.clientY];
    axes.forEach((slider, i) => {
      if (!space[i]) return;
      const offset = ((coords[i] - drag.start[i]) * edge) / canvas.clientWidth;
      slider.value = String(drag.values[i] - (2 * offset) / space[i]);
    });
    render();
  };
  canvas.onlostpointercapture = () => (drag = null);
  for (const slider of [zoom, ...axes]) slider.oninput = render;
  function resetCrop() {
    for (const slider of [zoom, ...axes]) slider.value = slider.defaultValue;
    render();
  }
  reset.onclick = resetCrop;

  get('chooseAvatar').onclick = get('customPhoto').onclick = () => picker.click();
  picker.onchange = async () => {
    const [file] = picker.files;
    picker.value = '';
    if (!file || busy || dialog.open) return;
    if (!['image/jpeg', 'image/png'].includes(file.type) || file.size > 2 * 1024 * 1024)
      return ui.notice('请选择 2 MB 以内的 JPG 或 PNG 照片', true);
    lock(true);
    try {
      source = await createImageBitmap(file);
      status.textContent = '';
      resetCrop();
      dialog.showModal();
    } catch {
      source?.close();
      source = null;
      ui.notice('图片无法读取，请重新选择。', true);
    } finally {
      lock(false);
    }
  };
  function close() {
    drag = null;
    source.close();
    source = null;
    dialog.close();
  }
  dialog.oncancel = (event) => {
    event.preventDefault();
    if (!busy) close();
  };
  get('closeCrop').onclick = close;

  // 图片读取失败不影响已完成的保存。重试时读取最新资料，不再发起上传。
  async function refresh(profile) {
    try {
      await ui.refreshAvatar(profile);
      feedback();
      ui.notice('头像已更新');
    } catch {
      feedback('头像已保存，暂时无法显示新头像。', true);
    }
  }
  retry.onclick = async () => {
    if (busy) return;
    lock(true);
    try {
      retry.textContent = '正在加载…';
      await refresh();
    } finally {
      retry.textContent = '重新加载头像';
      lock(false);
    }
  };

  async function save(prepare) {
    if (busy) return;
    lock(true);
    ui.notice('');
    status.textContent = '';
    try {
      const image = await prepare();
      const profile = await ui.api('/identity/avatar', 'PUT', { image });
      if (!profile?.avatarId) throw Error('未收到保存结果，请核对头像后再试。');
      if (dialog.open) close();
      await refresh(profile);
    } catch (error) {
      if (dialog.open) status.textContent = error.message;
      else ui.notice(error.message, true);
    } finally {
      lock(false);
    }
  }
  upload.onclick = () => save(() => canvas.toDataURL('image/jpeg', 0.92));

  const palette = [
    ['唐小天', '#f9dfba'],
    ['青衫书生', '#c4e1d8'],
    ['飞花仕女', '#f5d1c4'],
    ['长安侠客', '#f1dba4'],
    ['踏青书生', '#abd4c7', 55],
    ['紫衣仕女', '#f5cedf', 285],
    ['青衣侠客', '#8cb5bf', 170],
  ];
  for (const [i, [name, bg, hue]] of palette.entries()) {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'ink-link';
    button.title = name;
    const image = new Image();
    image.alt = name;
    if (hue) image.style.filter = 'hue-rotate(' + hue + 'deg)';
    image.src = i ? '/portrait-' + (((i - 1) % 3) + 1) + '.svg' : '/tang/tang.png';
    image.style.backgroundColor = bg;
    button.append(image);
    get('portraits').append(button);
    button.onclick = () => {
      if (busy || dialog.open || !confirm('使用“' + name + '”作为你的头像？')) return;
      return save(async () => {
        try {
          await image.decode();
        } catch {
          throw Error('预设头像加载失败，请刷新后重试。');
        }
        const tile = document.createElement('canvas');
        tile.width = tile.height = 384;
        const ctx = tile.getContext('2d');
        ctx.fillStyle = bg;
        ctx.fillRect(0, 0, 384, 384);
        ctx.filter = image.style.filter || 'none';
        ctx.drawImage(image, 0, 0, 384, 384);
        return tile.toDataURL('image/jpeg', 0.94);
      });
    };
  }
}
