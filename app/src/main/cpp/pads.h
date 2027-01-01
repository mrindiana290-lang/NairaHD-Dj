#pragma once
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <mutex>
#include <vector>
// Eight one-shot sample pads, each with its own pitch in semitones.
struct Pads {
  struct Pad { std::vector<int16_t> pcm; int sr = 48000; std::atomic<int> semi{0}; std::atomic<bool> hit{false}; double pos = -1; };
  Pad pad[8]; std::mutex lock;
  void set(int i, std::vector<int16_t> pcm, int sr, int semi) {
    std::lock_guard<std::mutex> l(lock); pad[i].pcm.swap(pcm); pad[i].sr = sr; pad[i].semi = semi; pad[i].pos = -1; }
  void copy(int from, int to, int semi) { set(to, pad[from].pcm, pad[from].sr, semi); } // UI thread is the only writer
  void render(float* out, int frames, int outSr) {
    std::unique_lock<std::mutex> l(lock, std::try_to_lock); if (!l) return;
    for (auto& p : pad) {
      if (p.hit.exchange(false)) p.pos = 0;
      if (p.pos < 0) continue;
      const double step = (double)p.sr/outSr*std::pow(2.0, p.semi/12.0); const size_t n = p.pcm.size()/2;
      for (int i = 0; i < frames; i++, p.pos += step) {
        size_t a = (size_t)p.pos; if (a + 1 >= n) { p.pos = -1; break; }
        float f = (float)(p.pos - a), edge = (float)std::min({1.0, p.pos/96, (n - 1 - p.pos)/96});
        for (int c = 0; c < 2; c++) out[i*2+c] += edge*(p.pcm[a*2+c]*(1-f) + p.pcm[a*2+2+c]*f)/32768.f;
      }
    }
  }
  bool save(int i, const char* path) {
    FILE* f = std::fopen(path, "wb"); if (!f) return false;
    int h[3] = { pad[i].sr, pad[i].semi, (int)pad[i].pcm.size() };
    std::fwrite(h, sizeof h, 1, f); std::fwrite(pad[i].pcm.data(), 2, pad[i].pcm.size(), f); return std::fclose(f) == 0; }
  int restore(int i, const char* path) { // returns pitch, or -100 if there is nothing saved
    FILE* f = std::fopen(path, "rb"); if (!f) return -100;
    int h[3]; bool ok = std::fread(h, sizeof h, 1, f) == 1 && h[2] > 0 && h[2] < 4000000;
    std::vector<int16_t> v; if (ok) { v.resize(h[2]); ok = std::fread(v.data(), 2, v.size(), f) == v.size(); }
    std::fclose(f); if (!ok) return -100; set(i, std::move(v), h[0], h[1]); return h[1]; }
};
