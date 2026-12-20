desk.start(async user=>{
  const {byId,el,entry,button,link,run}=desk;
  let only=false, newest, cursor;
  async function mark(id,through) {
    await ui.api('/inbox/'+id+'/read?through='+through,'POST');
    window.dispatchEvent(new Event('inbox-change'));
    await load();
  }
  async function load(append=false) {
    const data=await ui.api('/inbox?unread='+only+(append?'&before='+cursor:''));
    const list=byId('letters');
    if(!append){
      list.replaceChildren();
      newest=data.items[0]?.id;
      byId('tools').replaceChildren(button(only?'查看全部':'只看未读（'+data.unread+'）',()=>{
        only=!only;
        return load();
      }),button('刷新',()=>load()));
      if(newest && data.unread) byId('tools').append(button('全部已读',()=>mark(newest,true)));
    }
    for (const item of data.items) {
      const id=item.order_id;
      const href=id?'/journey.html?id='+id:
        item.topic.includes('审核') && user.role==='ADMIN'?'/admin/drivers/review':
        item.topic.includes('提现')?'/finance.html':user.role==='DRIVER'?'/drivers-docs.html':'/account.html';
      const row=entry(item.topic,ui.date(item.created_at),link('查看',href));
      row.firstChild.append(el('p',item.content));
      if (!item.read_at) row.lastChild.append(button('标为已读',()=>mark(item.id,false)));
      list.append(row);
      cursor=item.id;
    }
    if(!list.children.length) list.append(el('p',only?'没有未读消息':'暂无消息','muted'));
    byId('more').replaceChildren();
    if(data.more) byId('more').append(button('加载更多',()=>load(true)));
  }
  await load();
  window.addEventListener('online',()=>run(()=>load()));
});
