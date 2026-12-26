// The original engine's library as the APK carries it (packed by the packNinEngine
// Gradle task): in pieces that are compressed one by one, so that any part can be
// read without the rest. A keyboard that is typing uses a third of the 29 MB.
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <mutex>
#include <vector>

namespace nin {

class EngineImage {
 public:
  // `packed` stays valid until `close` is called, when the image is destroyed.
  // `mapped`: it is a mapping of a file, whose pages can be let go of.
  EngineImage(const uint8_t* packed, size_t size, bool mapped, std::function<void()> close);
  ~EngineImage();
  EngineImage(const EngineImage&) = delete;
  EngineImage& operator=(const EngineImage&) = delete;

  bool valid() const { return image_ != nullptr; }
  uint32_t size() const { return size_; }  // of the library
  // Of the whole library, taken when the app was built.
  const std::array<uint8_t, 32>& sha256() const { return sha256_; }

  // Copies library bytes; false if they are not there. From any thread.
  bool read(uint32_t offset, void* out, uint32_t length) const;

  // Unpacked pieces are kept while the engine starts, which reads most of them in
  // no particular order; from this call on, only the few last ones.
  void startDone();
  // Lets go of what is unpacked now.
  void trim();

 private:
  bool unpack(uint32_t piece) const;
  void drop() const;

  const uint8_t* packed_;
  size_t packedSize_;
  bool mapped_;
  std::function<void()> close_;
  uint32_t size_ = 0, pieceSize_ = 0, count_ = 0;
  std::array<uint8_t, 32> sha256_{};
  std::vector<uint32_t> offsets_;  // of each piece in packed_, and the end

  mutable std::mutex lock_;
  mutable uint8_t* image_ = nullptr;  // address space for all of it; only unpacked pieces take memory
  mutable std::vector<bool> unpacked_;
  mutable uint32_t unpackedCount_ = 0;
  uint32_t keep_ = ~0u;
};

}  // namespace nin
