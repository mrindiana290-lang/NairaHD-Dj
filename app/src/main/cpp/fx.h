#pragma once
#include <algorithm>
#include <cmath>
#include <vector>
// One insert effect per deck. All memory is allocated up front.
struct Fx { // 0 off, 1 delay, 2 reverb, 3 flanger, 4 chorus, 5 phaser, 6 filter sweep
  static constexpr int N = 1 << 17;
  std::vector<float> ring = std::vector<float>(N*2, 0.f), comb = std::vector<float>(8*1700, 0.f);
  size_t w = 0; double lfo = 0; float ap[2][4]{}, fb[2]{}, lo[2]{}, band[2]{};
  int type = 0, sr = 48000; double beat = 0.5; // seconds
  void clear() { std::fill(ring.begin(), ring.end(), 0.f); std::fill(comb.begin(), comb.end(), 0.f); }
  float tap(double d, int c) const { double r = w + N - d; size_t n = (size_t)r; float f = r - n;
    return ring[(n % N)*2+c]*(1-f) + ring[((n+1) % N)*2+c]*f; }
  float run(float x, int c, float amt) {
    ring[w*2+c] = x;
    float m = 0.5f - 0.5f*(float)std::cos(lfo);
    switch (type) {
      case 1: return x + amt*tap(std::min(beat*0.5*sr, N - 2.0), c);
      case 2: { static const int len[4] = {1557, 1617, 1491, 1422}; float s = 0;
        for (int i = 0; i < 4; i++) { float* b = &comb[(c*4+i)*1700]; size_t j = w % (len[i] + c*23);
          float o = b[j]; b[j] = x + o*0.82f; s += o; }
        return x + amt*s*0.2f; }
      case 3: return x + amt*tap(sr*(0.0005 + 0.004*m), c);
      case 4: return x + amt*0.7f*tap(sr*(0.015 + 0.008*(c ? 1 - m : m)), c);
      case 5: { float a = -0.9f + 0.7f*m, y = x + fb[c]*0.5f;
        for (int i = 0; i < 4; i++) { float o = a*y + ap[c][i]; ap[c][i] = y - a*o; y = o; }
        fb[c] = y; return x + amt*y; }
      case 6: { float g = 2*std::sin(3.14159f*(200 + 5000*m*m)/sr);
        lo[c] += g*band[c]; float hi = x - lo[c] - 0.5f*band[c]; band[c] += g*hi;
        return x + amt*(lo[c] - x); }
      default: return x;
    }
  }
  // Call once per frame. Modulation period: 4 beats (chorus: 1 s).
  void tick() { w = (w + 1) % N; lfo += 6.283185307/(sr*(type == 4 ? 1.0 : beat*4)); if (lfo > 6.283185307) lfo -= 6.283185307; }
};
