#include "world_renderer.hpp"

#include <GLES3/gl31.h>

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstring>

#include "world_module.hpp"
#include "world_shaders.hpp"

namespace aura::render {
namespace {

constexpr uint32_t kViewFloats = 32;
constexpr uint32_t kEnvFloats = 36 + MAX_ROOMS * ROOM_STRIDE;
// Every OpenGL ES 3 device takes uniform ranges that start at multiples of this.
constexpr uint32_t kAlign = 256;
constexpr uint32_t kMaterialFloats = kAlign / sizeof(float);
constexpr uint32_t kEnvAt = 2 * kAlign;
constexpr uint32_t kFrameBytes = kEnvAt + kEnvFloats * sizeof(float);
constexpr GLuint kInstanceBinding = 3;
constexpr uint32_t kInstanceBytes = INSTANCE_STRIDE * sizeof(float);
constexpr uint32_t kVertexBytes = VERTEX_STRIDE * sizeof(float);

/** The same curve as `encode` in the shaders, for the clear colour. */
float encode(float v) {
  const float c = v / (1 + v);
  return c < 0.0031308f ? c * 12.92f : 1.055f * std::pow(c, 1 / 2.4f) - 0.055f;
}

const void *offset(size_t bytes) { return reinterpret_cast<const void *>(bytes); }

/** Aims the bound vertex array's instance attributes at instance `first` of the bound array buffer. */
void point_instances(uint32_t first) {
  const size_t at = size_t{first} * kInstanceBytes;
  glVertexAttribPointer(3, 3, GL_FLOAT, GL_FALSE, kInstanceBytes, offset(at + INST_POS * 4));
  glVertexAttribPointer(4, 4, GL_UNSIGNED_BYTE, GL_TRUE, kInstanceBytes, offset(at + INST_COLOR * 4));
  glVertexAttribPointer(5, 4, GL_FLOAT, GL_FALSE, kInstanceBytes, offset(at + INST_ROT * 4));
  glVertexAttribPointer(6, 4, GL_FLOAT, GL_FALSE, kInstanceBytes, offset(at + INST_SCALE * 4));
}

}  // namespace

WorldRenderer::~WorldRenderer() { free_all(); }

bool WorldRenderer::create() {
  error_.clear();
  GLint major = 0;
  glGetIntegerv(GL_MAJOR_VERSION, &major);
  if (major < 3) {
    error_ = "This device has no OpenGL ES 3.";
    return false;
  }
  GLint minor = 0;
  glGetIntegerv(GL_MINOR_VERSION, &minor);
  separate_bindings_ = major > 3 || minor >= 1;
  glGenBuffers(kRing, instances_.data());
  glGenBuffers(kRing, frames_.data());
  for (const GLuint buffer : frames_) {
    glBindBuffer(GL_UNIFORM_BUFFER, buffer);
    glBufferData(GL_UNIFORM_BUFFER, kFrameBytes, nullptr, GL_DYNAMIC_DRAW);
  }
  instance_room_.fill(0);
  glGenBuffers(1, &material_buffer_);
  glBindBuffer(GL_UNIFORM_BUFFER, material_buffer_);
  // The sky can be the first thing drawn, and its program names this block without reading it.
  glBufferData(GL_UNIFORM_BUFFER, MATERIAL_STRIDE * sizeof(float), nullptr, GL_DYNAMIC_DRAW);
  glGenVertexArrays(1, &empty_);
  stale_ = true;
  // The sky is in every world, so a device that can't compile it can't draw any.
  sky_ = program(kShadeSky);
  return sky_ != 0;
}

void WorldRenderer::free_all() {
  for (const Mesh &mesh : meshes_) {
    glDeleteVertexArrays(kRing, mesh.vaos.data());
    glDeleteBuffers(1, &mesh.vertices);
    glDeleteBuffers(1, &mesh.indices);
  }
  for (const auto &[key, program] : programs_) glDeleteProgram(program);
  if (empty_) {
    glDeleteBuffers(kRing, instances_.data());
    glDeleteBuffers(kRing, frames_.data());
    glDeleteBuffers(1, &material_buffer_);
    glDeleteVertexArrays(1, &empty_);
  }
  context_lost();
}

void WorldRenderer::context_lost() {
  meshes_.clear();
  materials_.clear();
  programs_.clear();
  instances_.fill(0);
  frames_.fill(0);
  material_buffer_ = empty_ = program_now_ = vao_now_ = sky_ = 0;
  stale_ = true;
}

// ── What a world is made of ─────────────────────────────────────────────────────────────────────────

void WorldRenderer::set_mesh(uint32_t id, const float *vertices, uint32_t vertex_count, const uint32_t *indices,
                             uint32_t index_count, bool streams) {
  if (meshes_.size() <= id) meshes_.resize(id + 1);
  Mesh &mesh = meshes_[id];
  mesh.count = static_cast<GLsizei>(index_count);
  if (index_count == 0) return;
  if (!mesh.vaos[0]) {
    glGenBuffers(1, &mesh.vertices);
    glGenBuffers(1, &mesh.indices);
    mesh.instance_first.fill(UINT32_MAX);
    glGenVertexArrays(kRing, mesh.vaos.data());
    for (GLuint vao : mesh.vaos) {
      glBindVertexArray(vao);
      glBindBuffer(GL_ARRAY_BUFFER, mesh.vertices);
      glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, kVertexBytes, offset(0));
      glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, kVertexBytes, offset(12));
      glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, kVertexBytes, offset(24));
      glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, mesh.indices);
      for (GLuint array = 0; array < 7; array++) glEnableVertexAttribArray(array);
      if (separate_bindings_) {
        // ES 3.1 lets the mesh remember all four formats. Only the instance offset changes per draw.
        glVertexAttribFormat(3, 3, GL_FLOAT, GL_FALSE, INST_POS * 4);
        glVertexAttribFormat(4, 4, GL_UNSIGNED_BYTE, GL_TRUE, INST_COLOR * 4);
        glVertexAttribFormat(5, 4, GL_FLOAT, GL_FALSE, INST_ROT * 4);
        glVertexAttribFormat(6, 4, GL_FLOAT, GL_FALSE, INST_SCALE * 4);
        for (GLuint array = 3; array < 7; array++) glVertexAttribBinding(array, kInstanceBinding);
        glVertexBindingDivisor(kInstanceBinding, 1);
      } else {
        for (GLuint array = 3; array < 7; array++) glVertexAttribDivisor(array, 1);
      }
    }
  }
  // Fresh storage each time: the last frame may still be drawing from the old.
  const GLenum usage = streams ? GL_STREAM_DRAW : GL_STATIC_DRAW;
  glBindVertexArray(mesh.vaos[0]);
  glBindBuffer(GL_ARRAY_BUFFER, mesh.vertices);
  glBufferData(GL_ARRAY_BUFFER, static_cast<GLsizeiptr>(vertex_count) * kVertexBytes, vertices, usage);
  glBufferData(GL_ELEMENT_ARRAY_BUFFER, static_cast<GLsizeiptr>(index_count) * sizeof(uint32_t), indices, usage);
  glBindVertexArray(0);
}

void WorldRenderer::set_materials(const float *table, uint32_t count) {
  count = std::min(count, MAX_MATERIALS);
  materials_.assign(count, {});
  auto &padded = material_upload_;
  padded.resize(size_t{std::max(count, 1u)} * kMaterialFloats, 0);
  for (uint32_t i = 0; i < count; i++) {
    const float *from = table + i * MATERIAL_STRIDE;
    float *to = &padded[i * kMaterialFloats];
    std::copy(from, from + MATERIAL_STRIDE, to);
    const auto shade = static_cast<uint32_t>(from[MAT_SHADE]);
    const auto flags = static_cast<uint32_t>(from[MAT_FLAGS]);
    // Smoother than this and the highlight's peak leaves the range of a 16-bit float.
    to[MAT_ROUGHNESS] = std::max(to[MAT_ROUGHNESS], 0.1f);
    float *p = to + MAT_PARAMS;
    if (shade == SHADE_GLOW && flags & MATF_SOFT) {
      if (p[2] == 0) p[2] = 1;
    } else if (shade == SHADE_GLOW) {
      if (p[0] == 0) p[0] = 1.8f;  // How strong the rim is,
      if (p[1] == 0) p[1] = 2.5f;  // and how sharp.
    } else if (shade == SHADE_GRID) {
      if (p[0] == 0) p[0] = 1;
      if (p[1] == 0) p[1] = 0.02f;
      if (p[3] <= p[2]) p[3] = p[2] + 40;
    }

    Material &material = materials_[i];
    const bool added = flags & MATF_ADDITIVE;
    const bool grid = shade == SHADE_GRID;
    material.known = shade == SHADE_UNLIT || shade == SHADE_LIT || shade == SHADE_GLOW || grid;
    material.blend = added ? Blend::kAdded : (flags & MATF_BLEND) || grid ? Blend::kCoverage : Blend::kSolid;
    material.two_sided = flags & MATF_TWO_SIDED;
    material.writes_depth = !grid && !(flags & MATF_NO_DEPTH_WRITE);
    material.key = shade & kKeyShade;
    if (material.two_sided) material.key |= kKeyTwoSided;
    if (material.blend != Blend::kSolid) material.key |= kKeyBlend;
    if (added) material.key |= kKeyDissolve;
    if (flags & MATF_TUBE) material.key |= kKeyTube;
    if (flags & MATF_ROUND) material.key |= kKeyRound;
    if (flags & MATF_LAMP) material.key |= kKeyLamp;
    if (flags & MATF_SOFT) material.key |= kKeySoft;
    if (flags & MATF_CARD) material.key |= kKeyCard;
  }
  glBindBuffer(GL_UNIFORM_BUFFER, material_buffer_);
  glBufferData(GL_UNIFORM_BUFFER, static_cast<GLsizeiptr>(padded.size() * sizeof(float)), padded.data(), GL_DYNAMIC_DRAW);
  stale_ = true;
}

// ── Programs ────────────────────────────────────────────────────────────────────────────────────────

GLuint WorldRenderer::compile(GLenum kind, const std::string &source) {
  const GLuint shader = glCreateShader(kind);
  const char *text = source.c_str();
  glShaderSource(shader, 1, &text, nullptr);
  glCompileShader(shader);
  GLint fine = 0;
  glGetShaderiv(shader, GL_COMPILE_STATUS, &fine);
  if (fine) return shader;
  char log[1024] = "";
  glGetShaderInfoLog(shader, sizeof log, nullptr, log);
  error_ = std::string("A shader didn't compile: ") + log;
  glDeleteShader(shader);
  return 0;
}

GLuint WorldRenderer::program(uint32_t key) {
  const auto known = programs_.find(key);
  if (known != programs_.end()) return known->second;
  // A program that failed is remembered as 0, so it isn't tried again every frame.
  GLuint &made = programs_[key];
  const GLuint vertex = compile(GL_VERTEX_SHADER, vertex_source(key));
  const GLuint fragment = vertex ? compile(GL_FRAGMENT_SHADER, fragment_source(key)) : 0;
  if (!fragment) {
    glDeleteShader(vertex);
    return 0;
  }
  const GLuint program = glCreateProgram();
  glAttachShader(program, vertex);
  glAttachShader(program, fragment);
  glLinkProgram(program);
  glDeleteShader(vertex);
  glDeleteShader(fragment);
  GLint fine = 0;
  glGetProgramiv(program, GL_LINK_STATUS, &fine);
  if (!fine) {
    char log[1024] = "";
    glGetProgramInfoLog(program, sizeof log, nullptr, log);
    error_ = std::string("A shader didn't link: ") + log;
    glDeleteProgram(program);
    return 0;
  }
  const std::pair<const char *, GLuint> blocks[] = {{"Views", kBlockViews}, {"Env", kBlockEnv}, {"Material", kBlockMaterial}};
  for (const auto &[name, at] : blocks) {
    const GLuint index = glGetUniformBlockIndex(program, name);
    if (index != GL_INVALID_INDEX) glUniformBlockBinding(program, index, at);
  }
  return made = program;
}

void WorldRenderer::prepare() {
  stale_ = false;
  for (Material &material : materials_) {
    material.shader = material.known ? program(normalize_key(material.key | fog_ | dissolve_)) : 0;
  }
}

// ── A frame ─────────────────────────────────────────────────────────────────────────────────────────

void WorldRenderer::begin(const WorldModule &world, uint32_t views) {
  const float *env = world.env();
  const float *input = world.input();
  const uint32_t fog = env[ENV_FOG_START] > 0 && env[ENV_FOG_END] > env[ENV_FOG_START] ? kKeyFog : 0;
  // Where the room shows, distance fades things into it: there is no sky for them to take on.
  see_through_ = input[IN_BLEND] != static_cast<float>(BLEND_OPAQUE);
  const uint32_t dissolve = see_through_ ? kKeyDissolve : 0;
  if (fog != fog_ || dissolve != dissolve_) {
    fog_ = fog;
    dissolve_ = dissolve;
    stale_ = true;
  }
  if (stale_) prepare();

  // The buffer used longest ago, because the GPU may still be reading the others.
  slot_ = (slot_ + 1) % kRing;
  const size_t used = size_t{world.instance_count()} * kInstanceBytes;
  glBindBuffer(GL_ARRAY_BUFFER, instances_[slot_]);
  if (instance_room_[slot_] < used) {
    instance_room_[slot_] = std::max(used, size_t{64} * kInstanceBytes) * 3 / 2;
    glBufferData(GL_ARRAY_BUFFER, static_cast<GLsizeiptr>(instance_room_[slot_]), nullptr, GL_DYNAMIC_DRAW);
  }
  if (used) glBufferSubData(GL_ARRAY_BUFFER, 0, static_cast<GLsizeiptr>(used), world.instances());

  alignas(16) float frame[kFrameBytes / sizeof(float)] = {};
  for (uint32_t i = 0; i < kViews; i++) write_view(frame + i * kAlign / sizeof(float), input, i < views ? i : 0);
  write_env(frame + kEnvAt / sizeof(float), env, fog != 0, input[IN_TIME]);
  frame[kEnvAt / sizeof(float) + 3] *= exposure_;
  glBindBuffer(GL_UNIFORM_BUFFER, frames_[slot_]);
  glBufferSubData(GL_UNIFORM_BUFFER, 0, sizeof frame, frame);
  for (int i = 0; i < 3; i++) clear_[i] = see_through_ ? 0 : encode(env[ENV_SKY_HORIZON + i] * env[ENV_EXPOSURE] * exposure_);
}

void WorldRenderer::use(GLuint program) {
  if (program == program_now_) return;
  program_now_ = program;
  glUseProgram(program);
}

void WorldRenderer::set_state(Blend blend, bool cull, bool depth_write) {
  if (blend != blend_now_) {
    blend_now_ = blend;
    if (blend == Blend::kSolid) glDisable(GL_BLEND);
    else {
      glEnable(GL_BLEND);
      // Shaders write premultiplied colour. Added light leaves alpha alone, so where the room shows it
      // brightens the room instead of hiding it.
      if (blend == Blend::kCoverage) glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
      else glBlendFuncSeparate(GL_ONE, GL_ONE, GL_ZERO, GL_ONE);
    }
  }
  if (cull != cull_now_) {
    cull_now_ = cull;
    if (cull) glEnable(GL_CULL_FACE);
    else glDisable(GL_CULL_FACE);
  }
  if (depth_write != depth_write_now_) {
    depth_write_now_ = depth_write;
    glDepthMask(depth_write);
  }
}

void WorldRenderer::draw(const WorldModule &world, uint32_t view, const Target &target) {
  if (view == 0) stats_ = {};
  glBindFramebuffer(GL_FRAMEBUFFER, target.framebuffer);
  glViewport(target.x, target.y, target.width, target.height);
  // An OpenXR runtime shares this context and may have left it any way it liked.
  glDisable(GL_SCISSOR_TEST);
  glDisable(GL_STENCIL_TEST);
  glDisable(GL_BLEND);
  glDisable(GL_CULL_FACE);
  glEnable(GL_DEPTH_TEST);
  glDepthFunc(GL_LEQUAL);
  glDepthMask(GL_TRUE);
  glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
  glCullFace(GL_BACK);
  glFrontFace(GL_CCW);
  blend_now_ = Blend::kSolid;
  cull_now_ = false;
  depth_write_now_ = true;
  program_now_ = 0;
  vao_now_ = 0;
  glClearColor(clear_[0], clear_[1], clear_[2], see_through_ ? 0 : 1);
  glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

  const GLuint frame = frames_[slot_];
  glBindBufferRange(GL_UNIFORM_BUFFER, kBlockViews, frame, static_cast<GLintptr>(std::min(view, kViews - 1)) * kAlign, kViewFloats * sizeof(float));
  glBindBufferRange(GL_UNIFORM_BUFFER, kBlockEnv, frame, kEnvAt, kEnvFloats * sizeof(float));
  glBindBufferRange(GL_UNIFORM_BUFFER, kBlockMaterial, material_buffer_, 0, MATERIAL_STRIDE * sizeof(float));
  if (!separate_bindings_) glBindBuffer(GL_ARRAY_BUFFER, instances_[slot_]);
  const bool more = draw_list(world, false);
  if (!see_through_) draw_sky();
  if (more) draw_list(world, true);
  glDepthMask(GL_TRUE);
  glBindVertexArray(0);
  vao_now_ = 0;
}

/** Draws the solid or the see-through half of the list. Returns whether it left any of the other half. */
bool WorldRenderer::draw_list(const WorldModule &world, bool see_through_ones) {
  bool others = false;
  uint32_t bound = UINT32_MAX;
  const uint32_t *draw = world.draws();
  const uint32_t instances = world.instance_count();
  const int slot = slot_;
  const GLuint buffer = instances_[slot];
  for (uint32_t i = 0; i < world.draw_count(); i++, draw += DRAW_STRIDE) {
    const uint32_t at = draw[DRAW_MATERIAL], first = draw[DRAW_FIRST], count = draw[DRAW_COUNT];
    if (at >= materials_.size() || draw[DRAW_MESH] >= meshes_.size()) continue;
    const Material &material = materials_[at];
    if ((material.blend != Blend::kSolid) != see_through_ones) {
      others = true;
      continue;
    }
    Mesh &mesh = meshes_[draw[DRAW_MESH]];
    if (mesh.count == 0 || count == 0 || first > instances || count > instances - first) continue;
    if (!material.shader) {
      stats_.skipped++;
      continue;
    }
    if (at != bound) {
      bound = at;
      use(material.shader);
      glBindBufferRange(GL_UNIFORM_BUFFER, kBlockMaterial, material_buffer_, static_cast<GLintptr>(at) * kAlign, MATERIAL_STRIDE * sizeof(float));
      set_state(material.blend, !material.two_sided, material.writes_depth);
    }
    const GLuint vao = mesh.vaos[slot];
    if (vao_now_ != vao) {
      vao_now_ = vao;
      glBindVertexArray(vao);
    }
    if (mesh.instance_first[slot] != first) {
      if (separate_bindings_) {
        glBindVertexBuffer(kInstanceBinding, buffer, static_cast<GLintptr>(first) * kInstanceBytes, kInstanceBytes);
      } else {
        point_instances(first);
      }
      mesh.instance_first[slot] = first;
    }
    glDrawElementsInstanced(GL_TRIANGLES, mesh.count, GL_UNSIGNED_INT, nullptr, static_cast<GLsizei>(count));
    stats_.draws++;
    stats_.triangles += static_cast<uint32_t>(mesh.count) / 3 * count;
  }
  return others;
}

/** At the far plane after everything solid, so it only shades what is left. */
void WorldRenderer::draw_sky() {
  if (!sky_) return;
  use(sky_);
  set_state(Blend::kSolid, false, false);
  if (vao_now_ != empty_) {
    vao_now_ = empty_;
    glBindVertexArray(empty_);
  }
  glDrawArrays(GL_TRIANGLES, 0, 3);
}

// ── Uniforms ────────────────────────────────────────────────────────────────────────────────────────

void write_view(float *out, const float *input, uint32_t i) {
  const float *v = input + IN_VIEWS + i * VIEW_STRIDE;
  const float *p = v + 16;
  for (int c = 0; c < 4; c++) {
    for (int r = 0; r < 4; r++) {
      out[c * 4 + r] = p[r] * v[c * 4] + p[4 + r] * v[c * 4 + 1] + p[8 + r] * v[c * 4 + 2] + p[12 + r] * v[c * 4 + 3];
    }
  }
  // Half the width and height of the view at one metre, and where its centre lies.
  const float w = 1 / p[0], h = 1 / p[5];
  const float cx = p[8] * w, cy = p[9] * h;
  for (int k = 0; k < 3; k++) {
    // Rows of the view matrix are the camera's axes in the world.
    const float right = v[k * 4], up = v[k * 4 + 1], back = v[k * 4 + 2];
    out[16 + k] = -(right * v[12] + up * v[13] + back * v[14]);
    out[20 + k] = right * cx + up * cy - back;
    out[24 + k] = right * w;
    out[28 + k] = up * h;
  }
}

void write_env(float *out, const float *env, bool foggy, float time) {
  for (int k = 0; k < 3; k++) {
    const float top = env[ENV_SKY_TOP + k], horizon = env[ENV_SKY_HORIZON + k], ground = env[ENV_SKY_GROUND + k];
    out[k] = -env[ENV_SUN_DIR + k];
    out[4 + k] = env[ENV_SUN_COLOR + k];
    out[8 + k] = top;
    out[12 + k] = horizon;
    out[16 + k] = ground;
    // The sky fades from horizon to top quickly, so its average leans towards the top.
    out[20 + k] = top * 0.65f + horizon * 0.35f;
    out[24 + k] = ground * 0.8f + horizon * 0.2f;
  }
  out[3] = env[ENV_EXPOSURE];
  out[7] = env[ENV_FOG_START];
  out[11] = foggy ? 1 / std::max(env[ENV_FOG_END] - env[ENV_FOG_START], 1e-3f) : 0;
  const float reach = env[ENV_LAMP_REACH];
  for (int k = 0; k < 3; k++) {
    out[28 + k] = env[ENV_LAMP + k];
    out[32 + k] = reach > 0 ? env[ENV_LAMP_COLOR + k] : 0;
  }
  // Off, the lamp reaches a hundredth of a millimetre.
  out[31] = reach > 0 ? 1 / (reach * reach) : 1e10f;
  out[35] = time;
  for (uint32_t i = 0; i < MAX_ROOMS * ROOM_STRIDE; i++) out[36 + i] = env[ENV_ROOMS + i];
}

}  // namespace aura::render
