// The dashboard's sky, one picture for the whole screen (docs/design/dashboard-v5.html; XfSkyGl draws it).
// Lengths are design px: 720 high, the horizon at HZ; on a taller screen the sky goes on above y 0.
precision highp float;
uniform float T0,K,P,TM,PX,WW,HEAD,PHASE,LIVE;  // now; whole day 1 or one moment 0; that moment; clock; px per minute; width; headline end; moon phase; moving
uniform float LEFT,LAT,BH,OFF;                   // where now stands; latitude; picture height in its own px; design px above y 0
uniform float DR;                               // how far the clouds have drifted: one number for the whole sky, or time pulls them apart
uniform vec2 SC;                                // picture px a design px, across and down
uniform vec2 SOL,STX;                           // sun: declination, noon / where lightning may stand
uniform vec3 SUN,MOON;                          // x, y, how visible
uniform vec4 GL;                                // sunrise x, amount, sunset x, amount
uniform vec4 LB[6];                             // words on the sky: middle x, y, half width, strength
uniform sampler2D WX;                          // the forecast: cloud, wet, snow, fog / storm, wind, strength, snow on the ground
const float HZ=432.;
// smoothstep that falls from a to b (a > b), where GLSL leaves smoothstep itself undefined
float dn(float a,float b,float x){ float k=clamp((x-a)/(b-a),0.,1.); return k*k*(3.-2.*k); }
float h1(vec2 p){ vec3 q=fract(vec3(p.xyx)*.1031); q+=dot(q,q.yzx+33.33); return fract((q.x+q.y)*q.z); }
float ns(vec2 p){ vec2 i=floor(p),f=fract(p); f=f*f*f*(f*(f*6.-15.)+10.); return mix(mix(h1(i),h1(i+vec2(1,0)),f.x),mix(h1(i+vec2(0,1)),h1(i+vec2(1,1)),f.x),f.y); }
float fbm(vec2 p){ float a=.5,s=0.; for(int i=0;i<5;i++){ s+=a*ns(p); p=mat2(1.6,1.2,-1.2,1.6)*p+7.3; a*=.5; } return s; }
float alt(float m){ float h=radians((m-SOL.y)*.25); return degrees(asin(clamp(sin(LAT)*sin(SOL.x)+cos(LAT)*cos(SOL.x)*cos(h),-1.,1.)))+.6; }
vec4 wa(float t){ return texture2D(WX,vec2((t-T0+60.)/840.,.25)); }
vec4 wb(float t){ return texture2D(WX,vec2((t-T0+60.)/840.,.75)); }
void pal(float a,out vec3 zen,out vec3 hor){
  zen=vec3(.014,.024,.068); hor=vec3(.046,.076,.160);
  float k=smoothstep(-15.,-7.,a); zen=mix(zen,vec3(.036,.064,.180),k); hor=mix(hor,vec3(.140,.165,.335),k);
  k=smoothstep(-8.,-.5,a); zen=mix(zen,vec3(.070,.135,.330),k); hor=mix(hor,vec3(.320,.345,.530),k);
  k=smoothstep(-1.,5.,a); zen=mix(zen,vec3(.065,.215,.460),k); hor=mix(hor,vec3(.410,.605,.750),k);
  k=smoothstep(4.,14.,a); zen=mix(zen,vec3(.065,.270,.560),k); hor=mix(hor,vec3(.430,.690,.865),k); }
float gw(vec2 p,float x,vec2 r){ vec2 d=(p-vec2(x,HZ))/r; return exp(-dot(d,d)); }
float bolt(vec2 p,float x,float s){ float y=p.y; float cx=x+(ns(vec2(y*.030,s))-.5)*74.+(ns(vec2(y*.11,s+3.))-.5)*26.+(ns(vec2(y*.42,s+5.))-.5)*7.; return abs(p.x-cx); }

void main(){
  vec2 p=vec2(gl_FragCoord.x,BH-gl_FragCoord.y)/SC-vec2(0.,OFF);
  float t=mix(P,T0+(p.x-LEFT)/PX,K), h=clamp((HZ-p.y)/HZ,0.,1.);
  float calm=dn(HEAD+160.,HEAD-60.,p.x)*dn(245.,175.,p.y);
  /* the night comes from above in the evening and leaves from below in the morning: a curved border, not a stripe */
  float tod=mod(t,1440.), lean=mix(-1.,1.,smoothstep(SOL.y-90.,SOL.y+90.,tod))*h*62.*K, sp=34.*K, te=t+lean;
  float a=(alt(te-2.*sp)+2.*alt(te-sp)+3.*alt(te)+2.*alt(te+sp)+alt(te+2.*sp))/9.;
  float night=dn(-5.,-13.,a), day=smoothstep(-3.,8.,a);
  vec4 A=wa(t), B=wb(t); float wind=B.y;
  /* clouds and fog come and go as a front: aslant, its border as uneven as they are. By x alone it would be a wall */
  float per=1./(max((HZ-p.y)/HZ,0.)+.20), dr=DR; vec2 q=vec2((p.x-WW*.5)*.0021*per+dr,per*1.15), fp=vec2(p.x+dr*480.,p.y*1.9)*.0042;
  float d=fbm(q*vec2(1.,1.7));
  vec4 C=wa(t+K*((h-.45)*70.+(d-.48)*210.+(ns(fp)-.5)*70.)); float cov=C.x, fog=C.w;
  vec3 zen,hor; pal(a,zen,hor);
  /* overcast: where it is not yet, the thick parts of the clouds close first */
  float ov=smoothstep(.62,1.,cov+(d-.48)*22.*max(cov-.5,0.)*(1.-cov)), og=ov*ov*(1.-.35*night); ov*=1.-.35*night;
  zen=mix(zen,mix(vec3(dot(zen,vec3(.3,.5,.2)))*vec3(.88,1.,1.16),zen,.25),og*.75); hor=mix(hor,vec3(dot(hor,vec3(.3,.5,.2)))*vec3(.92,1.,1.09),og*.65);
  vec3 c=mix(hor,zen,pow(h,.58));

  /* where the sun comes up and goes down */
  float veil=1.-.62*ov;
  float r1=ns(vec2(atan(p.x-GL.x,HZ+24.-p.y)*8.,3.)), r2=ns(vec2(atan(p.x-GL.z,HZ+24.-p.y)*8.,8.));
  float w1=(GL.y*gw(p,GL.x,vec2(410.,168.))*(.74+.5*r1)+GL.w*gw(p,GL.z,vec2(410.,168.))*(.74+.5*r2))*veil;
  float w2=(GL.y*gw(p,GL.x,vec2(280.,104.))*(.84+.32*r1)+GL.w*gw(p,GL.z,vec2(280.,104.))*(.84+.32*r2))*veil;
  float w3=(GL.y*gw(p,GL.x,vec2(140.,62.))+GL.w*gw(p,GL.z,vec2(140.,62.)))*veil;
  c=mix(c,vec3(.62,.27,.42),clamp(w1,0.,1.)*.58); c=mix(c,vec3(.98,.48,.22),clamp(w2,0.,1.)*.82); c=mix(c,vec3(1.,.79,.44),clamp(w3,0.,1.)*.88);

  /* stars */
  if(night>.01&&p.y<HZ){ vec3 sc=vec3(0.); for(int L=0;L<2;L++){ float cs=L==0?17.:47.; vec2 g=p/cs+float(L)*31.7, id=floor(g), o=vec2(h1(id+1.7),h1(id+9.1))*.7+.15; float m=h1(id+4.4), r=length((fract(g)-o)*cs);
      float b=L==0?step(.66,m)*(.18+.70*pow(h1(id+2.2),2.5)):step(.70,m)*(.7+.3*h1(id+7.)); float rad=L==0?.7:1.25; sc+=mix(vec3(.72,.83,1.),vec3(1.,.88,.72),h1(id+6.))*b*(dn(rad+.8,rad-.4,r)+(L==0?0.:.26*exp(-r*.40)))*(L==0?1.:.74+.26*sin(TM*(1.1+1.3*h1(id+3.3))+h1(id+5.5)*40.)); }
    c+=sc*night*smoothstep(0.,.24,h)*(1.-.94*smoothstep(.40,.90,cov))*(1.-.8*fog); }

  /* the moon, with its real phase */
  vec4 Am=wa(mix(P,T0+(MOON.x-LEFT)/PX,K)); float md=length(p-MOON.xy), mv=MOON.z*(1.-.75*smoothstep(.62,1.,Am.x))*(1.-.6*Am.w); vec2 mu=(p-MOON.xy)/37.;
  c+=vec3(.50,.60,.90)*mv*(.26*exp(-md*.015)+.26*exp(-max(md-37.,0.)*.055));
  if(md<40.){ float mz=sqrt(max(0.,1.-dot(mu,mu))), ph=(.5-PHASE)*6.2832; float mlit=smoothstep(-.10,.22,dot(vec3(mu,mz),vec3(sin(ph),0.,cos(ph))));
    vec2 ms=mu*(1.1+.35*(1.-mz)); float mar=smoothstep(.44,.62,ns(ms*1.9+vec2(11.3,4.1))*.62+ns(ms*4.3+2.7)*.38), rough=fbm(ms*7.+9.);
    vec3 mc=mix(vec3(.985,.975,.93),vec3(.66,.69,.75),mar*.62)*(.90+.20*rough)*(.72+.28*pow(mz,.45));
    c=mix(c,mix(c,mc,mlit),dn(37.6,36.2,md)*mv); }

  /* the sun */
  vec4 As=wa(mix(P,T0+(SUN.x-LEFT)/PX,K)); float sv=SUN.z*(1.-.72*smoothstep(.60,1.,As.x))*(1.-.55*As.w)*(1.-smoothstep(.0,.8,As.y));
  float sd=length(p-SUN.xy); c+=vec3(1.,.90,.68)*sv*(.42*exp(-sd*.0105)+.40*exp(-max(sd-26.,0.)*.040));
  vec2 g1=vec2(GL.x,HZ-15.), g2=vec2(GL.z,HZ-15.); float e1=length((p-g1)*vec2(1.,1.07)), e2=length((p-g2)*vec2(1.,1.07));
  float dset=max(dn(37.5,35.,e1)*smoothstep(.0,.3,GL.y),dn(37.5,35.,e2)*smoothstep(.0,.3,GL.w))*mix(1.,.45,ov); c=mix(c,mix(vec3(1.,.72,.34),vec3(1.,.95,.72),dn(HZ-5.,HZ-46.,p.y)),dset);

  /* high clouds, flatter toward the horizon */
  float l=fbm(q*vec2(1.,1.7)+vec2(.10,.16));
  float ca=smoothstep(.76-cov*.44,1.04-cov*.42,d)*smoothstep(0.,.10,h);
  ca*=1.-.8*SUN.z*(1.-ov)*exp(-sd*sd/7000.); ca=max(ca,ov*.55*smoothstep(0.,.25,h)); ca*=1.-.62*calm;
  vec3 lit=mix(vec3(.13,.16,.25),vec3(.73,.83,.91),day), sh=mix(vec3(.05,.07,.13),vec3(.33,.46,.60),day);
  lit=mix(lit,vec3(.58,.66,.74),ov*day*.8); sh=mix(sh,vec3(.27,.35,.44),ov*day*.8);
  lit=mix(lit,vec3(1.,.62,.40),clamp(w1*1.15,0.,.9)); sh=mix(sh,vec3(.50,.25,.37),clamp(w1,0.,.8));
  c=mix(c,mix(sh,lit,clamp(.5+(d-l)*3.4+ov*(1.-ov)*2.4*day,0.,1.)),ca*mix(.80,.66,day)); // by day light comes through its thin border
  float thick=max(smoothstep(.60,1.,As.x),As.w); c=mix(c,vec3(1.,.985,.92),dn(31.+13.*thick,27.-17.*thick,sd)*sv);

  /* small round clouds low in the sky when it is partly cloudy */
  for(int i=0;i<2;i++){ float f=float(i), by=312.+f*50., z=1.-.42*f, mx=p.x+dr*700.*z+f*517., pe=ns(vec2(mx*.0046/z,5.+f*8.))*.66+ns(vec2(mx*.017/z,9.+f*4.))*.34, pvy=(p.y-by)/(p.y<by?40.*z:9.*z);
    vec2 pp=vec2(mx*.62,p.y)*.017/z; float pn=fbm(pp), pb=(pe-.70+cov*.36)*5.4-pvy*pvy+(pn-.5)*2.4, pa=smoothstep(.0,.95,pb)*smoothstep(.12,.40,cov)*(1.-.5*ov);
    float pl=clamp(.50-pvy*.40+(pn-fbm(pp+vec2(-.10,-.16)))*2.6,0.,1.);
    c=mix(c,mix(mix(sh,hor,.30+.25*f),min(lit*1.08,vec3(1.)),pl),pa*mix(.62,.80,day)*(1.-.25*f)*dn(HZ-8.,HZ-60.,p.y)); }

  /* rain, snow, storm: one real cloud over the hours when it falls */
  float sl=.12+.42*wind, tf=t+(p.y-210.)*sl/PX*K, W=A.y; vec4 Af=wa(tf), Bf=wb(tf); float Wf=Af.y;
  if(W>.002||Wf>.002){
    float st=Bf.z, storm=B.x, sno=Af.z;
    vec2 cp=(p+vec2(dr*250.,0.))*.0098; float n=fbm(cp), n2=fbm(cp+vec2(-.16,-.20)), nn=fbm(p*.027+4.);
    float vy=(p.y-176.)/(p.y<176.?mix(330.,114.,K):mix(80.,66.,K));
    float body=mix(-1.5,1.02,W)-vy*vy+(n-.5)*1.5+(nn-.5)*.5, ba=smoothstep(.02,.32,body);
    float yf=p.y+(n-.5)*150.*(1.-.6*K), fall=smoothstep(.34,.92,Wf+(n-.5)*.20)*smoothstep(168.,262.,yf)*step(p.y,HZ+8.);
    c=mix(c,mix(vec3(.11,.15,.25),vec3(.37,.46,.58),day),fall*(.34+.34*st)*mix(.75,1.,smoothstep(250.,HZ,p.y)));
    float r=0.;
    for(int L=0;L<3;L++){ float f=float(L), wd=7.+f*4., s=(p.x+p.y*sl)/wd+f*13., id=floor(s), off=h1(vec2(id,f)), ln=74.+44.*f, y=p.y/ln-TM*(1.9+.5*f)+off*9., yd=fract(y);
      r+=step(.84-.52*st,h1(vec2(id,floor(y)+f*7.)))*dn(.9+f*.22,.25,abs(fract(s)-.5)*wd)*smoothstep(0.,.3,yd)*dn(.62,.40,yd)*(.34+.16*f); }
    c+=vec3(.62,.78,1.)*r*fall*(1.-sno)*mix(.62,.44,day);
    if(sno>.02){ r=0.; for(int L=0;L<4;L++){ float f=float(L), cs=17.+f*10.; vec2 g=vec2(p.x+p.y*sl*.8+sin(p.y*.02+TM*.5+f*2.)*8.,p.y-TM*(24.+f*15.))/cs+f*5.3; vec2 id=floor(g),o=vec2(h1(id+.7),h1(id+5.1))*.6+.2; r+=step(.62-.34*st,h1(id+3.))*(.55+.45*h1(id+6.6))*dn(1.3+f*.7,.3+f*.2,length((fract(g)-o)*cs)); }
      c=mix(c,vec3(.93,.96,1.),clamp(r,0.,1.)*smoothstep(.25,.9,Wf+(nn-.5)*.5)*smoothstep(168.,262.,yf)*step(p.y,HZ+8.)*sno*.9); }
    vec3 top=mix(vec3(.44,.51,.68),vec3(.76,.84,.91),day), bot=mix(vec3(.066,.086,.150),vec3(.22,.30,.40),day);
    top*=1.-.28*storm; bot*=1.-.38*storm;
    float li=clamp(.20-vy*.42+(n-n2)*3.3+(nn-.5)*.4,0.,1.); li*=1.-.50*smoothstep(.55,1.,W)*smoothstep(108.,170.,p.y)*K; li*=1.-.72*calm;
    vec3 cc=mix(bot,top,li);
    cc=mix(cc,vec3(.98,.54,.37),clamp(w1*1.25*(.35+li),0.,.62));
    cc+=vec3(.30,.36,.50)*mv*(1.-day)*exp(-md*.0050)*li*.8;
    c=mix(c,cc,ba*.97);
    /* lightning: rare and soft, standing still in a still sky */
    if(storm>.02){ float beat=floor(TM/4.6), fr=fract(TM/4.6), fl=LIVE>.5?exp(-fr*13.)+.55*exp(-abs(fr-.10)*46.):.62;
      for(int i=0;i<2;i++){ float f=float(i), sx=LIVE>.5?h1(vec2(beat,f+1.)):.26+.46*f, gx=mix(STX.x,STX.y,sx), bd=bolt(p,gx,beat+f*7.+2.), on=fl*(f<.5?1.:.6)*storm; vec2 bz=(p-vec2(gx,196.))/vec2(170.,80.);
        c+=vec3(.62,.70,1.)*on*exp(-dot(bz,bz))*.55*ba;
        c+=vec3(.86,.90,1.)*on*(dn(2.4,.6,bd)+.30*exp(-bd*.13))*smoothstep(214.,236.,p.y)*step(p.y,HZ); } }
  }

  /* fog lies in the valley */
  float fn=fbm(vec2(p.x*.0034+dr*2.,p.y*.020)), fn2=fbm(vec2(p.x*.0070-dr*3.,p.y*.034+9.)), fy=smoothstep(150.+110.*fn,HZ-40.,p.y); vec3 fc=mix(mix(vec3(.20,.24,.34),vec3(.47,.53,.63),smoothstep(-12.,-2.,a)),vec3(.66,.73,.79),day); fc=mix(fc,vec3(.86,.62,.54),clamp(w2,0.,1.)*.5);
  c=mix(c,fc*(.80+.42*fn2),clamp(fog*fy*(.78+.46*fn2),0.,.95));

  /* land: three ridges with mist between them, white once it has snowed */
  vec3 land=vec3(.026,.038,.058), haze=mix(hor,vec3(.92,.46,.28),clamp(w2,0.,1.)*.78); haze=mix(haze,fc,fog*.85); vec3 snowc=mix(vec3(.17,.21,.32),vec3(.72,.80,.90),day); snowc=mix(snowc,vec3(.93,.60,.48),clamp(w1,0.,1.)*.45);
  for(int i=0;i<3;i++){ float f=float(i); float y=HZ+f*8.-(30.-f*11.)*(.30+1.25*ns(vec2(p.x*(.0040+f*.0036)+f*37.,f)))-(4.-f)*ns(vec2(p.x*(.03+f*.02),f+3.));
    if(i>0){ float wood=smoothstep(.40,.62,ns(vec2(p.x*.0085+f*9.,f+20.))), cs=i==1?5.:8.; float id=floor(p.x/cs), hh=(i==1?6.:11.)*(.35+.65*h1(vec2(id,f+40.))); y-=wood*hh*(1.-abs(fract(p.x/cs)-.5)*1.7); }
    float m=smoothstep(y-1.,y+1.,p.y); vec3 lc=mix(land,haze,clamp((.50-.19*f)*(1.-.35*night)+fog*(.42-.14*f),0.,1.)); lc=mix(lc,snowc,B.w*(.80-.16*f)*(.55+.45*smoothstep(0.,14.,p.y-y)));
    lc=mix(lc,haze,.30*smoothstep(0.,26.,p.y-y)*(1.-f*.4)); lc=mix(lc,fc,fog*(.62-.24*f)*(.55+.9*fn2)*smoothstep(0.,18.,p.y-y)); c=mix(c,lc,m); }
  if(p.y>HZ-16.&&p.y<HZ+16.){ vec2 g=vec2(p.x/13.,p.y/6.5), id=floor(g); float town=smoothstep(.50,.72,ns(vec2(p.x*.0068,2.))); float on=step(1.-.34*town,h1(id+.3)); vec2 o=vec2(h1(id+2.),h1(id+8.))*.6+.2; float r=length((fract(g)-o)*vec2(13.,6.5));
    c+=mix(vec3(1.,.70,.34),vec3(1.,.90,.72),h1(id+4.))*on*dn(-2.,-7.,a)*(.25+.75*h1(id+5.))*(dn(1.4,.4,r)+.24*exp(-r*.45))*(1.-.6*fog)*dn(HZ+16.,HZ+6.,p.y); }
  float gd=smoothstep(HZ-2.,HZ+34.,p.y); c=mix(c,mix(vec3(.036,.050,.074),vec3(.026,.036,.054),smoothstep(HZ,720.,p.y)),gd);

  /* calm behind the headline, a little shade behind the other words where the sky is bright */
  for(int i=0;i<6;i++){ vec2 b=(p-LB[i].xy)/vec2(max(LB[i].z,1.),76.); float s=dot(b,b); c*=1.-LB[i].w*exp(-s*s)*smoothstep(.10,.42,dot(c,vec3(.25,.6,.15))); }
  c*=1.-.34*dn(HEAD+240.,HEAD-160.,p.x)*dn(300.,120.,p.y)*mix(.6,1.,day)*(1.-.92*sv*exp(-max(sd-28.,0.)*.030)*smoothstep(150.,185.,p.y));
  gl_FragColor=vec4(c+(h1(p+.5)-.5)/170.,1.);
}
