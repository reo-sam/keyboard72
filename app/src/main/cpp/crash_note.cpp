#include "crash_note.h"

#include <fcntl.h>
#include <unistd.h>

#include <mutex>

namespace nin {
namespace {
std::mutex g_lock;
std::string g_path;
}  // namespace

void setCrashNoteFile(const std::string& path) {
  std::lock_guard<std::mutex> lock(g_lock);
  g_path = path;
}

void writeCrashNote(const std::string& text) {
  std::lock_guard<std::mutex> lock(g_lock);
  if (g_path.empty()) return;
  const int fd = open(g_path.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
  if (fd < 0) return;
  size_t done = 0;
  while (done < text.size()) {
    const ssize_t n = write(fd, text.data() + done, text.size() - done);
    if (n <= 0) break;
    done += size_t(n);
  }
  close(fd);
}

}  // namespace nin
