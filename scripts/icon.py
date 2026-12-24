# Paints the app icon, "mii" grown in moss. Needs numpy and Pillow.
# Run: python3 scripts/icon.py web
import numpy as np, sys
from PIL import Image, ImageDraw, ImageFilter
out=sys.argv[1]; S=1536; DY=40; k=S/512; rng=np.random.default_rng(11)
# centre line of the m
P=[]
def leg(x,a,b): P.extend((x,y) for y in np.arange(a,b,1.5))
def arch(a,b):
    r=(b-a)/2; P.extend((a+r-r*np.cos(t),226-r*1.12*np.sin(t)) for t in np.linspace(0,np.pi,160))
leg(90,212,330);arch(90,170);leg(170,212,330);arch(170,250);leg(250,212,330);leg(336,176,330);leg(422,176,330)
for x in (336,422): P.extend((x+rng.normal(0,1.5),103+rng.normal(0,1.5)) for _ in range(34))
P=(np.array(P)+[0,DY])*k; R=28.5*k
# smooth random clumps
def noise(cell):
    g=rng.random((S//cell+3,S//cell+3)); im=Image.fromarray((g*255).astype('uint8')).resize((S+2*cell,S+2*cell),Image.BICUBIC)
    return np.asarray(im)[cell//2:cell//2+S,cell//2:cell//2+S]/255.
clump=noise(int(20*k))*.55+noise(int(9*k))*.45
N=95000
i=rng.integers(0,len(P),N); a=rng.random(N)*2*np.pi; q=np.sqrt(rng.random(N))*R*1.0
X=P[i]+np.c_[np.cos(a),np.sin(a)]*q[:,None]
# true distance to the nearest centre point, so arches and legs blend
C=P[::4]; d=np.empty(N); near=np.empty((N,2))
for s in range(0,N,5000):
    D=((X[s:s+5000,None]-C[None])**2).sum(2); j=D.argmin(1); d[s:s+5000]=np.sqrt(D[np.arange(len(j)),j]); near[s:s+5000]=C[j]
u=np.clip(d/R,0,1); h=np.sqrt(1-u*u*.98)
n=(X-near)/np.maximum(d,1)[:,None]
xi=np.clip(X.astype(int),0,S-1); c=clump[xi[:,1],xi[:,0]]
gy,gx=np.gradient(clump); gs=7*k
nx=n[:,0]*u-gx[xi[:,1],xi[:,0]]*gs*2.2; ny=n[:,1]*u-gy[xi[:,1],xi[:,0]]*gs*2.2
L=np.array([-.45,-.68,.58]); light=(nx*L[0]+ny*L[1]+h*L[2])/np.sqrt(nx**2+ny**2+h**2+1e-6)
v=np.clip(.40+.50*light+.30*(c-.5)+rng.normal(0,.07,N),0,1)
ramp=np.array([[30,42,20],[52,70,30],[82,104,44],[118,140,62],[160,178,92],[204,214,140]],float)
def col(v): 
    t=v*(len(ramp)-1); j=np.minimum(t.astype(int),len(ramp)-2); f=(t-j)[:,None]; return ramp[j]*(1-f)+ramp[j+1]*f
bg=Image.new('RGB',(S,S)); yy=np.linspace(0,1,S)[:,None,None]
bg=Image.fromarray(np.broadcast_to(np.array([250,251,246])*(1-yy)+np.array([228,233,212])*yy,(S,S,3)).astype('uint8'))
sh=Image.new('L',(S,S)); ds=ImageDraw.Draw(sh)
for x,y in P[::6]: ds.ellipse([x-R*.98,y-R*.9+13*k,x+R*.98,y+R*.98+13*k],fill=95)
bg.paste((74,84,50),(0,0),sh.filter(ImageFilter.GaussianBlur(11*k)))
dr=ImageDraw.Draw(bg)
# a few fine spore stalks, as moss grows in spring
for x,y,l,hh in [(118,146,-6,40),(132,142,3,54),(208,142,5,46)]:
    pts=[((x+l*t*t)*k,(y+DY+8-hh*t)*k) for t in np.linspace(0,1,24)]
    dr.line(pts,fill=(150,98,58),width=int(1.9*k),joint='curve')
    ex,ey=pts[-1]; cap=Image.new('RGBA',(int(14*k),int(20*k))); cd=ImageDraw.Draw(cap)
    cd.ellipse([3.6*k,3*k,10.4*k,16*k],fill=(176,120,62,255)); cd.ellipse([4.6*k,4*k,7.6*k,11*k],fill=(212,164,98,255))
    cap=cap.rotate(-l*2.2,Image.BICUBIC); bg.paste(cap,(int(ex-7*k),int(ey-13*k)),cap)
for x,y in P[::3]: dr.ellipse([x-R*.93,y-R*.93,x+R*.93,y+R*.93],fill=(34,47,22))
order=np.argsort(h*.75+c*.35+rng.random(N)*.12)
ang=np.arctan2(n[:,1]*u+rng.normal(0,.5,N)-.25,n[:,0]*u+rng.normal(0,.5,N)); ln=(3.4+3.6*rng.random(N))*k
C1=col(v*.78).astype(int); C2=col(np.minimum(v*1.08,1)).astype(int)
w=max(2,int(1.15*k))
for j in order:
    x,y=X[j]; dx,dy=np.cos(ang[j])*ln[j],np.sin(ang[j])*ln[j]
    dr.line([x,y,x+dx*.6,y+dy*.6],fill=tuple(C1[j]),width=w+1); dr.line([x+dx*.5,y+dy*.5,x+dx,y+dy],fill=tuple(C2[j]),width=w)
for s in (512,192): bg.resize((s,s),Image.LANCZOS).save(f'{out}/mii-{s}.png')
