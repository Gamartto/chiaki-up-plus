# SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
import os, re, ctypes
os.environ['PYOPENGL_PLATFORM']='egl'
from OpenGL import EGL
from OpenGL import GLES3 as G
import numpy as np

def shaders():
    src=open(os.path.join(os.path.dirname(os.path.abspath(__file__)),'../../android/app/src/main/java/com/metallic/chiaki/stream/FsrShaders.kt')).read()
    return dict(re.findall(r'const val (\w+) = """(.*?)"""', src, re.S))

def context():
    dpy=EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
    maj,mi=EGL.EGLint(),EGL.EGLint()
    assert EGL.eglInitialize(dpy,ctypes.pointer(maj),ctypes.pointer(mi))
    attrs=(EGL.EGLint*20)(EGL.EGL_RED_SIZE,8,EGL.EGL_GREEN_SIZE,8,EGL.EGL_BLUE_SIZE,8,EGL.EGL_ALPHA_SIZE,8,EGL.EGL_RENDERABLE_TYPE,0x40,EGL.EGL_SURFACE_TYPE,EGL.EGL_PBUFFER_BIT,EGL.EGL_NONE)
    cfg=EGL.EGLConfig(); n=EGL.EGLint()
    assert EGL.eglChooseConfig(dpy,attrs,ctypes.pointer(cfg),1,ctypes.pointer(n)) and n.value>0
    EGL.eglBindAPI(EGL.EGL_OPENGL_ES_API)
    ctx=EGL.eglCreateContext(dpy,cfg,EGL.EGL_NO_CONTEXT,(EGL.EGLint*3)(EGL.EGL_CONTEXT_CLIENT_VERSION,3,EGL.EGL_NONE))
    surf=EGL.eglCreatePbufferSurface(dpy,cfg,(EGL.EGLint*5)(EGL.EGL_WIDTH,16,EGL.EGL_HEIGHT,16,EGL.EGL_NONE))
    assert EGL.eglMakeCurrent(dpy,surf,surf,ctx)
    return dpy

def compile(t,s):
    sh=G.glCreateShader(t); G.glShaderSource(sh,s); G.glCompileShader(sh)
    if not G.glGetShaderiv(sh,G.GL_COMPILE_STATUS): raise RuntimeError(G.glGetShaderInfoLog(sh))
    return sh
def program(vs,fs):
    p=G.glCreateProgram(); G.glAttachShader(p,compile(G.GL_VERTEX_SHADER,vs)); G.glAttachShader(p,compile(G.GL_FRAGMENT_SHADER,fs)); G.glLinkProgram(p)
    if not G.glGetProgramiv(p,G.GL_LINK_STATUS): raise RuntimeError(G.glGetProgramInfoLog(p))
    return p
def gstr(e):
    import ctypes
    v=G.glGetString(e)
    return ctypes.cast(v, ctypes.c_char_p).value.decode()
