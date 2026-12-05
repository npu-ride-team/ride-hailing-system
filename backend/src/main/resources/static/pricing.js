const el=id=>document.getElementById(id);
let token=sessionStorage.getItem('ride.token');
async function request(path,method='GET',body){const r=await fetch('/api'+path,{method,headers:{'Content-Type':'application/json',...(token?{Authorization:'Bearer '+token}:{})},...(body?{body:JSON.stringify(body)}:{})});const data=r.status===204?null:await r.json();if(!r.ok)throw Error(data?.message||'请求失败');return data;}
function show(id,data){el(id).textContent=JSON.stringify(data,null,2);}
function form(id,fn){el(id).onsubmit=async e=>{e.preventDefault();const button=e.submitter;button.disabled=true;try{await fn(Object.fromEntries(new FormData(e.target)));el('notice').textContent='操作成功';}catch(err){el('notice').textContent=err.message;}finally{button.disabled=false;}};}
function numeric(r,names){for(const name of names)r[name]=Number(r[name]);return r;}
async function identity(){const u=await request('/auth/me');el('identity').textContent=`${u.username} · ${u.role}`;el('admin').hidden=u.role!=='ADMIN';el('passenger').hidden=u.role!=='PASSENGER';await cities();}
async function cities(){show('cities',await request('/pricing/cities'));}
form('login',async r=>{const result=await request('/auth/login','POST',r);token=result.token;sessionStorage.setItem('ride.token',token);el('login').reset();await identity();});
form('city',async r=>{r.enabled=r.enabled==='true';await request('/pricing/cities','POST',r);await cities();});
form('rule',async r=>show('rules',await request('/pricing/rules','POST',numeric(r,['baseAmount','includedKm','perKm','perMinute']))));
form('history',async r=>show('rules',await request('/pricing/rules?cityCode='+encodeURIComponent(r.cityCode))));
form('quote',async r=>show('quoted',await request('/pricing/quotes','POST',numeric(r,['distanceKm','durationMinutes']))));
form('bill',async r=>{const id=r.orderId;delete r.orderId;show('billed',await request('/pricing/orders/'+encodeURIComponent(id)+'/bill','POST',numeric(r,['distanceKm','durationMinutes'])));});
form('getbill',async r=>show('billed',await request('/pricing/orders/'+encodeURIComponent(r.id)+'/bill')));
el('reload').onclick=()=>cities().catch(e=>el('notice').textContent=e.message);
if(token)identity().catch(e=>el('notice').textContent=e.message);

form('quotedorder',async r=>show('createdorder',await request('/quoted-orders','POST',r)));
