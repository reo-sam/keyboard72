#include "see_through.h"

#include <algorithm>
#include <atomic>

#include "log.h"

namespace nin {
namespace {

std::atomic<float> g_opacity{1};

// Keys are drawn as nine-part boxes, two triangles a part, all in one call.
constexpr GLsizei kBox = 54;

// A vertex attribute the engine's shaders don't reach (GLES 2 has at least 8).
constexpr GLuint kCorner = 7;

GLuint makeFader() {
  const char* vertex = "attribute vec2 corner; void main() { gl_Position = vec4(corner, 0.0, 1.0); }";
  const char* fragment = "precision mediump float; void main() { gl_FragColor = vec4(0.0); }";
  const GLuint program = glCreateProgram();
  for (const auto& [type, source] : {std::pair{GL_VERTEX_SHADER, vertex}, {GL_FRAGMENT_SHADER, fragment}}) {
    const GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    glAttachShader(program, shader);
    glDeleteShader(shader);  // goes with the program
  }
  glBindAttribLocation(program, kCorner, "corner");
  glLinkProgram(program);
  GLint linked = 0;
  glGetProgramiv(program, GL_LINK_STATUS, &linked);
  if (!linked) NIN_LOGE("see-through: the shader did not link");
  return program;
}

void setEnabled(GLenum what, GLboolean on) { on ? glEnable(what) : glDisable(what); }

}  // namespace

void setBackgroundOpacity(float opacity) { g_opacity = std::clamp(opacity, 0.f, 1.f); }

SeeThrough::Kind SeeThrough::kindOf(GLuint program) {
  auto it = kinds_.find(program);
  if (it != kinds_.end()) return it->second;
  auto has = [program](const char* name) { return glGetUniformLocation(program, name) >= 0; };
  const Kind kind = !has("_r_tex1")                       ? Kind::Untextured
                    : has("gradient_startcol")            ? Kind::Background
                    : has("tintcolor") && has("_r_color") ? Kind::Shapes
                                                          : Kind::Other;
  return kinds_[program] = kind;
}

// Whether this call draws on top of the background and the keys. Single icons
// share the keys' program, but are smaller.
bool SeeThrough::onTop(GLsizei count) {
  switch (kindOf(program_)) {
    case Kind::Untextured:
    case Kind::Background: return false;
    case Kind::Shapes: return count < kBox;
    default: return true;
  }
}

void SeeThrough::clear(GLbitfield mask) {
  glClear(mask);
  if (!(mask & GL_COLOR_BUFFER_BIT)) return;
  const bool was = phase_ != Phase::Off;
  opacity_ = g_opacity;
  target_ = framebuffer_;
  phase_ = opacity_ < 1 ? Phase::Start : Phase::Off;
  if (was != (phase_ != Phase::Off)) applyBlend();
}

void SeeThrough::bindFramebuffer(GLenum target, GLuint framebuffer) {
  // A picture with nothing on top of its background is faded when it is done.
  if (framebuffer != framebuffer_ && framebuffer_ == target_ && (phase_ == Phase::Start || phase_ == Phase::Shapes)) fade();
  glBindFramebuffer(target, framebuffer);
  framebuffer_ = framebuffer;
}

void SeeThrough::blendFunc(GLenum srcColor, GLenum dstColor, GLenum srcAlpha, GLenum dstAlpha) {
  const GLenum blend[] = {srcColor, dstColor, srcAlpha, dstAlpha};
  std::copy(blend, blend + 4, blend_);
  applyBlend();
}

// The engine adds up alpha, which is all the same to it. Here alpha has to
// come out right: covered by what is drawn over it, and unchanged by light.
void SeeThrough::applyBlend() {
  if (phase_ == Phase::Off) glBlendFuncSeparate(blend_[0], blend_[1], blend_[2], blend_[3]);
  else if (blend_[1] == GL_ONE) glBlendFuncSeparate(blend_[0], blend_[1], GL_ZERO, GL_ONE);
  else glBlendFuncSeparate(blend_[0], blend_[1], GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
}

void SeeThrough::useProgram(GLuint program) {
  glUseProgram(program);
  program_ = program;
}

void SeeThrough::drawArrays(GLenum mode, GLint first, GLsizei count) {
  if (phase_ == Phase::Off) return glDrawArrays(mode, first, count);
  if (framebuffer_ == 0 && target_ != 0) {  // the finished picture, to the window
    const GLboolean blend = glIsEnabled(GL_BLEND);
    glDisable(GL_BLEND);
    glDrawArrays(mode, first, count);
    return setEnabled(GL_BLEND, blend);
  }
  if (framebuffer_ == target_) {
    if (phase_ == Phase::Start && count >= kBox && !onTop(count)) phase_ = Phase::Shapes;
    else if (phase_ == Phase::Shapes && onTop(count)) fade();
  }
  glDrawArrays(mode, first, count);
}

// Scales the whole picture so far by the opacity.
void SeeThrough::fade() {
  static const GLfloat corners[] = {-1, -1, 3, -1, -1, 3};  // one triangle over everything
  if (!fader_) fader_ = makeFader();
  const GLenum switches[] = {GL_SCISSOR_TEST, GL_DEPTH_TEST, GL_STENCIL_TEST, GL_CULL_FACE, GL_BLEND};
  GLboolean on[5];
  for (int i = 0; i < 5; i++) on[i] = glIsEnabled(switches[i]);
  GLint buffer = 0;
  glGetIntegerv(GL_ARRAY_BUFFER_BINDING, &buffer);
  for (int i = 0; i < 4; i++) glDisable(switches[i]);
  glEnable(GL_BLEND);
  glBlendColor(0, 0, 0, opacity_);
  glBlendFunc(GL_ZERO, GL_CONSTANT_ALPHA);
  glUseProgram(fader_);
  glBindBuffer(GL_ARRAY_BUFFER, 0);
  glEnableVertexAttribArray(kCorner);
  glVertexAttribPointer(kCorner, 2, GL_FLOAT, GL_FALSE, 0, corners);
  glDrawArrays(GL_TRIANGLES, 0, 3);
  glDisableVertexAttribArray(kCorner);
  glBindBuffer(GL_ARRAY_BUFFER, GLuint(buffer));
  glUseProgram(program_);
  for (int i = 0; i < 5; i++) setEnabled(switches[i], on[i]);
  applyBlend();
  phase_ = Phase::Done;
}

void SeeThrough::release() {
  if (fader_) glDeleteProgram(fader_);
  *this = SeeThrough();
}

}  // namespace nin
