// Tang Xiaotian: articulated toy horse. All meshes use local geometry, no CDN or model downloads.
import * as T from 'three'

export function horse(canvas) {
  const gl = canvas.getContext('webgl2', {alpha:true, antialias:true, powerPreference:'low-power'})
  if (!gl) throw Error('WebGL2 unavailable')
  const renderer = new T.WebGLRenderer({canvas,context:gl,alpha:true,antialias:true})
  const size=canvas.id==="fittingHorse"?512:Math.min(320,Math.max(176,Math.ceil(110*devicePixelRatio)))
  renderer.setSize(size,size,false)
  renderer.outputColorSpace = T.SRGBColorSpace
  const scene = new T.Scene()
  const camera = new T.OrthographicCamera(-2,2,2,-2,.1,30)
  camera.position.set(0,.5,9)
  camera.lookAt(0,0,0)
  const group=(parent,x=0,y=0,z=0)=>{
    const g=new T.Group();g.position.set(x,y,z);parent.add(g);return g
  }
  const root=group(scene), body=group(root,0,-.75), head=group(root,0,.31,.09)
  const ivory=0xfff5de, milk=0xfffdf6, rose=0xff9277, pink=0xffc4ad, espresso=0x351723,
    brown=0x773726, vermilion=0xdf3323, ruby=0x9e1522, gold=0xffbb43, pale=0xffdf88,
    jade=0x00887f, ink=0x20203e, blue=0x333354
  const sphere = new T.SphereGeometry(1,32,24)
  const mats = new Map()
  function material(c) {
    if (!mats.has(c)) mats.set(c,new T.MeshStandardMaterial({color:c,
      roughness:c===espresso?.21:.54,metalness:c===gold||c===pale?.32:0}))
    return mats.get(c)
  }
  function mesh(parent,geometry,color,x,y,z) {
    const part=new T.Mesh(geometry,material(color))
    part.position.set(x,y,z);parent.add(part);return part
  }
  function egg(p,c,x,y,z,a,b=a,d=a,tilt=0) {
    const m=mesh(p,sphere,c,x,y,z);m.scale.set(a,b,d);m.rotation.z=tilt;return m
  }
  function stroke(p,c,r,...points) {
    const path=new T.CatmullRomCurve3(points.map(a=>new T.Vector3(...a)))
    return mesh(p,new T.TubeGeometry(path,Math.max(10,points.length*4),r,8,false),c,0,0,0)
  }
  function band(p,c,y,w,d,r) {
    const m=mesh(p,new T.TorusGeometry(w,r,10,56),c,0,y,0)
    m.rotation.x=Math.PI/2;m.scale.y=d/w;return m
  }
  // Silk robe, crossed lapels, jade clasp, pleated sleeves, gilt boots.
  egg(body,ruby,0,-.23,0,.66,.36,.49)
  egg(body,vermilion,0,.11,0,.63,.70,.49)
  band(body,gold,-.34,.61,.47,.036)
  band(body,ink,-.19,.644,.50,.071)
  band(body,gold,-.13,.64,.50,.019)
  egg(body,gold,0,-.18,.53,.14,.112,.04)
  egg(body,jade,0,-.18,.562,.082,.071,.027)
  for(const s of [-1,1]){
    stroke(body,pale,.069,[s*.43,.48,.27],[s*.28,.28,.44],[0,.08,.485])
    stroke(body,ruby,.038,[s*.47,.45,.27],[s*.34,.24,.44],[s*.03,.02,.49])
    egg(body,ivory,s*.313,-.49,.024,.2,.286,.205,s*.12)
    egg(body,espresso,s*.34,-.694,.12,.224,.178,.235)
    egg(body,gold,s*.34,-.60,.12,.218,.055,.23)
    const arm=group(body,s*.47,.308,0)
    arm.name=s===-1?'wave':'rest'
    egg(arm,ruby,0,-.22,0,.223,.36,.25)
    egg(arm,vermilion,0,-.29,.055,.235,.285,.25)
    egg(arm,pale,0,-.465,.066,.249,.094,.254)
    egg(arm,jade,0,-.513,.066,.239,.062,.232)
    egg(arm,ivory,0,-.598,.08,.166,.172,.178)
    egg(arm,brown,0,-.699,.096,.151,.108,.157)
    // Curled cloud motif.
    stroke(body,pale,.018,[s*.17,-.03,.503],[s*.29,.01,.473],[s*.39,.086,.411],[s*.35,.132,.42],[s*.31,.095,.439])
    arm.rotation.x=-.52
    arm.rotation.z=s*.55
  }
  // Broad cheek line, soft muzzle and raised nose bridge.
  egg(head,ivory,0,.014,0,1.006,.917,.808)
  egg(head,milk,0,-.174,.093,.979,.726,.787)
  egg(head,ivory,0,-.33,.58,.648,.554,.481)
  egg(head,pink,0,-.41,.79,.592,.377,.331)
  const ears=[],eyes=[],irises=[]
  for(const s of [-1,1]) {
    const ear=group(head,s*.739,.499,-.102)
    ears.push(ear)
    egg(ear,ivory,0,.235,0,.208,.46,.185)
    egg(ear,rose,0,.26,.11,.138,.331,.088)
    egg(ear,pink,0,.22,.16,.084,.21,.049)
    egg(head,rose,s*.685,-.218,.663,.145,.075,.037,s*.105)
    for(let i=0;i<2;i++) egg(head,pink,s*(.655+i*.057),-.20,.701,.012,.032,.01,-.35)
    const eye=group(head,s*.474,.058,.709)
    eye.rotation.y=s*.37;eyes.push(eye)
    egg(eye,brown,0,.016,0,.20,.257,.102)
    egg(eye,milk,0,-.001,.006,.193,.241,.111)
    const iris=group(eye,-s*.013,0,.047);irises.push(iris)
    egg(iris,espresso,0,.006,0,.165,.229,.101)
    egg(iris,0xb95c21,0,-.097,.046,.132,.118,.052)
    egg(iris,0x211321,0,.034,.038,.146,.18,.079)
    egg(iris,0xffffff,-.066,.115,.104,.064,.067,.025)
    egg(iris,0xfff5e2,.075,.008,.115,.029,.031,.014)
    stroke(head,brown,.029,[s*.355,.364,.734],[s*.475,.416,.65],[s*.59,.362,.606])
    egg(head,0xb25e50,s*.212,-.339,1.092,.048,.069,.024,s*.42)
    egg(head,0xffd4b6,s*.207,-.318,1.115,.016,.018,.008)
  }
  const mouth=group(head,0,-.536,1.092)
  stroke(mouth,0x73242b,.02,[-.143,.018,-.022],[-.069,-.024,.002],[0,-.038,.002],[.069,-.024,.002],[.143,.018,-.022])
  egg(mouth,0x822532,0,-.033,-.014,.116,.056,.035)
  egg(mouth,0xff7063,0,-.059,.012,.071,.026,.015)
  // Swept mane peeks out under the court cap.
  for (const s of [-1,1]) {
    egg(head,0xf1c47f,s*.815,.347,.29,.164,.307,.214,s*.29)
    egg(head,ivory,s*.797,.37,.332,.152,.28,.218,s*.29)
  }
  egg(head,0xf8cb88,.014,.549,.588,.251,.319,.134,-.65)
  egg(head,ivory,.022,.582,.61,.236,.318,.135,-.65)
  egg(head,milk,-.127,.603,.574,.15,.303,.136,-.72)
  const cap=group(head,0,.79,-.055)
  for (const s of [-1,1]) {
    egg(cap,ink,s*.174,.204,-.052,.465,.363,.49)
    egg(cap,blue,s*.188,.227,-.046,.416,.342,.473)
    egg(cap,ink,s*.844,.063,-.23,.574,.121,.115,s*.19)
    egg(cap,gold,s*1.366,.166,-.225,.067,.096,.11,s*.19)
    egg(cap,vermilion,s*1.366,.166,-.129,.035,.051,.023)
  }
  egg(cap,ink,0,.047,0,.791,.21,.643)
  band(cap,gold,.01,.783,.641,.03)
  band(cap,vermilion,.103,.75,.61,.05)
  egg(cap,gold,0,.072,.716,.158,.16,.057)
  egg(cap,jade,0,.071,.764,.103,.107,.046)
  egg(cap,0x9effdb,-.033,.109,.808,.023)
  egg(cap,gold,0,.57,-.064,.125,.108,.125)
  egg(cap,vermilion,0,.649,-.064,.079)
  const tassel=group(cap,1.358,.115,-.19)
  stroke(tassel,gold,.016,[0,0,0],[0,-.073,0],[0,-.16,.01])
  egg(tassel,jade,0,-.128,0,.063)
  egg(tassel,vermilion,0,-.275,.01,.073,.146,.065)
  egg(tassel,gold,0,-.205,.013,.077,.028,.068)
  const flower=group(head,.55,.84,.55), party=group(head,0,.87,0), crown=group(head,0,.82,.01)
  for(let i=0;i<6;i++){
    const a=i*Math.PI/3
    egg(flower,0xff7290,.17*Math.cos(a),.17*Math.sin(a),.08,.137,.104,.072,a)
  }
  egg(flower,gold,0,0,.16,.108)
  egg(flower,0x349674,-.27,-.09,0,.225,.076,.06,.4)
  mesh(party,new T.ConeGeometry(.46,.765,36),0x5996d6,0,.34,0)
  for(let i=0;i<3;i++)band(party,i===1?pink:pale,.06+.18*i,.41-.105*i,.41-.105*i,.037)
  egg(party,gold,0,.75,0,.105)
  band(crown,gold,.07,.63,.55,.085)
  for(let i=-2;i<=2;i++){
    const z=.54*Math.cos(i*.54),x=.63*Math.sin(i*.54)
    mesh(crown,new T.ConeGeometry(.17,.43-.055*Math.abs(i),6),gold,x,.22,z)
    egg(crown,jade,x,.43-.028*Math.abs(i),z,.065)
  }
  let motion=true,turn=0
  const palettes={red:[vermilion,ruby],jade:[0x048b86,0x004b56],blue:[0x3769b6,0x19265a],purple:[0x9e58ae,0x592569],honey:[0xffa526,0x984118]}
  function dress(style={}){
    const [a,b]=palettes[style.outfit]||palettes.red
    material(vermilion).color.setHex(a);material(ruby).color.setHex(b)
    const hat=style.hat||'court'
    cap.visible=hat==='court';flower.visible=hat==='flower';party.visible=hat==='party';crown.visible=hat==='crown'
    motion=style.motion!==false
  }
  dress()
  const tail=group(body,.36,-.25,-.34)
  for(let i=0;i<3;i++)egg(tail,i===1?0xffd195:ivory,.39+i*.104,.03+i*.084,-.12,.186,.432,.173,-.99+i*.14)
  const hand=body.getObjectByName('wave'),rest=body.getObjectByName('rest')
  scene.add(new T.HemisphereLight(0xf4f8ff,0xffdfce,1.42))
  for(const [x,y,z,p,c] of [[-4,6,5,1.72,0xfff6eb],[4,3,-4,2.75,0xffe4af],[3,1,4,.4,0xc5dfff]]) {
    const lamp=new T.DirectionalLight(c,p);lamp.position.set(x,y,z);scene.add(lamp)
  }
  let state='wave',since=performance.now(),px=0,py=0,next=0,raf,shown=true
  const reduce=matchMedia('(prefers-reduced-motion: reduce)')
  function draw(now) {
    const t=(reduce.matches||!motion)?0:now/1000,age=(now-since)/1000
    const wave=state==='wave'&&age<2.2, happy=state==='happy'&&age<1.6
    const think=state==='thinking',listen=state==='listen', drag=state==='drag'
    const k=Math.sin(t*2.7), shake=(reduce.matches||!motion)?0:Math.sin(age*8)
    root.position.y=-.022+.044*k+(happy?.14*Math.abs(shake):0)
    root.rotation.y=-.20+.078*Math.sin(t*1.2)
    root.rotation.z=drag?.20*shake:.025*k
    head.rotation.y=.12+.09*Math.sin(t*1.42)+px*.31+(think?-.25:0)
    head.rotation.x=.026+.04*k+py*.16+(happy?.14*shake:think?-.17:0)
    head.rotation.z=(listen||think?.155:.042)*Math.sin(t*1.73)+(listen?.19:0)
    head.position.y=.31+.022*k
    const blink=Math.min(1,Math.abs((t+1.5)%3.7-1.85)*10+.045)
    eyes.forEach((eye,i)=>{
      eye.scale.y=blink
      irises[i].position.x=(i?-.013:.013)+px*.025
      irises[i].position.y=-py*.018+(think?.023:0)
      ears[i].rotation.z=(i?-1:1)*(.47+.052*Math.sin(4*t+i)+.146*Math.pow(Math.cos(t*1.3+i),18))
    })
    mouth.scale.y=happy?1.7:listen?.48:1+.13*k
    hand.rotation.z=T.MathUtils.lerp(hand.rotation.z,wave||happy?-1.91+.28*shake:drag?-1.35:-.57+.12*k,.27)
    hand.position.z=wave||happy?.22:0
    rest.rotation.z=T.MathUtils.lerp(rest.rotation.z,happy?1.92+.3*shake:drag?1.35:.51-.13*k,.24)
    tassel.rotation.z=.23*Math.sin(t*3.6)
    tail.rotation.z=.28*Math.sin(t*3.49)
    const progress=Math.min(1,age/1.7),arc=(reduce.matches||!motion)?0:Math.sin(progress*Math.PI)
    root.rotation.y+=turn
    if(state==='spin' && motion && !reduce.matches)root.rotation.y+=Math.PI*2*progress*progress*(3-2*progress)
    if(state==='sleep'){head.rotation.x+=arc*.38;eyes.forEach(e=>e.scale.y=Math.max(.04,e.scale.y-arc));mouth.scale.y+=arc*2}
    if(state==='pet'){head.rotation.z+=arc*.24;head.rotation.x+=arc*Math.sin(age*12)*.11;tail.rotation.z+=arc*Math.sin(age*15)*.42}
    if(state==='stretch'){hand.rotation.z-=arc*1.6;rest.rotation.z+=arc*1.6;head.rotation.x-=arc*.22}
    renderer.render(scene,camera)
  }
  function frame(n) {
    if(!shown||document.hidden||gl.isContextLost()) return
    if(n>=next){draw(n);next=n+(state==='idle'?80:42)}
    if(!(reduce.matches||!motion))raf=requestAnimationFrame(frame)
  }
  function restart(){cancelAnimationFrame(raf);next=0;frame(performance.now())}
  document.addEventListener('visibilitychange',restart)
  canvas.addEventListener('webglcontextrestored',restart)
  reduce.addEventListener('change',restart)
  new IntersectionObserver(([e])=>{shown=e.isIntersecting;restart()}).observe(canvas)
  restart()
  return {
    dress(style){dress(style);restart()},
    turn(angle){turn=angle;restart()},
    pose(name){state=name;since=performance.now();restart()},
    look(x,y){if(!(reduce.matches||!motion)){px=x;py=y}},
  }
}
