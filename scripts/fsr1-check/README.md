# FSR 1 shader check

Runs the EASU and RCAS shaders from `FsrShaders.kt` on a desktop GLES 3 driver
(Mesa llvmpipe is enough) and checks them against a transcription of AMD's
`ffx_fsr1.h` (with `textureGather` emulated), plus a few properties: flat colours
stay flat, no ringing past the input range, no flip or shift, RCAS strength.

    pip install numpy PyOpenGL
    EGL_PLATFORM=surfaceless LIBGL_ALWAYS_SOFTWARE=1 python3 scripts/fsr1-check/run.py

It ends with `FAILS 0` when everything passes. The app's CI does not run it: it
needs a GL driver.
