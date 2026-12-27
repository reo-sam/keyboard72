#pragma once

#include <GLES2/gl2.h>

#include <map>

namespace nin {

// How solid the keyboard's background is: 1 (as the engine draws it) down to 0.
// Any thread; taken up with the next frame the engine draws.
void setBackgroundOpacity(float opacity);

// Makes the keyboard's background see-through while its letters stay solid.
//
// The engine draws every frame over opaque black and always ends up opaque. It
// starts with the background and the key shapes, then draws letters, icons and
// everything else on top. Between the two this scales what is there, color and
// alpha, by the opacity. The rest then blends as usual, and the finished
// picture goes to the window as it is: premultiplied, the way Android composes
// windows. At opacity 1 every call is passed on unchanged.
class SeeThrough {
 public:
  void clear(GLbitfield mask);
  void bindFramebuffer(GLenum target, GLuint framebuffer);
  void blendFunc(GLenum srcColor, GLenum dstColor, GLenum srcAlpha, GLenum dstAlpha);
  void useProgram(GLuint program);
  void deleteProgram(GLuint program) { kinds_.erase(program); }
  void drawArrays(GLenum mode, GLint first, GLsizei count);
  void release();

 private:
  // What a program draws, by its uniforms.
  enum class Kind { Untextured, Background, Shapes, Other };
  // Within a frame. Shapes: the background is there, and perhaps the keys.
  enum class Phase { Off, Start, Shapes, Done };

  Kind kindOf(GLuint program);
  bool onTop(GLsizei count);
  void fade();
  void applyBlend();

  float opacity_ = 1;
  Phase phase_ = Phase::Off;
  GLuint framebuffer_ = 0, target_ = 0, program_ = 0, fader_ = 0;
  GLenum blend_[4] = {GL_ONE, GL_ZERO, GL_ONE, GL_ZERO};
  std::map<GLuint, Kind> kinds_;
};

}  // namespace nin
