desk.start(async user=>{
  const {byId,el,button,form,pager,run}=desk;
  const admin=user.role==='ADMIN';
  const edit=byId('edit'), query=byId('query'), category=query.elements.category;
  let current, page=0;
  function editor(item) {
    current=item;
    for (const name of ['category','title','content']) edit.elements[name].value=item?.[name]||'';
    for (const name of ['faq','published']) edit.elements[name].checked=!!item?.[name];
    byId('editor').hidden=false;
    edit.elements.category.focus();
  }
  async function save(item) {
    await ui.api('/guides','POST',item);
    byId('editor').hidden=true;
    ui.notice('指南已保存');
    await load(0);
  }
  if(admin) {
    byId('add').hidden=false;
    byId('add').onclick=()=>editor();
    byId('dismiss').onclick=()=>byId('editor').hidden=true;
    form(edit,f=>save({...f,id:current?.id,revision:current?.revision||0,faq:!!f.faq,published:!!f.published}));
  }
  async function load(n) {
    const filters=new URLSearchParams(new FormData(query));
    const result=await ui.api('/guides?'+filters+'&page='+n);
    page=n;
    category.replaceChildren(new Option('全部分类',''),...result.categories.map(c=>new Option(c,c)));
    category.value=result.categories.includes(filters.get('category'))?filters.get('category'):'';
    const list=byId('articles');
    list.replaceChildren();
    for(const item of result.items) {
      const row=el('details');
      row.append(el('summary',(item.faq?'常见问题 · ':'')+item.category+'　'+item.title+
        (admin && !item.published?'（未发布）':'')),el('p',item.content,'prose'),el('small',ui.date(item.updated_at),'muted'));
      if(admin) {
        const actions=el('div',null,'actions');
        actions.append(button('编辑',()=>editor(item)),button(item.published?'下架':'发布',
          ()=>save({...item,published:!item.published})));
        if(!item.published) actions.append(button('删除',async()=>{
          if(!confirm('删除《'+item.title+'》？'))return;
          await ui.api('/guides/'+item.id+'?revision='+item.revision,'DELETE');
          await load(0);
        }));
        row.append(actions);
      }
      list.append(row);
    }
    if(!result.items.length) list.append(el('p','没有匹配的指南','muted'));
    pager(byId('pages'),page,result.more,load);
  }
  form(query,()=>load(0));
  query.onchange=e=>{if(e.target.tagName==='SELECT')run(()=>load(0))};
  await load(0);
});
