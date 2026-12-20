desk.start(async user=>{
  if(user.role!=='ADMIN') return location.replace('/');
  const {byId,el,link,entry,pager,run}=desk;
  let alerts=0,issues=0,version=0;
  async function load() {
    const seq=++version;
    const data=await ui.api('/operations?page='+alerts+'&issuePage='+issues);
    if(seq!==version) return;
    const s=data.stats;
    byId('asOf').textContent='北京时间 · '+ui.date(Date.now());
    byId('metrics').replaceChildren();
    for (const [name,value] of [['下单量',s.total],['成交额',ui.money(s.gross)],['净收入',ui.money(s.gross-s.refunded)],
      ['在线司机',s.online],['取消单',s.cancelled],['取消率',(s.total?s.cancelled*100/s.total:0).toFixed(1)+'%']]) {
      const box=el('div',name,'metric');
      box.append(el('strong',value));
      byId('metrics').append(box);
    }
    const state={WAITING:'无人接单',FINISHED:'尚未收款',PAYMENT_REQUESTED:'逾期未付'};
    for(const kind of ['alerts','issues']) {
      const target=byId(kind), rows=kind==='alerts'?data.alerts:data.cases;
      target.replaceChildren();
      for(const row of rows.slice(0,15)) {
        const id=row.order_id||row.id;
        target.append(entry('#'+id+'　'+(state[row.status]||desk.cases[row.category]),
          ui.date(row.updated_at||row.created_at)+' · '+(row.note||row.origin_name+' → '+row.destination_name),
          link('查看行程 →','/journey.html?id='+id)));
      }
      if(!rows.length) target.append(el('p','当前没有待处理记录','muted'));
    }
    pager(byId('alertPager'),alerts,data.alerts.length>15,n=>{alerts=n;return load()});
    pager(byId('issuePager'),issues,data.cases.length>15,n=>{issues=n;return load()});
  }
  byId('refresh').onclick=()=>run(load);
  setInterval(()=>{if(!document.hidden)run(load)},30000);
  await load();
});
