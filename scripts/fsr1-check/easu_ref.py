# SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
import numpy as np
f32=np.float32
def u(a): return np.asarray(a,f32).view(np.uint32)
def fl(a): return np.asarray(a,np.uint32).view(f32)
def rcpLo(a): return fl(np.uint32(0x7ef07ebb)-u(a))
def rsqLo(a): return fl(np.uint32(0x5f347d74)-(u(a)>>np.uint32(1)))
def easu_ref(img, ow, oh):
    """FsrEasuF from ffx_fsr1.h, with textureGather emulated (D3D order x=(i0,j1) y=(i1,j1) z=(i1,j0) w=(i0,j0))."""
    img=img.astype(f32); ih,iw,_=img.shape
    def texel(i,j):
        return img[np.clip(j,0,ih-1), np.clip(i,0,iw-1)]
    def gather(p):  # p: (...,2) uv
        t=p*np.array([iw,ih],f32)-f32(0.5)
        i0=np.floor(t[...,0]+1e-4).astype(int); j0=np.floor(t[...,1]+1e-4).astype(int)
        return [texel(i0,j0+1),texel(i0+1,j0+1),texel(i0+1,j0),texel(i0,j0)]  # x y z w, each (...,3)
    con0=np.array([iw/ow,ih/oh,0.5*iw/ow-0.5,0.5*ih/oh-0.5],f32)
    rx,ry=f32(1/iw),f32(1/ih)
    con1=np.array([rx,ry,rx,-ry],f32); con2=np.array([-rx,2*ry,rx,2*ry],f32); con3=np.array([0,4*ry],f32)
    ip=np.stack(np.meshgrid(np.arange(ow),np.arange(oh)),-1).astype(f32)
    pp=ip*con0[:2]+con0[2:]; fp=np.floor(pp); pp=pp-fp
    p0=fp*con1[:2]+con1[2:]; p1=p0+con2[:2]; p2=p0+con2[2:]; p3=p0+con3
    bczz=gather(p0); ijfe=gather(p1); klhg=gather(p2); zzon=gather(p3)
    L=lambda c: c[...,2]*0.5+(c[...,0]*0.5+c[...,1])
    b,c=bczz[0],bczz[1]; i,j,f,e=ijfe; k,l,h,g=klhg; o,n=zzon[2],zzon[3]
    bL,cL,iL,jL,fL,eL,kL,lL,hL,gL,oL,nL=[L(x) for x in (b,c,i,j,f,e,k,l,h,g,o,n)]
    dir=np.zeros(pp.shape,f32); ln=np.zeros(pp.shape[:-1],f32)
    def setf(w,lA,lB,lC,lD,lE):
        nonlocal ln
        dc=lD-lC; cb=lC-lB; lenX=np.maximum(abs(dc),abs(cb)); lenX=rcpLo(lenX); dirX=lD-lB
        dir[...,0]+=dirX*w; lenX=np.clip(abs(dirX)*lenX,0,1); lenX*=lenX; ln=ln+lenX*w
        ec=lE-lC; ca=lC-lA; lenY=np.maximum(abs(ec),abs(ca)); lenY=rcpLo(lenY); dirY=lE-lA
        dir[...,1]+=dirY*w; lenY=np.clip(abs(dirY)*lenY,0,1); lenY*=lenY; ln=ln+lenY*w
    px,py=pp[...,0],pp[...,1]
    setf((1-px)*(1-py),bL,eL,fL,gL,jL); setf(px*(1-py),cL,fL,gL,hL,kL)
    setf((1-px)*py,fL,iL,jL,kL,nL); setf(px*py,gL,jL,kL,lL,oL)
    d2=dir*dir; dirR=d2[...,0]+d2[...,1]; zro=dirR<f32(1/32768); dirR=rsqLo(dirR)
    dirR=np.where(zro,f32(1),dirR); dir[...,0]=np.where(zro,f32(1),dir[...,0]); dir=dir*dirR[...,None]
    ln=ln*f32(0.5); ln=ln*ln
    stretch=(dir[...,0]**2+dir[...,1]**2)*rcpLo(np.maximum(abs(dir[...,0]),abs(dir[...,1])))
    len2=np.stack([1+(stretch-1)*ln,1-0.5*ln],-1).astype(f32)
    lob=f32(0.5)+f32((1/4-0.04)-0.5)*ln; clp=rcpLo(lob)
    min4=np.minimum(np.minimum(np.minimum(f,g),j),k); max4=np.maximum(np.maximum(np.maximum(f,g),j),k)
    aC=np.zeros(f.shape,f32); aW=np.zeros(ln.shape,f32)
    def tap(off,col):
        nonlocal aC,aW
        o_=np.array(off,f32)-pp
        vx=o_[...,0]*dir[...,0]+o_[...,1]*dir[...,1]; vy=o_[...,0]*(-dir[...,1])+o_[...,1]*dir[...,0]
        vx=vx*len2[...,0]; vy=vy*len2[...,1]
        dd=np.minimum(vx*vx+vy*vy,clp)
        wB=f32(2/5)*dd-1; wA=lob*dd-1; wB=wB*wB; wA=wA*wA; wB=f32(25/16)*wB-f32(25/16-1)
        w=wB*wA; aC=aC+col*w[...,None]; aW=aW+w
    for off,col in [((0,-1),b),((1,-1),c),((-1,1),i),((0,1),j),((0,0),f),((-1,0),e),((1,1),k),((2,1),l),((2,0),h),((1,0),g),((1,2),o),((0,2),n)]:
        tap(off,col)
    return np.minimum(max4,np.maximum(min4,aC*(1/aW)[...,None]))
