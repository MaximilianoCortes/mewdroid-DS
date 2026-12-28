/*
 * glsl_xlate.cpp - desktop GLSL (the game's #version 150 core shaders) ->
 * GLSL ES 3.10 for OpenGL ES hosts.
 *
 * GLSL ES has no implicit int->float conversions and other strictness the
 * game's shaders rely on, so the source is compiled for real: glslang parses it
 * as desktop GLSL and emits SPIR-V, SPIRV-Cross writes ESSL from that. Explicit
 * locations the round trip invents are removed again, so attributes keep
 * following glBindAttribLocation, uniforms are found by name and stage
 * interfaces match by name, exactly as with the original source.
 */
#include <glslang/Public/ShaderLang.h>
#include <glslang/Public/ResourceLimits.h>
#include <SPIRV/GlslangToSpv.h>
#include <spirv_glsl.hpp>

#include <algorithm>
#include <cctype>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <regex>
#include <string>
#include <vector>

extern "C" void w64_log(const char *fmt, ...);

static std::once_flag g_init;

/* ARM Mali Valhall (e.g. Mali-G57, Mali-G615) miscompiles non-square matrix
 * varyings (mat2x4) across VS->FS (both inside inter-stage structs and as standalone
 * varyings), corrupting the second column to read the first (e.g. (1,1,1,1)) and
 * washing the scene out to white. Split EVERY mat2x4 member inside any struct and
 * EVERY standalone inter-stage in/out mat2x4 varying into two plain vec4s before
 * SPIR-V compilation; combined with SPIRV-Cross force_flattened_io_blocks, no
 * mat2x4 varying crosses VS->FS while `uniform mat2x4` and VS `in mat2x4` vertex
 * attributes remain untouched. */
static void rewrite_for_mali(std::string &src, int gl_type)
{
    /* 1. Split any `mat2x4 <field>;` inside any `struct <Name> { ... }` block. */
    std::vector<std::string> struct_fields;
    size_t scan = 0;
    while ((scan = src.find("struct", scan)) != std::string::npos) {
        bool left_ok = (scan == 0 || !(isalnum((unsigned char)src[scan - 1]) || src[scan - 1] == '_'));
        bool right_ok = (scan + 6 < src.size() && isspace((unsigned char)src[scan + 6]));
        scan += 6;
        if (!left_ok || !right_ok) continue;
        size_t ob = src.find('{', scan);
        size_t semi = src.find(';', scan);
        if (ob == std::string::npos || (semi != std::string::npos && semi < ob)) continue;
        size_t cb = src.find('}', ob);
        if (cb == std::string::npos) break;
        std::string body = src.substr(ob, cb - ob);
        static const std::regex re_member(R"(\bmat2x4\s+([A-Za-z_]\w*)\s*;)");
        std::smatch m;
        std::string new_body;
        auto it = body.cbegin();
        bool changed = false;
        while (std::regex_search(it, body.cend(), m, re_member)) {
            std::string fld = m[1].str();
            new_body.append(it, m[0].first);
            new_body += "vec4 " + fld + "_0; vec4 " + fld + "_1;";
            it = m[0].second;
            changed = true;
            if (std::find(struct_fields.begin(), struct_fields.end(), fld) == struct_fields.end())
                struct_fields.push_back(fld);
        }
        if (changed) {
            new_body.append(it, body.cend());
            src.replace(ob, cb - ob, new_body);
            scan = ob + new_body.size() + 1;
        } else {
            scan = cb + 1;
        }
    }
    for (const auto &fld : struct_fields) {
        std::regex re_assign("\\b([A-Za-z_]\\w*)\\." + fld + "\\s*=\\s*([^;]+);");
        src = std::regex_replace(src, re_assign,
            "{ mat2x4 _cx_m = ($2); $1." + fld + "_0 = _cx_m[0]; $1." + fld + "_1 = _cx_m[1]; }");
        std::regex re_c0("\\." + fld + "\\s*\\[\\s*0\\s*\\]");
        std::regex re_c1("\\." + fld + "\\s*\\[\\s*1\\s*\\]");
        src = std::regex_replace(src, re_c0, "." + fld + "_0");
        src = std::regex_replace(src, re_c1, "." + fld + "_1");
        std::regex re_use("\\b([A-Za-z_]\\w*)\\." + fld + "\\b");
        src = std::regex_replace(src, re_use, "mat2x4($1." + fld + "_0, $1." + fld + "_1)");
    }

    /* 2. Split standalone inter-stage varyings: `out mat2x4 <name>;` in VS/GS or
     *    `in mat2x4 <name>;` in FS (never touch VS `in mat2x4` vertex attributes or uniforms). */
    const char *dir = (gl_type == 0x8B30 /* GL_FRAGMENT_SHADER */) ? "in" : "out";
    std::regex re_standalone(std::string(R"((^|[\n;{]\s*)((?:(?:flat|smooth|noperspective|centroid|highp|mediump|lowp)\s+)*))")
                             + dir + R"(\s+mat2x4\s+([A-Za-z_]\w*)\s*;)");
    std::vector<std::string> standalone_vars;
    {
        std::string out_src;
        std::smatch m;
        auto it = src.cbegin();
        while (std::regex_search(it, src.cend(), m, re_standalone)) {
            std::string lead = m[1].str(), qual = m[2].str(), name = m[3].str();
            out_src.append(it, m[0].first);
            out_src += lead + qual + dir + " vec4 " + name + "_0; " + qual + dir + " vec4 " + name + "_1;";
            it = m[0].second;
            if (std::find(standalone_vars.begin(), standalone_vars.end(), name) == standalone_vars.end())
                standalone_vars.push_back(name);
        }
        if (!standalone_vars.empty()) {
            out_src.append(it, src.cend());
            src = std::move(out_src);
        }
    }
    for (const auto &v : standalone_vars) {
        std::regex re_va("(^|[^.\\w])" + v + "\\s*=\\s*([^;]+);");
        src = std::regex_replace(src, re_va,
            "$1{ mat2x4 _cx_v = ($2); " + v + "_0 = _cx_v[0]; " + v + "_1 = _cx_v[1]; }");
        std::regex re_v0("(^|[^.\\w])" + v + "\\s*\\[\\s*0\\s*\\]");
        std::regex re_v1("(^|[^.\\w])" + v + "\\s*\\[\\s*1\\s*\\]");
        src = std::regex_replace(src, re_v0, "$1" + v + "_0");
        src = std::regex_replace(src, re_v1, "$1" + v + "_1");
        std::regex re_vu("(^|[^.\\w])" + v + "\\b");
        src = std::regex_replace(src, re_vu, "$1mat2x4(" + v + "_0, " + v + "_1)");
    }

    /* 3. Guard log2(max(dot(ddx, ddx), dot(ddy, ddy))) against 0.0 -> NaN/-Inf on Mali. */
    static const std::regex re_log(R"(log2\s*\(\s*max\s*\(\s*dot\s*\(\s*ddx\s*,\s*ddx\s*\)\s*,\s*dot\s*\(\s*ddy\s*,\s*ddy\s*\)\s*\)\s*\))");
    src = std::regex_replace(src, re_log, "log2(max(max(dot(ddx, ddx), dot(ddy, ddy)), 1e-10))");
}

static bool swap_text(std::string &src, const std::string &from, const std::string &to)
{
    bool any = false;
    for (size_t i = 0; (i = src.find(from, i)) != std::string::npos; i += to.size(), any = true) src.replace(i, from.size(), to);
    return any;
}

/* The specks of dust are worked out for the whole screen, twelve sums and four reads a pixel, even when the game's options have
 * them off and what comes out is multiplied by zero. */
static void no_work_for_nothing(std::string &src)
{
    static const std::string dust = "vec3 dust = textureBicubic(dust, v.texcoord.xy * vec2(16.0/9.0, 1.0) * .25 + dust_offset).rgb;";
    swap_text(src, dust, "vec3 dust_ = vec3(0.0); if (dust_toggle != 0.0 || hair_toggle != 0.0) dust_ = textureBicubic(dust, v.texcoord.xy * vec2(16.0/9.0, 1.0) * .25 + dust_offset).rgb; vec3 dust = dust_;");
}

/* Optional "Light effects" (W64_EFFECTS=light): skips fullscreen dust/grain/rays and simplifies lightmap & water reflection taps. */
static void light_effects(std::string &src, int gl_type)
{
    if (gl_type == 0x8B31 && src.find("float noise = texture(noise, screencoord * vec2(16, 9) * .1 + timer * vec2(.5, -1) * .05).r;") != std::string::npos)
        swap_text(src, "screencoord *= vec2(1, (16.0/9.0)) * .05;", "screencoord *= vec2(1, (16.0/9.0)) * .05; gl_Position = vec4(2.0, 2.0, 2.0, 1.0);");
    swap_text(src, "textureBicubic(lightmap, v.texcoord.xy)", "texture(lightmap, v.texcoord.xy)");
    if (src.find("uniform float hair_toggle;") != std::string::npos) {
        swap_text(src, "if(noise_toggle > 0){", "if(false){");
        swap_text(src, "dust = dust.rrr*dust_toggle+mix(vec3(0.0), dust.ggg, show_hair * hair_toggle);", "dust = vec3(0.0);");
        swap_text(src, "vec3 dust = textureBicubic(dust, v.texcoord.xy * vec2(16.0/9.0, 1.0) * .25 + dust_offset).rgb;", "vec3 dust = vec3(0.0);");
    }
    if (swap_text(src, "vec4 reflection_color = texture(reflections, rcoord) * (1.0/4.0);", "vec4 reflection_color = texture(reflections, rcoord);"))
        for (const char *d : { "0, 1", "1, 0", "0, -1", "-1, 0", "1, 1", "-1, -1", "-1, 1", "1, -1" })
            for (const char *k : { "8.0", "16.0" })
                swap_text(src, std::string("reflection_color += texture(reflections, rcoord + vec2(") + d + ")/rsize) * (1.0/" + k + ");", "");
}

static EShLanguage stage_of(const std::string &src, int gl_type)
{
    if (gl_type == 0x8B31) return EShLangVertex;     /* GL_VERTEX_SHADER */
    if (gl_type == 0x8B30) return EShLangFragment;   /* GL_FRAGMENT_SHADER */
    if (gl_type == 0x8DD9) return EShLangGeometry;   /* GL_GEOMETRY_SHADER */
    (void)src;
    return EShLangVertex;
}

/* Opt-in selective FP16 (W64_FP16=1): lowers color texture samplers, fragment outputs, and safe
 * fragment color vec3/vec4 temporaries to mediump (FP16) so Adreno/Mali execute dual-issue FP16
 * color math with lower GPR pressure, while keeping precision highp float default so ALL scalar/
 * vector/matrix uniforms, UBOs, inter-stage varyings, vec2 UVs, timer, gl_FragCoord, and R32F
 * samplerBuffer TBO lookups stay exact FP32 (zero link mismatch, zero atlas UV shimmer). */
static void apply_selective_fp16(std::string &out, EShLanguage st)
{
    if (st != EShLangVertex && st != EShLangFragment) return;
    if (out.find("floatBitsToInt") != std::string::npos ||
        out.find("intBitsToFloat") != std::string::npos ||
        out.find("uintBitsToFloat") != std::string::npos ||
        out.find("floatBitsToUint") != std::string::npos ||
        out.find("packHalf2x16") != std::string::npos ||
        out.find("gl_FragDepth") != std::string::npos) {
        return;
    }

    /* Apply identical sampler precision to BOTH VS and FS so any shared sampler (e.g. _noise)
     * matches precision across stages and never fails glLinkProgram. Trailing space ensures
     * sampler2DShadow / samplerBuffer / isampler / usampler remain untouched highp. */
    swap_text(out, "uniform highp sampler2D ", "uniform mediump sampler2D ");
    swap_text(out, "uniform sampler2D ", "uniform mediump sampler2D ");
    swap_text(out, "uniform highp sampler2DArray ", "uniform mediump sampler2DArray ");
    swap_text(out, "uniform sampler2DArray ", "uniform mediump sampler2DArray ");

    if (st != EShLangFragment) return;

    const bool has_inout = (out.find("inout ") != std::string::npos);
    std::string res;
    res.reserve(out.size() + 256);
    bool in_main = false;
    int brace_depth = 0;

    static const char *const k_highp_tokens[] = {
        "gl_FragCoord", "texcoord", "Texcoord", "TexCoord", "coord", "Coord",
        "uv", "UV", "pos", "Pos", "size", "Size", "timer", "Timer",
        "texelFetch", "textureSize", "dFdx", "dFdy", "ddx", "ddy",
        "log2", "pow(", "mat4", "mat3", "mat2", "offset", "Offset", nullptr
    };

    size_t pos = 0;
    while (pos < out.size()) {
        size_t nl = out.find('\n', pos);
        size_t end = (nl == std::string::npos) ? out.size() : nl + 1;
        std::string line = out.substr(pos, end - pos);
        pos = end;

        if (!in_main) {
            /* Global fragment color outputs: `out vec4 ...;` / `layout(location = 0) out vec4 ...;` */
            size_t out_kw = line.find("out vec4 ");
            if (out_kw == std::string::npos) out_kw = line.find("out vec3 ");
            if (out_kw != std::string::npos &&
                (out_kw == 0 || isspace((unsigned char)line[out_kw - 1])) &&
                line.find(';') != std::string::npos &&
                line.find("highp") == std::string::npos &&
                line.find("mediump") == std::string::npos &&
                line.find("lowp") == std::string::npos) {
                line.insert(out_kw + 4, "mediump ");
            }
            if (line.find("void main()") != std::string::npos) {
                in_main = true;
                brace_depth = 0;
                for (char ch : line) {
                    if (ch == '{') brace_depth++;
                    else if (ch == '}') brace_depth--;
                }
            }
        } else {
            if (!has_inout && brace_depth >= 1) {
                /* SPIRV-Cross emits local color temporaries inside main() indented by 4+ spaces */
                size_t indent = 0;
                while (indent < line.size() && line[indent] == ' ') indent++;
                if (indent >= 4 && line.find(" = ", indent) != std::string::npos &&
                    (line.compare(indent, 5, "vec4 ") == 0 || line.compare(indent, 5, "vec3 ") == 0)) {
                    bool keep_highp = false;
                    for (int k = 0; k_highp_tokens[k]; k++) {
                        if (line.find(k_highp_tokens[k]) != std::string::npos) {
                            keep_highp = true;
                            break;
                        }
                    }
                    if (!keep_highp) {
                        line.insert(indent, "mediump ");
                    }
                }
            }
            for (char ch : line) {
                if (ch == '{') brace_depth++;
                else if (ch == '}') {
                    brace_depth--;
                    if (brace_depth <= 0) in_main = false;
                }
            }
        }
        res += line;
    }
    out = std::move(res);
}

extern "C" char *w64_glsl_to_essl(const char *src_in, int gl_type, int es_version)
{
    std::call_once(g_init, [] { glslang::InitializeProcess(); });
    std::string src(src_in);
    /* glslang only emits OpenGL SPIR-V from #version 330 on; upgrade < 330 (150 core -> 330 core)
     * while preserving #version 430 core (e.g. cursor_latched.shader with std430 SSBOs). */
    size_t v = src.find("#version");
    if (v != std::string::npos) {
        size_t e = src.find('\n', v);
        int ver = atoi(src.c_str() + v + 8);
        if (ver < 330) src.replace(v, e - v, "#version 330 core");
    } else {
        src = "#version 330 core\n" + src;
    }
    static const bool light = [] { const char *e = getenv("W64_EFFECTS"); return e && !strcmp(e, "light"); }();
    static const bool fp16 = [] { const char *e = getenv("W64_FP16"); return e && *e && strcmp(e, "0") != 0; }();
    if (light) light_effects(src, gl_type);
    no_work_for_nothing(src);
    rewrite_for_mali(src, gl_type);
    EShLanguage st = stage_of(src, gl_type);
    glslang::TShader sh(st);
    const char *strs[] = { src.c_str() };
    sh.setStrings(strs, 1);
    sh.setEnvInput(glslang::EShSourceGlsl, st, glslang::EShClientOpenGL, 100);
    sh.setEnvClient(glslang::EShClientOpenGL, glslang::EShTargetOpenGL_450);
    sh.setEnvTarget(glslang::EShTargetSpv, glslang::EShTargetSpv_1_0);
    sh.setAutoMapLocations(true);
    sh.setAutoMapBindings(true);
    EShMessages msg = (EShMessages)(EShMsgDefault | EShMsgSpvRules);
    if (!sh.parse(GetDefaultResources(), 330, ECoreProfile, false, false, msg)) {
        w64_log("[glsl] parse failed: %s", sh.getInfoLog());
        return nullptr;
    }
    glslang::TProgram prog;
    prog.addShader(&sh);
    if (!prog.link(msg) || !prog.mapIO()) {
        w64_log("[glsl] link failed: %s", prog.getInfoLog());
        return nullptr;
    }
    std::vector<uint32_t> spv;
    glslang::SpvOptions so;
    so.generateDebugInfo = false;
    so.disableOptimizer = true;
    glslang::GlslangToSpv(*prog.getIntermediate(st), spv, &so);

    try {
        spirv_cross::CompilerGLSL x(std::move(spv));
        spirv_cross::ShaderResources r = x.get_shader_resources();
        auto strip = [&](const spirv_cross::SmallVector<spirv_cross::Resource> &list, bool loc, bool bind) {
            for (auto &res : list) {
                if (loc) x.unset_decoration(res.id, spv::DecorationLocation);
                if (bind) x.unset_decoration(res.id, spv::DecorationBinding);
            }
        };
        strip(r.gl_plain_uniforms, true, true);
        strip(r.sampled_images, true, true);
        strip(r.separate_images, true, true);
        strip(r.uniform_buffers, false, false);
        if (st == EShLangVertex) strip(r.stage_inputs, true, false);
        if (st != EShLangFragment) strip(r.stage_outputs, true, false);
        if (st != EShLangVertex) strip(r.stage_inputs, true, false);
        if (st == EShLangFragment && r.stage_outputs.size() <= 1) strip(r.stage_outputs, true, false);
        spirv_cross::CompilerGLSL::Options o;
        o.es = true;
        o.version = (uint32_t)es_version;
        o.fragment.default_float_precision = spirv_cross::CompilerGLSL::Options::Highp;
        o.fragment.default_int_precision = spirv_cross::CompilerGLSL::Options::Highp;
        o.enable_420pack_extension = false;
        o.emit_uniform_buffer_as_plain_uniforms = false;
        o.force_flattened_io_blocks = true;
        x.set_common_options(o);
        std::string out = x.compile();
        if (fp16) apply_selective_fp16(out, st);
        {
            const char *vdir = (st == EShLangFragment) ? "in" : "out";
            std::regex re_rem(std::string(R"((^|[\n;{]\s*)(?:(?:flat|smooth|noperspective|centroid|highp|mediump|lowp)\s+)*)")
                              + vdir + R"(\s+(?:(?:highp|mediump|lowp)\s+)?mat2x4\b)");
            if (std::regex_search(out, re_rem))
                w64_log("[glsl-warn] remaining mat2x4 %s-varying in stage %#x after Mali rewrite!", vdir, gl_type);
        }
        char *ret = (char *)malloc(out.size() + 1);
        memcpy(ret, out.c_str(), out.size() + 1);
        return ret;
    } catch (const std::exception &e) {
        w64_log("[glsl] SPIRV-Cross failed: %s", e.what());
        return nullptr;
    }
}
