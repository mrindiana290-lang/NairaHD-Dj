#pragma once
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <mutex>
#include <vector>
#include "fx.h"
#include "pads.h"
constexpr double PI = 3.14159265358979323846;

struct Track { std::vector<int16_t> pcm; int sr = 48000; double bpm = 0, first = 0, down = 0, start = 0;
  size_t frames() const { return pcm.size() / 2; } };

// Fourier tempogram over the onset envelope (first 120 s), 85-175 BPM.
inline void analyse(Track& t) {
  const int hop = 256; size_t n = t.frames() / hop;
  std::vector<float> o(n); float lp = 0, pl = 0, ph = 0;
  for (size_t i = 0; i < n; i++) { float el = 0, eh = 0;
    for (int k = 0; k < hop; k++) { float s = t.pcm[(i*hop+k)*2] / 32768.f; lp += 0.02f*(s - lp); el += lp*lp; eh += (s-lp)*(s-lp); }
    float l = std::log(1 + 1000*el/hop), h = std::log(1 + 1000*eh/hop);
    o[i] = 1.5f*std::max(0.f, l - pl) + std::max(0.f, h - ph); pl = l; ph = h; }
  const double fps = (double)t.sr / hop; const int maxLag = (int)(fps*60*4/70) + 2;
  if (n < (size_t)maxLag*2) return;
  double mean = 0; for (float v : o) mean += v; mean /= n;
  std::vector<double> ac(maxLag, 0);
  for (int L = 1; L < maxLag; L++) { double s = 0; for (size_t i = L; i < n; i++) s += (o[i]-mean)*(o[i-L]-mean); ac[L] = s/(n-L); }
  auto at = [&](double L) { int a = (int)L; double f = L - a; // strongest value near the lag
    double v = ac[a]*(1-f) + ac[a+1]*f; return std::max(0.0, v); };
  double rough = 120, best = -1;
  for (double b = 70; b <= 180; b += 0.1) { double P = fps*60/b, w = std::log2(b/115)/0.8;
    double s = (at(P) + at(2*P) + at(std::min(4*P, maxLag - 2.0)) + 0.5*at(P/2)) * std::exp(-0.5*w*w);
    if (s > best) { best = s; rough = b; } }
  std::vector<float> wide(o); for (size_t i = 1; i + 1 < n; i++) wide[i] = std::max({o[i], 0.6f*o[i-1], 0.6f*o[i+1]});
  best = -1;
  for (double b = rough - 0.6; b <= rough + 0.6; b += 0.01) { double P = fps*60/b;
    for (double off = 0; off < P; off += 1) { double s = 0; int c = 0;
      for (double x = off; x + 1 < n; x += P) { s += wide[(size_t)(x + 0.5)]; c++; }
      if (s/c > best) { best = s/c; t.bpm = b; t.first = off*hop + hop/2; } } }
  // Downbeat guess: the beat of four carrying the most bass.
  double beat = 60.0*t.sr/t.bpm, sum[4]{}; if (t.bpm <= 0) return;
  for (int b = 0; ; b++) { size_t at = (size_t)(t.first + b*beat); if (at + 4800 >= t.frames()) break; float lp = 0;
    for (int i = 0; i < 4800; i++) { lp += 0.02f*(t.pcm[(at+i)*2]/32768.f - lp); sum[b%4] += lp*lp; } }
  t.down = t.first + (std::max_element(sum, sum+4) - sum)*beat;
}

// Where sound begins and where the last full-energy bar ends, in seconds, on bar lines.
inline void sections(const Track& t, double& intro, double& outro) {
  const double total = (double)t.frames()/t.sr; intro = 0; outro = total;
  const double bar = t.bpm > 0 ? 240/t.bpm : 2, first = t.bpm > 0 ? std::fmod((double)t.down/t.sr, bar) : 0;
  std::vector<double> level;
  for (double at = first; at + bar <= total; at += bar) {
    size_t a = (size_t)(at*t.sr), b = std::min(t.frames(), (size_t)((at+bar)*t.sr)); double sum = 0; int n = 0;
    for (size_t i = a; i < b; i += 8, n++) { double v = t.pcm[i*2]/32768.0; sum += v*v; }
    level.push_back(std::sqrt(sum/std::max(n, 1))); }
  if (level.size() < 8) return;
  std::vector<double> sorted(level); std::sort(sorted.begin(), sorted.end());
  const double typical = sorted[sorted.size()/2];
  for (size_t i = 0; i < level.size(); i++) if (level[i] > 0.08*typical) { intro = first + i*bar; break; }
  for (size_t i = level.size(); i-- > 0;) if (level[i] > 0.75*typical) { outro = first + (i+1)*bar; break; }
}

struct Deck {
  Track track; std::mutex lock, writeLock; int gen = 0; // writeLock: loader threads only
  std::atomic<bool> playing{false}, sync{false};
  std::atomic<float> rate{1}, vol{1}, low{1}, mid{1}, high{1}, filter{0}; // filter: -1 LP .. +1 HP
  std::atomic<double> pos{0}, seek{-1}, loopA{-1}, loopB{-1};
  std::atomic<float> echo{0}, bend{0};
  std::atomic<bool> keylock{true}, held{false};
  std::atomic<double> scratch{0};
  Fx fx; std::atomic<int> fxType{0}; std::atomic<float> fxAmt{0.5f}, roll{0};
  std::atomic<bool> spin{false}, glide{false}; bool aligned = false, free = false;
  double mark = -1, slip = 0, rollA = 0; bool rolling = false; float spinV = 0;
  void loopIn() { mark = pos; }
  void loopOut() { double b = pos; if (mark >= 0 && b - mark > 1000) { loopA = -1; loopB = b; loopA = mark; } }
  void loopScale(double f) { double a = loopA; if (a < 0) return; double len = (loopB - a)*f; if (len > 1000) loopB = a + len; }
  double cur = 0, prev = 0; int gk = 0; bool engaged = false; // key-lock grain heads
  float read(double q, int c) const {
    if (q < 0) q = 0; size_t n = (size_t)q; if (n + 2 >= track.frames()) return 0;
    float a = track.pcm[(n ? n-1 : 0)*2+c], b = track.pcm[n*2+c], d = track.pcm[n*2+2+c], e = track.pcm[n*2+4+c], f = (float)(q-n);
    return (b + 0.5f*f*(d - a + f*(2*a - 5*b + 4*d - e + f*(3*(b - d) + e - a)))) / 32768.f; }
  double soft = 0; bool wasTouch = false;
  std::atomic<int> pattern{0}; std::atomic<double> shift{0}; // tempo scratch; waveform drag (seconds)
  double st = 0, anchor = 0; int wasSc = 0; float gs = 1;
  // Start of the next grain: the offset near p that best continues from 'from'.
  double match(double from, double p, double base) const {
    const long total = (long)track.frames(); const int16_t* s16 = track.pcm.data();
    auto mono = [&](double q) { long n = (long)q; return n < 0 || n >= total ? 0.0 : (double)(s16[n*2] + s16[n*2+1]); };
    auto score = [&](double o) { double s = 0, e = 1;
      for (int i = 0; i < 768; i += 8) { double a = mono(from + i*base), b = mono(p + o + i*base); s += a*b; e += b*b; }
      return s/std::sqrt(e) - std::fabs(o)*1e-3; };
    double best = -1e30; int at = 0;
    for (int o = -512; o <= 512; o += 4) { double s = score(o); if (s > best) { best = s; at = o; } }
    for (int o = at - 3, c = at; o <= c + 3; o++) { double s = score(o); if (s > best) { best = s; at = o; } }
    return p + at; }
  std::vector<float> delay = std::vector<float>(192000, 0.f); size_t w = 0; int tail = 0;
  // Beat loop from the current beat; beats <= 0 exits.
  void loop(double beats) {
    double len = beatLen(); loopA = -1; if (beats <= 0 || len <= 0) return;
    double a = track.first + std::floor((pos - track.first)/len)*len; if (a < 0) a += len;
    loopB = a + beats*len; loopA = a; }
  float lp[2]{}, hp[2]{}, ic1[2]{}, ic2[2]{}, g[4]{0,1,1,1};

  void load(Track&& t) { std::lock_guard<std::mutex> w(writeLock); std::lock_guard<std::mutex> l(lock); gen++; playing = false; track = std::move(t); pos = track.start; seek = -1; loopA = -1; mark = -1; rolling = false; spin = false; spinV = 0; pattern = 0; wasSc = 0; shift = 0; rate = 1; sync = false; glide = false; free = false; fx.clear(); std::fill(delay.begin(), delay.end(), 0.f); }
  double beatLen() const { return track.bpm > 0 ? 60.0*track.sr/track.bpm : 0; }

  // Adds into out. Never blocks or allocates.
  void render(float* out, int frames, int outSr, float xgain) {
    std::unique_lock<std::mutex> l(lock, std::try_to_lock);
    if (!l || track.frames() < 2) return;
    double p = pos, s = seek.exchange(-1); if (s >= 0) { p = s; aligned = false; }
    if (glide) { float r = rate, m = 0.01f*frames/outSr; rate = r + std::clamp(1 - r, -m, m); if (std::fabs(1 - r) <= m) glide = false; }
    bool on = playing; double base = (double)track.sr / outSr; float bn = bend; bool touch = held;
    double step = (rate + bn) * base; bend = bn * std::exp(-frames/(0.15f*outSr));
    float target[4] = { (on || touch || pattern) ? vol*xgain : 0.f, low, mid, high };
    float aL = 1 - std::exp(-2*PI*250/outSr), aH = 1 - std::exp(-2*PI*2500/outSr);
    float f = filter, hz = f < 0 ? 20000*std::pow(0.006f, -f) : 20*std::pow(250.f, f);
    float k = 1.0f, gg = std::tan(PI*std::min(hz, outSr*0.45f)/outSr);
    float a1 = 1/(1 + gg*(gg+k)), a2 = gg*a1, a3 = gg*a2;
    double la = loopA, lb = loopB;
    // Echo: 3/4 beat of the playing tempo, 375 ms if unknown.
    double sec = track.bpm > 0 ? 45.0/(track.bpm*rate) : 0.375;
    size_t d = std::min((size_t)(sec*outSr), delay.size()/2 - 1), ring = delay.size()/2;
    p = std::max(0.0, p + shift.exchange(0)*track.sr);
    int sc = pattern; double bl = beatLen() > 0 ? beatLen() : track.sr*0.5;
    if (sc && !wasSc) { anchor = p; st = 0; }
    if (!sc && wasSc) p = anchor + st*bl; // carry on where the song would be
    wasSc = sc; touch = touch || sc;
    float wet = echo, amt = fxAmt, rb = roll;
    fx.type = fxType; fx.sr = outSr; fx.beat = track.bpm > 0 ? 60.0/(track.bpm*rate) : 0.5;
    for (int i = 0; i < frames; i++) {
      for (int j = 0; j < 4; j++) g[j] += (target[j] - g[j]) * 0.004f;
      bool live = on || touch || g[0] >= 0.0001f;
      if (live) tail = outSr*4; else if (tail <= 0) break; else tail--;
      float hush = 1;
      if (held) { double a = 1/(0.012*outSr); if (!wasTouch) soft = p;
        soft += (scratch - soft)*a; step = std::clamp((soft - p)*a, -8.0, 8.0); hush = std::min(1.0, std::fabs(step)*10); }
      wasTouch = held;
      if (sc) { const double tau = 2*PI; st += rate*base/bl; double off = 0, half = st*2 - std::floor(st*2); float gate = 1;
        if (sc == 1) off = 0.25*(1 - std::cos(tau*2*st))/2;                       // baby
        else if (sc == 2) { off = 0.2*std::min(half*2, 1.0); gate = half < 0.5; } // stab
        else if (sc == 3) { off = 0.15*(1 - std::cos(tau*4*st))/2; gate = std::fabs(std::sin(tau*4*st)) > 0.5; } // chirp
        else { off = st; gate = st*8 - std::floor(st*8) < 0.5; }                  // transform
        p = std::max(0.0, anchor + off*bl); step = 0; gs += (gate - gs)*0.02f; hush = gs; }
      if (!touch && la >= 0 && p >= lb) p = la + std::fmod(p - la, lb - la);
      // Beat roll: repeat a slice, then resume where the track would have been.
      double rl = rb*beatLen();
      if (rl > 0 && on && !touch) {
        if (!rolling) { rolling = true; slip = p; rollA = track.first + std::floor((p - track.first)/rl)*rl; }
        if (p >= rollA + rl) p = rollA + std::fmod(p - rollA, rl);
        slip += step;
      } else if (rolling) { rolling = false; p = slip; }
      if (spin && on) { // backspin: reverse, slow down, stop
        if (spinV == 0) spinV = -4;
        step = spinV*base; spinV *= 1 - 1/(0.35f*outSr);
        if (spinV > -0.2f) { playing = on = false; spin = false; spinV = 0; }
      }
      size_t n = (size_t)p; if (n + 1 >= track.frames()) { playing = on = false; g[0] = 0; pos = track.start; return; }
      bool kl = keylock && on && !touch && !spin && std::fabs(rate + bn - 1) > 0.002f;
      if (kl) {
        if (!engaged) { cur = p; gk = 0; engaged = true; }
        if (gk == 0) { prev = cur; cur = match(prev, p, base); }
      } else engaged = false;
      for (int c = 0; c < 2; c++) {
        float x = 0;
        if (live && kl) { float m = std::min(gk/512.f, 1.f); x = read(prev, c)*(1-m) + read(cur, c)*m; }
        else if (live) x = read(p, c);
        lp[c] += aL*(x - lp[c]); hp[c] += aH*(x - hp[c]);
        float lo = lp[c], hi = x - hp[c], md = x - lo - hi;
        float y = lo*g[1] + md*g[2] + hi*g[3];
        float v3 = y - ic2[c], v1 = a1*ic1[c] + a2*v3, v2 = ic2[c] + a2*ic1[c] + a3*v3;
        ic1[c] = 2*v1 - ic1[c]; ic2[c] = 2*v2 - ic2[c];
        if (f < -0.02f) y = v2; else if (f > 0.02f) y = y - k*v1 - v2;
        float e = delay[((w + ring - d) % ring)*2 + c], dry = fx.run(y*g[0]*hush, c, amt);
        delay[w*2+c] = dry*wet + e*0.5f;
        out[i*2+c] += dry + e;
      }
      w = (w + 1) % ring; fx.tick();
      if (kl) { cur += base; prev += base; gk = (gk + 1) % 2048; }
      if (live) p = std::max(0.0, p + step);
    }
    pos = p;
  }
};

struct Engine {
  Deck deck[2]; std::atomic<float> xfade{0.5f}; float limit = 1; std::atomic<float> master{1}; Pads pads;
  // Copy the active loop, or one beat from here, into a pad (10 s at most).
  bool grab(int i, int d) {
    Deck& k = deck[d]; std::lock_guard<std::mutex> l(k.writeLock);
    const Track& t = k.track; double a = k.loopA, b = k.loopB;
    if (a < 0) { a = k.pos; b = a + (k.beatLen() > 0 ? k.beatLen() : t.sr*0.5); }
    const size_t from = (size_t)std::max(0.0, a), to = std::min({(size_t)b, t.frames(), from + (size_t)t.sr*10});
    if (to <= from + 200) return false;
    pads.set(i, std::vector<int16_t>(t.pcm.begin() + from*2, t.pcm.begin() + to*2), t.sr, 0); return true; }
  // SYNC stays on: follows the other deck's tempo, lines up bars on start, then holds the beat.
  void applySync(int i) {
    Deck &me = deck[i], &m = deck[1-i];
    std::unique_lock<std::mutex> a(me.lock, std::try_to_lock), b(m.lock, std::try_to_lock);
    if (!a || !b || me.track.bpm <= 0 || m.track.bpm <= 0) return;
    double r = m.track.bpm * m.rate / me.track.bpm;
    while (r > 1.5) r /= 2; while (r < 0.67) r *= 2;
    me.rate = (float)r; me.glide = false;
    if (!me.playing) { me.aligned = false; return; }
    if (m.held || m.roll > 0) { if (me.aligned) me.free = true; return; }
    if (!m.playing || me.held || me.roll > 0 || me.seek >= 0 || std::fabs(me.bend) > 0.005f) return;
    if (m.pattern || m.spin || m.shift != 0 || me.pattern) { if (me.aligned) me.free = true; }
    if (!me.aligned) me.free = false;
    if (me.free) return;
    double n = me.aligned ? 1 : 4, len = n*me.beatLen();
    double x = (m.pos - m.track.down)/(n*m.beatLen()), y = (me.pos - me.track.down)/len;
    double d = (x - std::floor(x)) - (y - std::floor(y)); d -= std::round(d);
    if (me.aligned && me.track.pcm.size() == m.track.pcm.size() && me.track.bpm == m.track.bpm && std::fabs(me.pos - m.pos) < 2000) {
      me.pos = m.pos.load(); me.cur = m.cur; me.prev = m.prev; me.gk = m.gk; me.engaged = m.engaged; return; }
    if (!me.aligned || std::fabs(d*me.beatLen()) < 64) { // snap: no phasing between copies
      double np = me.pos + d*len; if (np < 0) np += len; me.pos = np; me.aligned = true; }
    else me.rate = (float)(r*(1 + std::clamp(d*0.5, -0.01, 0.01)));
  }
  void render(float* out, int frames, int sr) {
    for (int i = 0; i < 2; i++) if (deck[i].sync) applySync(i);
    std::fill(out, out + frames*2, 0.f);
    float x = xfade;
    deck[0].render(out, frames, sr, std::min(1.f, 2*(1 - x)));
    deck[1].render(out, frames, sr, std::min(1.f, 2*x));
    pads.render(out, frames, sr);
    const float boost = master;
    for (int i = 0; i < frames; i++) {
      out[i*2] *= boost; out[i*2+1] *= boost;
      float l = out[i*2], r = out[i*2+1], peak = std::max(std::fabs(l), std::fabs(r));
      float need = peak > 0.98f ? 0.98f/peak : 1.f;
      limit = need < limit ? need : limit + (need - limit)/(0.2f*sr);
      out[i*2] = l*limit; out[i*2+1] = r*limit; }
  }
};
