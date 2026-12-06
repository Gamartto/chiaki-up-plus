# SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
import ctypes, numpy as np, gl
gl.context()
G=gl.G
S=gl.shaders()
easu=gl.program(S['VERTEX'],S['EASU']); rcas=gl.program(S['VERTEX'],S['RCAS'])
vao=G.glGenVertexArrays(1); G.glBindVertexArray(vao)

def tex(img):  # img HxWx3 float 0..1, row 0 = GL bottom
    h,w,_=img.shape
    t=G.glGenTextures(1); G.glBindTexture(G.GL_TEXTURE_2D,t)
    G.glTexStorage2D(G.GL_TEXTURE_2D,1,G.GL_RGBA8,w,h)
    a=np.zeros((h,w,4),np.uint8); a[...,:3]=np.round(np.clip(img,0,1)*255); a[...,3]=255
    G.glTexSubImage2D(G.GL_TEXTURE_2D,0,0,0,w,h,G.GL_RGBA,G.GL_UNSIGNED_BYTE,a.tobytes())
    for p,v in [(G.GL_TEXTURE_MIN_FILTER,G.GL_NEAREST),(G.GL_TEXTURE_MAG_FILTER,G.GL_NEAREST)]: G.glTexParameteri(G.GL_TEXTURE_2D,p,v)
    return t
def target(w,h):
    t=G.glGenTextures(1); G.glBindTexture(G.GL_TEXTURE_2D,t); G.glTexStorage2D(G.GL_TEXTURE_2D,1,G.GL_RGBA8,w,h)
    f=G.glGenFramebuffers(1); G.glBindFramebuffer(G.GL_FRAMEBUFFER,f); G.glFramebufferTexture2D(G.GL_FRAMEBUFFER,G.GL_COLOR_ATTACHMENT0,G.GL_TEXTURE_2D,t,0)
    assert G.glCheckFramebufferStatus(G.GL_FRAMEBUFFER)==G.GL_FRAMEBUFFER_COMPLETE
    return t,f
def read(w,h):
    out=np.zeros((h,w,4),np.uint8)
    G.glReadPixels(0,0,w,h,G.GL_RGBA,G.GL_UNSIGNED_BYTE,out.ctypes.data_as(ctypes.c_void_p))
    return out[...,:3].astype(np.float64)/255
def run_easu(img,ow,oh):
    ih,iw,_=img.shape; t=tex(img); ot,of=target(ow,oh)
    G.glViewport(0,0,ow,oh); G.glUseProgram(easu)
    G.glActiveTexture(G.GL_TEXTURE0); G.glBindTexture(G.GL_TEXTURE_2D,t)
    G.glUniform1i(G.glGetUniformLocation(easu,'uSrc'),0)
    sx,sy=iw/ow,ih/oh
    G.glUniform4f(G.glGetUniformLocation(easu,'uCon0'),sx,sy,0.5*sx-0.5,0.5*sy-0.5)
    G.glUniform2i(G.glGetUniformLocation(easu,'uInSize'),iw,ih)
    G.glDrawArrays(G.GL_TRIANGLES,0,3); return read(ow,oh),ot
def run_rcas(img,sharp_stops=0.2):
    h,w,_=img.shape; t=tex(img); ot,of=target(w,h)
    G.glViewport(0,0,w,h); G.glUseProgram(rcas)
    G.glActiveTexture(G.GL_TEXTURE0); G.glBindTexture(G.GL_TEXTURE_2D,t)
    G.glUniform1i(G.glGetUniformLocation(rcas,'uSrc'),0)
    G.glUniform1f(G.glGetUniformLocation(rcas,'uSharpness'),2**-sharp_stops)
    G.glUniform2i(G.glGetUniformLocation(rcas,'uSize'),w,h)
    G.glDrawArrays(G.GL_TRIANGLES,0,3); return read(w,h)
def bilinear(img,ow,oh):
    ih,iw,_=img.shape
    x=(np.arange(ow)+0.5)*iw/ow-0.5; y=(np.arange(oh)+0.5)*ih/oh-0.5
    x0=np.clip(np.floor(x).astype(int),0,iw-1); x1=np.clip(x0+1,0,iw-1); fx=np.clip(x-np.floor(x),0,1)
    y0=np.clip(np.floor(y).astype(int),0,ih-1); y1=np.clip(y0+1,0,ih-1); fy=np.clip(y-np.floor(y),0,1)
    a=img[y0][:,x0]; b=img[y0][:,x1]; c=img[y1][:,x0]; d=img[y1][:,x1]
    fx=fx[None,:,None]; fy=fy[:,None,None]
    return (a*(1-fx)+b*fx)*(1-fy)+(c*(1-fx)+d*fx)*fy
def psnr(a,b): return 10*np.log10(1/np.mean((a-b)**2))
q=lambda img: np.round(img*255)/255
fails=0
def check(name,cond,info=''):
    global fails
    print(('PASS ' if cond else 'FAIL ')+name,info); fails+= (not cond)

# 1 constant colours stay constant (incl. black and white)
for c in [0.0,1.0,0.5,(0.2,0.6,0.9)]:
    img=np.ones((90,160,3))*np.array(c,dtype=float)
    o,_=run_easu(q(img),1280,720); check(f'EASU constant {c}', np.abs(o-q(img)[0,0]).max()<=1/255+1e-9, np.abs(o-q(img)[0,0]).max())
    r=run_rcas(q(img)); check(f'RCAS constant {c}', np.abs(r-q(img)[0,0]).max()<=1/255+1e-9)
# 2 smooth image: close to bilinear
yy,xx=np.mgrid[0:180,0:320]/np.array([180,320])[:,None,None]
smooth=np.stack([0.5+0.4*np.sin(6*xx+2*yy),0.5+0.4*np.cos(4*yy),xx*0.8+0.1],-1)
o,_=run_easu(q(smooth),1280,720); bl=bilinear(q(smooth),1280,720)
check('EASU smooth ~ bilinear', psnr(o,bl)>38, f'{psnr(o,bl):.1f} dB')
# 3 never outside the input range, no NaN
rng=np.random.default_rng(1); noise=q(rng.random((72,128,3)))
o,_=run_easu(noise,1920,1080); check('EASU noise finite and in range', np.isfinite(o).all() and o.min()>=0 and o.max()<=1)
r=run_rcas(noise,0.0); check('RCAS noise finite', np.isfinite(r).all())
# 4 step edge: steeper than bilinear, no overshoot (dering)
edge=np.zeros((90,160,3)); edge[:,80:]=1.0
o,_=run_easu(edge,640,360); bl=bilinear(edge,640,360)
row=o[180,:,1]; brow=bl[180,:,1]
width=lambda r: np.sum((r>0.1)&(r<0.9))
check('EASU edge sharper than bilinear', width(row)<width(brow), f'{width(row)} vs {width(brow)} px in transition')
check('EASU edge no overshoot', row.min()>=0 and row.max()<=1)
# 5 diagonal edge keeps direction (symmetry): transpose-invariance
diag=(xx[:90,:90]*0+ (np.add.outer(np.arange(90),np.arange(90))>90)).astype(float)
d3=np.repeat(diag[:,:,None],3,-1)
o1,_=run_easu(d3,360,360); o2,_=run_easu(np.transpose(d3,(1,0,2)).copy(),360,360)
check('EASU symmetric under transpose', np.abs(o1-np.transpose(o2,(1,0,2))).max()<=2/255, np.abs(o1-np.transpose(o2,(1,0,2))).max())
# 6 RCAS sharpens a blurred edge, stronger at 0 stops than at 2, no overshoot
blur=bilinear(edge,640,360)
r0=run_rcas(q(blur),0.0)
check('RCAS no overshoot on edge', r0.min()>=0 and r0.max()<=1)
# 7 orientation: output pixel (x,y) comes from the matching input area (no flip/shift)
marker=np.zeros((90,160,3)); marker[10:20,30:40]=1
o,_=run_easu(marker,640,360); ys,xs=np.where(o[...,0]>0.5)
check('EASU no flip/shift', abs(ys.mean()/4-15)<0.6 and abs(xs.mean()/4-35)<0.6, f'center ({xs.mean()/4:.2f},{ys.mean()/4:.2f}) expected (35,15)')
from rcas_ref import rcas_ref
soft=np.full((90,160,3),0.25); soft[:,80:]=0.75
sb=q(bilinear(soft,640,360))
for st in [0.0,0.2,1.0,2.0]:
    g=run_rcas(sb,st); ref=np.clip(rcas_ref(sb,st),0,1)
    check(f'RCAS matches reference at {st} stops', np.abs(g-ref).max()<=1.5/255, f'max diff {np.abs(g-ref).max()*255:.2f}/255')
r0=run_rcas(sb,0.0); r2=run_rcas(sb,2.0)
check('RCAS sharpens soft edge, 0 stops > 2 stops', np.abs(r0-sb).max()>np.abs(r2-sb).max()>0, f'{np.abs(r0-sb).max():.3f} > {np.abs(r2-sb).max():.3f}')
g=run_rcas(noise,0.2); ref=np.clip(rcas_ref(noise,0.2),0,1)
okmask=np.isfinite(ref)
check('RCAS matches reference on noise', np.abs(g[okmask]-ref[okmask]).max()<=1.5/255, f'{np.abs(g[okmask]-ref[okmask]).max()*255:.2f}/255')
print('FAILS',fails)

from easu_ref import easu_ref
for name,img,ow,oh in [('noise',noise,1920,1080),('smooth',q(smooth),1280,720),('edge',edge,640,360),('diag',d3,360,360),('noise odd scale',noise,301,173)]:
    g,_=run_easu(img,ow,oh); ref=np.clip(easu_ref(img,ow,oh),0,1)
    d=np.abs(g-ref).max(-1); frac=np.mean(d>1.5/255)
    # Random noise has many neighbours of equal luma; there EASU's fast reciprocals turn
    # one ulp of rounding into a different kernel shape, so a few pixels may differ.
    check(f'EASU matches reference ({name})', frac<=0.0005 and np.quantile(d,0.999)<=1.5/255, f'p99.9 {np.quantile(d,0.999)*255:.2f}/255, pixels off {frac*100:.3f}%')
print('FAILS',fails)
