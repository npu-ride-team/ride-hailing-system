// 统一入口先校验当前标签页的身份，再装载相应的业务页面。
(async ({ page, entry }) => {
  if (!ui.token) return;
  const [user, integrated] = await Promise.all([ui.api('/auth/me'), ui.mode]);
  const home = {
    PASSENGER: '/passenger/',
    DRIVER: '/driver/workbench',
    ADMIN: '/admin/drivers/review',
  };
  if (!Object.hasOwn(home, user.role)) return ui.endSession('expired');
  if (!integrated) return location.replace(user.role === 'ADMIN' ? '/orders.html' : '/history.html');
  if (page !== 'funds' && page !== user.role.toLowerCase()) {
    return location.replace(home[user.role]);
  }
  if (page === 'funds') {
    const params = new URLSearchParams(location.search);
    const id = params.get('orderId');
    if (id !== null && !/^[1-9]\d{0,18}$/.test(id)) return location.replace('/history.html');
    if (!id && (user.role === 'PASSENGER' || params.get('view') === 'bills'))
      return location.replace('/history.html?status=COMPLETED');
  }
  await ui.identity(user);
  await import(entry);
})(document.currentScript.dataset).catch((error) => {
  if (error.name !== 'AbortError') ui.notice('页面暂时无法载入，请刷新重试。' + error.message, true);
});
