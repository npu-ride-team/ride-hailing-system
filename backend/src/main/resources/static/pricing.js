desk.start(async user=>{
  if(user.role!=='ADMIN') return location.replace('/');
  const order=new URLSearchParams(location.search).get('orderId');
  if(order && /^[1-9]\d*$/.test(order))return location.replace('/journey.html?id='+order);
  const {byId,entry,button,form,pager,run}=desk;
  const {api,money}=ui;
  const types=await api('/pricing/vehicles');
  const query=byId('cityQuery'),city=byId('city'),rule=byId('rule');
  byId('admin').hidden=false;
  let list=[],current,page=0;
  const state=c=>c.archived?'已归档':c.enabled && c.carTypes.length && c.lng!=null?'已开通':'待开通';
  function edit(c) {
    byId('area').hidden=false;
    byId('heading').textContent=c?'编辑运营范围':'新增城市';
    city.reset();
    city.elements.code.readOnly=!!c;
    city.elements.enabled.options[1].disabled=!c?.carTypes.length;
    if(c) {
      for(const k of ['name','code','lng','lat'])city.elements[k].value=c[k]??'';
      city.elements.radius.value=c.radius/1000;
      city.elements.enabled.value=String(state(c)==='已开通');
    }
    byId('area').scrollIntoView({block:'center'});
  }
  async function save(data) {
    await api('/pricing/cities','POST',data);
    byId('area').hidden=byId('tariff').hidden=true;
    ui.notice('运营城市已保存');
    await refresh();
  }
  function display(n) {
    const {q,sort,state:filter}=Object.fromEntries(new FormData(query));
    const rows=list.filter(c=>(c.name+c.code).toLowerCase().includes(q.trim().toLowerCase())&&(!filter || filter===state(c)));
    rows.sort((a,b)=>sort==='enabled'?Number(b.enabled)-Number(a.enabled):a[sort].localeCompare(b[sort],'zh-CN'));
    page=Math.max(0,Math.min(n,Math.ceil(rows.length/8)-1));
    const box=byId('cities');
    box.replaceChildren();
    if(!rows.length)box.textContent='没有匹配的城市';
    for(const c of rows.slice(page*8,page*8+8)) {
      const controls=[button(c.archived?'恢复并编辑':'编辑',()=>edit(c))];
      if(!c.archived) {
        controls.push(button('管理价格',()=>prices(c)));
        if(!c.enabled)controls.push(button('归档',()=>{
          if(confirm('确认归档'+c.name+'？历史订单和价格记录将保留。')) return save({...c,archived:true});
        }));
      }
      box.append(entry(c.name+' · '+c.code+'　'+state(c),
        (c.lng==null?'待配置范围':c.radius/1000+' 公里')+' · '+(c.carTypes.map(t=>types[t]).join('、')||'未配置价格'),...controls));
    }
    pager(byId('pager'),page,(page+1)*8<rows.length,display);
  }
  async function refresh() { list=await api('/pricing/cities');display(page); }
  async function prices(c) {
    const rules=await api('/pricing/rules?cityCode='+encodeURIComponent(c.code));
    current=c;
    byId('ruleTitle').textContent=c.name+' · 价格版本';
    byId('tariff').hidden=false;
    byId('prediction').textContent='';
    const select=rule.elements.vehicleType;
    select.replaceChildren(...Object.entries(types).map(([k,v])=>new Option(v,k)));
    function fill() {
      const r=rules.find(r=>r.vehicle_type===select.value);
      for(const [k,v] of Object.entries({baseAmount:r?.base_amount??10,includedKm:r?.included_km??3,perKm:r?.per_km??2,perMinute:r?.per_minute??0}))
        rule.elements[k].value=v;
      byId('prediction').textContent='';
    }
    select.onchange=fill;
    fill();
    ui.table('rules',['车型','版本','起步价','含公里数','每公里','每分钟','发布时间'],
      rules.map(r=>[types[r.vehicle_type]||r.vehicle_type+'（停用）',r.version,money(r.base_amount),r.included_km,
        money(r.per_km),money(r.per_minute),ui.date(r.created_at)]),'尚未发布价格版本');
    byId('tariff').scrollIntoView({block:'nearest'});
  }
  byId('newCity').onclick=()=>edit();
  byId('close').onclick=()=>byId('area').hidden=true;
  form(city,data=>save({...data,lng:Number(data.lng),lat:Number(data.lat),radius:Math.round(Number(data.radius)*1000),enabled:data.enabled==='true'}));
  form(query,()=>{page=0;return refresh()});
  query.oninput=()=>display(0);
  function values() {
    const {vehicleType,minutes,distanceKm,...data}=Object.fromEntries(new FormData(rule));
    for(const k in data)data[k]=Number(data[k]);
    return {rule:{...data,cityCode:current.code,vehicleType},minutes:Number(minutes),distanceKm:Number(distanceKm)};
  }
  rule.oninput=()=>byId('prediction').textContent='';
  byId('preview').onclick=()=>run(async()=>{
    if(!rule.reportValidity())return;
    const x=await api('/pricing/preview','POST',values());
    byId('prediction').textContent='起步 '+money(x.base)+' + 里程 '+money(x.mileage)+' + 时长 '+money(x.time)+' = '+money(x.total);
  });
  form(rule,async()=>{
    const data=values().rule;
    if(!confirm('为'+current.name+'发布新的'+types[data.vehicleType]+'价格？已出报价仍按原版本计费。'))return;
    await api('/pricing/rules','POST',data);
    await refresh();
    await prices(list.find(c=>c.code===current.code));
    ui.notice('新价格已发布，未开通的城市请编辑后开通');
  });
  await refresh();
});
