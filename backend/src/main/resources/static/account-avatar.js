function setupAvatar() {
  const get = (name) => document.getElementById(name);
  const dialog = get('cropper');
  const picker = get('avatarFile');
  const canvas = get('preview');
  const sliders = ['zoom', 'horizontal', 'vertical'].map(get);
  let source;
  function render() {
    const [zoom, horizontal, vertical] = sliders.map((s) => Number(s.value));
    const edge = Math.min(source.width, source.height) / zoom;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = 'white';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.drawImage(
      source,
      ((source.width - edge) * (horizontal + 1)) / 2,
      ((source.height - edge) * (vertical + 1)) / 2,
      edge,
      edge,
      0,
      0,
      canvas.width,
      canvas.height,
    );
  }
  get('chooseAvatar').onclick = () => picker.click();
  picker.onchange = async () => {
    const [file] = picker.files;
    picker.value = '';
    if (!file) return;
    if (!['image/jpeg', 'image/png'].includes(file.type) || file.size > 2 * 1024 * 1024)
      return ui.notice('请选择 2 MB 以内的 JPG 或 PNG 照片', true);
    try {
      source = await createImageBitmap(file);
      for (const slider of sliders) {
        slider.value = slider.defaultValue;
        slider.oninput = render;
      }
      render();
      dialog.showModal();
    } catch {
      ui.notice('图片无法读取，请重新选择。', true);
    }
  };
  dialog.onclose = () => source?.close();
  get('closeCrop').onclick = () => dialog.close();
  get('upload').onclick = async () => {
    get('upload').disabled = true;
    try {
      const profile = await ui.api('/identity/avatar', 'PUT', { image: canvas.toDataURL('image/jpeg', 0.92) });
      await ui.refreshAvatar(profile);
      ui.notice('头像已更新');
    } catch (error) {
      ui.notice(error.message, true);
    } finally {
      get('upload').disabled = false;
      dialog.close();
    }
  };
}
