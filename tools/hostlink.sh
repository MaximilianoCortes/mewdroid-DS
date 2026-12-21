#!/bin/sh
# Link build/host/mewhost from the runtime and either:
#   W64_LAZY_JIT=1 : clean-room Cranelift host JIT (jit/target/release/libmewjit.a, no gen/)
#   W64_LAZY_JIT=0 : generated AOT objects (gen0/ overrides gen/)
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
LAZY=${W64_LAZY_JIT:-0}
if [ "$LAZY" = "1" ]; then
  RTDIR=build/host/rt-lazy
  EXTRA_CFLAGS="-DW64_LAZY_JIT=1"
  (cd jit && cargo build --release)
else
  RTDIR=build/host/rt
  EXTRA_CFLAGS="-Igen"
fi
mkdir -p "$RTDIR"
for f in runtime/src/*.c runtime/include/eh64.c host/main.c; do
  o=$RTDIR/$(basename $f .c).o
  if [ ! -f $o ] || [ $f -nt $o ] || [ runtime/src/w64.h -nt $o ] || [ runtime/include/cpu64.h -nt $o ]; then
    clang -O1 -g -Wall -Wno-unused-function -Wno-unused-variable -fwrapv -fno-strict-aliasing -ffp-contract=off \
      $EXTRA_CFLAGS -Iruntime/include -Iruntime/src -Ibuild/sdl3-host/install/include -c $f -o $o
  fi
done
XL=""
if [ -d build/xlate-host/lib ]; then
  if [ ! -f "$RTDIR/glsl_xlate.oxx" ] || [ runtime/src/glsl_xlate.cpp -nt "$RTDIR/glsl_xlate.oxx" ]; then
    clang++ -O2 -g -std=c++17 -Ibuild/xlate-host/include -Ibuild/xlate-host/include/glslang -Ibuild/xlate-host/include/spirv_cross -c runtime/src/glsl_xlate.cpp -o "$RTDIR/glsl_xlate.oxx"
  fi
  XL="$RTDIR/glsl_xlate.oxx -Wl,--start-group $(ls build/xlate-host/lib/*.a | tr '\n' ' ') -Wl,--end-group -lstdc++"
else
  echo 'char *w64_glsl_to_essl(const char *s, int t, int v) { (void)s; (void)t; (void)v; return 0; }' > "$RTDIR/xl_stub.c"
  clang -c "$RTDIR/xl_stub.c" -o "$RTDIR/xl_stub.oxx"
  XL="$RTDIR/xl_stub.oxx"
fi
if [ "$LAZY" = "1" ]; then
  objs="jit/target/release/libmewjit.a"
else
  objs=""
  for o in build/host/gen/*.o; do b=$(basename $o); [ -f build/host/gen0/$b ] && continue; objs="$objs $o"; done
  for o in build/host/gen0/*.o; do objs="$objs $o"; done
fi
clang -o build/host/mewhost $RTDIR/*.o $XL $objs -Lbuild/sdl3-host/install/lib -Wl,-rpath,$ROOT/build/sdl3-host/install/lib -lSDL3 -lGL -lpthread -ldl -lm
ls -la build/host/mewhost
