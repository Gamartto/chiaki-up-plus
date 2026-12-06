# SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
import numpy as np, struct
def rcpmed(a):
    a=np.asarray(a,np.float32)
    b=(np.uint32(0x7ef19fff)-a.view(np.uint32)).view(np.float32)
    return b*(-b*a+np.float32(2.0))
def rcas_ref(img, stops):
    # straight from ffx_fsr1.h FsrRcasF, y-down indexing, edges clamped
    img=img.astype(np.float32); h,w,_=img.shape
    P=np.pad(img,((1,1),(1,1),(0,0)),mode='edge')
    b=P[0:h,1:w+1]; d=P[1:h+1,0:w]; e=P[1:h+1,1:w+1]; f=P[1:h+1,2:w+2]; hh=P[2:h+2,1:w+1]
    mn4=np.minimum(np.minimum(np.minimum(b,d),f),hh); mx4=np.maximum(np.maximum(np.maximum(b,d),f),hh)
    with np.errstate(divide='ignore',invalid='ignore'):
        hitMin=np.minimum(mn4,e)*(1/(4*mx4)); hitMax=(1-np.maximum(mx4,e))*(1/(4*mn4-4))
    lobeRGB=np.maximum(-hitMin,hitMax)
    lobe=np.maximum(-(0.25-1/16),np.minimum(lobeRGB.max(-1),0))*np.float32(2**-stops)
    rcpL=rcpmed((4*lobe+1).astype(np.float32))
    return ((lobe[...,None]*(b+d+hh+f)+e)*rcpL[...,None])
