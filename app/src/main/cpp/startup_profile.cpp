#include "startup_profile.h"

#include <algorithm>
#include <cstdio>
#include <thread>

#include "guest.h"
#include "log.h"

namespace nin {
namespace {

struct Header {
  uint32_t magic = 0x3150534e;  // "NSP1"
  uint32_t count = 0;
  uint64_t checksum = 0;
};
constexpr uint32_t kMaxBlocks = 1u << 19;

uint64_t checksum(const std::vector<uint64_t>& blocks) {
  uint64_t v = 0xcbf29ce484222325ull;  // FNV-1a, by words
  for (uint64_t b : blocks) v = (v ^ b) * 0x100000001b3ull;
  return v;
}

void write(const std::string& path, const std::vector<uint64_t>& blocks) {
  Header header;
  header.count = uint32_t(blocks.size());
  header.checksum = checksum(blocks);
  const std::string unfinished = path + ".tmp";
  FILE* f = std::fopen(unfinished.c_str(), "wb");
  if (!f) return;
  bool ok = std::fwrite(&header, sizeof header, 1, f) == 1 &&
            std::fwrite(blocks.data(), sizeof(uint64_t), blocks.size(), f) == blocks.size();
  ok = std::fclose(f) == 0 && ok;
  if (ok && std::rename(unfinished.c_str(), path.c_str()) == 0) NIN_LOGI("startup profile: saved %zu blocks", blocks.size());
  else std::remove(unfinished.c_str());
}

}  // namespace

std::vector<uint64_t> loadStartupProfile(const std::string& path, const Guest& guest) {
  std::vector<uint64_t> blocks;
  FILE* f = std::fopen(path.c_str(), "rb");
  if (!f) return blocks;
  Header header;
  const uint32_t magic = header.magic;
  if (std::fread(&header, sizeof header, 1, f) == 1 && header.magic == magic && header.count <= kMaxBlocks) {
    blocks.resize(header.count);
    if (std::fread(blocks.data(), sizeof(uint64_t), blocks.size(), f) != blocks.size() ||
        checksum(blocks) != header.checksum)
      blocks.clear();
  }
  std::fclose(f);
  // The low half of an entry is the block's address.
  blocks.erase(std::remove_if(blocks.begin(), blocks.end(),
                              [&](uint64_t b) { return !guest.isEngineCode(uint32_t(b)); }),
               blocks.end());
  return blocks;
}

void saveStartupProfile(const std::string& path, std::vector<uint64_t> blocks, size_t known) {
  if (path.empty() || blocks.size() > kMaxBlocks || blocks.size() <= known + known / 20) return;
  std::thread([path, blocks = std::move(blocks)] { write(path, blocks); }).detach();
}

}  // namespace nin
