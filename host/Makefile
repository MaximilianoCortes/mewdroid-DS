# Linux debug host (docker image mewgenics-build). From the repo root:
#   make -C host W64_LAZY_JIT=1 -j16  -> build/host/mewhost (clean-room Cranelift JIT, no gen/)
#   make -C host -j16                 -> build/host/mewhost (AOT gen/)
ROOT         := ..
GEN          ?= $(ROOT)/gen
OUT          ?= $(ROOT)/build/host
CC           := clang
SDL3         ?= $(ROOT)/build/sdl3-host/install
W64_LAZY_JIT ?= 0
JIT_LIB      := $(ROOT)/jit/target/release/libmewjit.a

GFLAGS := -O1 -w -fwrapv -fno-strict-aliasing -ffp-contract=off -g0 \
          -fno-unwind-tables -fno-asynchronous-unwind-tables \
          -I$(ROOT)/runtime/include -I$(GEN)
RFLAGS := -O1 -g -Wall -Wno-unused-function -Wno-unused-variable -fwrapv -fno-strict-aliasing \
          -ffp-contract=off -I$(ROOT)/runtime/include -I$(ROOT)/runtime/src -I$(SDL3)/include

ifeq ($(W64_LAZY_JIT),1)
RFLAGS += -DW64_LAZY_JIT=1
RT_DIR := $(OUT)/rt-lazy
else
RFLAGS += -I$(GEN)
RT_DIR := $(OUT)/rt
endif

GEN_SRC := $(sort $(wildcard $(GEN)/recomp_funcs_*.c)) $(GEN)/recomp_dispatch.c $(GEN)/recomp_imports.c
GEN_OBJ := $(patsubst $(GEN)/%.c,$(OUT)/gen/%.o,$(GEN_SRC))
RT_SRC  := $(sort $(wildcard $(ROOT)/runtime/src/*.c)) $(ROOT)/runtime/include/eh64.c $(ROOT)/host/main.c
RT_OBJ  := $(patsubst $(ROOT)/%.c,$(RT_DIR)/%.o,$(RT_SRC))

all: $(OUT)/mewhost

gen: $(OUT)/libgen.a

$(OUT)/gen/%.o: $(GEN)/%.c
	@mkdir -p $(dir $@)
	$(CC) $(GFLAGS) -c $< -o $@

$(OUT)/libgen.a: $(GEN_OBJ)
	rm -f $@; ar rcs $@ $^

$(RT_DIR)/%.o: $(ROOT)/%.c $(wildcard $(ROOT)/runtime/src/*.h) $(ROOT)/runtime/include/cpu64.h
	@mkdir -p $(dir $@)
	$(CC) $(RFLAGS) -c $< -o $@

ifeq ($(W64_LAZY_JIT),1)
$(JIT_LIB):
	cd $(ROOT)/jit && cargo build --release

XL_DIR := $(ROOT)/build/xlate-host
ifneq ($(wildcard $(XL_DIR)/lib/*.a),)
XL_OBJ := $(RT_DIR)/glsl_xlate.oxx
$(XL_OBJ): $(ROOT)/runtime/src/glsl_xlate.cpp
	@mkdir -p $(dir $@)
	clang++ -O2 -g -std=c++17 -I$(XL_DIR)/include -I$(XL_DIR)/include/glslang -I$(XL_DIR)/include/spirv_cross -c $< -o $@
XL_LIBS := $(XL_OBJ) -Wl,--start-group $(wildcard $(XL_DIR)/lib/*.a) -Wl,--end-group -lstdc++
else
XL_OBJ := $(RT_DIR)/xl_stub.oxx
$(XL_OBJ):
	@mkdir -p $(dir $@)
	printf 'char *w64_glsl_to_essl(const char *s, int t, int v) { (void)s; (void)t; (void)v; return 0; }\n' > $(RT_DIR)/xl_stub.c
	$(CC) -c $(RT_DIR)/xl_stub.c -o $@
XL_LIBS := $(XL_OBJ)
endif

$(OUT)/mewhost: $(RT_OBJ) $(XL_OBJ) $(JIT_LIB)
	$(CC) -o $@ $(RT_OBJ) $(XL_LIBS) $(JIT_LIB) -L$(SDL3)/lib -Wl,-rpath,$(abspath $(SDL3)/lib) -lSDL3 -lGL -lpthread -ldl -lm
else
$(OUT)/mewhost: $(RT_OBJ) $(OUT)/libgen.a
	$(CC) -o $@ $(RT_OBJ) $(OUT)/libgen.a -L$(SDL3)/lib -Wl,-rpath,$(abspath $(SDL3)/lib) -lSDL3 -lGL -lpthread -ldl -lm
endif

clean:
	rm -rf $(OUT)
.PHONY: all gen clean
