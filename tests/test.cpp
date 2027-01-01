#include <cstdio>
#include "../app/src/main/cpp/engine.h"
Track clicks(double bpm, double off) { Track t; t.pcm.assign(48000*120*2, 0);
  for (double b = off*48000; b < 48000*119; b += 60*48000/bpm)
    for (int k = 0; k < 1500; k++) { int16_t v = 20000*std::sin(k*0.13)*std::exp(-k/300.0);
      t.pcm[((size_t)b+k)*2] = t.pcm[((size_t)b+k)*2+1] = v; }
  analyse(t); return t; }
double tone(double hz, float lo) { Engine e; Track t; t.pcm.resize(48000*2*5); for (size_t i = 0; i < t.frames(); i++) t.pcm[i*2] = t.pcm[i*2+1] = 10000*std::sin(2*PI*hz*i/48000);
  e.deck[0].load(std::move(t)); e.deck[0].low = lo; e.deck[0].playing = true; e.xfade = 0; std::vector<float> o(960); double s = 0;
  for (int i = 0; i < 300; i++) { e.render(o.data(), 480, 48000); if (i > 100) for (float v : o) s += v*v; } return std::sqrt(s); }
double pitch(bool lock) { Engine e; Track t; t.pcm.resize(48000*2*10); for (size_t i = 0; i < t.frames(); i++) t.pcm[i*2] = t.pcm[i*2+1] = 10000*std::sin(2*PI*440*i/48000);
  Deck& d = e.deck[0]; d.load(std::move(t)); d.rate = 1.08f; d.keylock = lock; d.playing = true; e.xfade = 0; std::vector<float> o(960); float last = 0; int n = 0;
  for (int i = 0; i < 500; i++) { e.render(o.data(), 480, 48000); if (i >= 100) for (int j = 0; j < 480; j++) { if (last < 0 && o[j*2] >= 0) n++; last = o[j*2]; } }
  return n/4.0; }
int main() {
  Engine e; e.deck[0].load(clicks(124, 0.1)); e.deck[1].load(clicks(128, 0.33));
  printf("BPM A %.2f (124)  B %.2f (128)\n", e.deck[0].track.bpm, e.deck[1].track.bpm);
  std::vector<float> out(960);
  auto run = [&](int sec) { for (int i = 0; i < sec*100; i++) e.render(out.data(), 480, 48000); };
  e.deck[0].playing = true; run(5); e.deck[1].playing = true; e.deck[1].sync = true;
  for (int s : {1, 30, 30}) { run(s);
    // true phase from the generator's known click positions
    auto ph = [&](int i, double bpm, double off) { double x = (e.deck[i].pos - off*48000)/(60*48000/bpm); return x - std::floor(x); };
    double d = ph(1,128,0.33) - ph(0,124,0.1); d -= std::round(d);
    printf("after +%ds: beat offset %.1f ms\n", s, d*60000/124); }
  e.deck[0].loop(4); run(20);
  printf("loop holds: %s\n", e.deck[0].pos >= e.deck[0].loopA && e.deck[0].pos <= e.deck[0].loopB ? "yes" : "NO");
  printf("440 Hz at +8%%: plain %.1f Hz, key lock %.1f Hz\n", pitch(false), pitch(true));
  { Deck& d = e.deck[0]; d.loop(0); d.seek = 200000; run(1); d.playing = false; run(1); d.scratch = d.pos.load(); d.held = true; d.scratch = d.scratch - 48000; run(1);
    printf("scratch back 1 s landed %.3f s off\n", (d.pos - d.scratch)/48000); d.held = false; }
  { Deck& d = e.deck[0]; d.scratch = 0; d.seek = 100000; d.playing = true; e.xfade = 0; run(1);
    bool ok = true; for (int t = 1; t <= 6; t++) { d.fxType = t; for (int i = 0; i < 300; i++) { e.render(out.data(), 480, 48000); for (float v : out) if (!std::isfinite(v) || std::fabs(v) > 1) ok = false; } }
    d.fxType = 0; printf("6 effects stay in range: %s\n", ok ? "yes" : "NO");
    double a = d.pos; d.roll = 0.25f; run(2); d.roll = 0; run(1); printf("roll slip error: %.0f samples\n", d.pos - a - 3*48000.0);
    d.spin = true; run(3); printf("backspin stops deck: %s\n", d.playing ? "NO" : "yes"); }
  { Deck& d = e.deck[0]; d.loop(0); d.seek = 500000; run(1); d.held = true; d.scratch = 500000; std::vector<float> o(32);
    double lo = 9, hi = -9, t = 500000; for (int i = 0; i < 3000; i++) { if (i % 50 == 0) d.scratch = (t += 800); double a = d.pos; e.render(o.data(), 16, 48000); double v = (d.pos - a)/16; if (i > 1500) { lo = std::min(lo, v); hi = std::max(hi, v); } }
    printf("scratch speed at 1x stays %.2f to %.2f\n", lo, hi); d.held = false;
    d.seek = d.track.frames() - 100; d.playing = true; run(1); printf("end of track: pos %.0f, playing %d\n", d.pos.load(), (int)d.playing); }
  { Engine s; for (int i = 0; i < 2; i++) s.deck[i].load(clicks(126, 0.2)); std::vector<float> o(960); auto go = [&](int c) { while (c--) s.render(o.data(), 480, 48000); };
    s.deck[0].playing = true; go(337); s.deck[1].sync = true; s.deck[1].playing = true; go(500);
    double beat = s.deck[0].beatLen(), gap = std::remainder(s.deck[0].pos - s.deck[1].pos, beat);
    printf("same song synced: gap %.2f samples\n", gap);
    double a = s.deck[0].pos; s.deck[0].pattern = 1; go(100); s.deck[0].pattern = 0; go(100);
    printf("scratch pad slip error: %.0f samples\n", s.deck[0].pos - a - 96000.0); }
  for (double b : {90.0, 101.0, 140.0}) { // half-beat and 3-3-2 kicks, the pattern that fooled it
    Track t; t.pcm.assign(44100*2*150, 0); t.sr = 44100; double beat = 60*44100/b;
    auto hit = [&](double at, double amp) { for (int k = 0; k < 2500 && (size_t)at + k < t.frames(); k++) t.pcm[((size_t)at+k)*2] += (int16_t)(amp*std::sin(k*0.012)*std::exp(-k/600.0)); };
    for (int q = 0; q < 200; q++) { double s = q*beat; if (s > 44100*148) break; hit(s, 12000); hit(s + beat/2, 7000); if (q % 2 == 0) { hit(s + beat*0.75, 8000); hit(s + beat*1.5, 8000); } }
    analyse(t); printf("syncopated %.0f BPM read as %.2f\n", b, t.bpm); }
  { Engine s; for (int i = 0; i < 2; i++) s.deck[i].load(clicks(126, 0.2)); std::vector<float> o(960); auto go = [&](int c) { while (c--) s.render(o.data(), 480, 48000); };
    s.deck[0].playing = true; s.deck[1].playing = true; s.deck[1].sync = true; go(200);
    double a = s.deck[1].pos; s.deck[0].held = true; s.deck[0].scratch = 1000; go(100); s.deck[0].held = false; go(100);
    printf("other deck moved off course by %.0f samples during scratch\n", s.deck[1].pos - a - 96000.0); }
  { Engine s; Track t; t.sr = 48000; t.pcm.resize(48000*2*8); for (size_t i = 0; i < t.frames(); i++) { double v = 0; for (double f : {110.0, 277.0, 440.0, 659.0}) v += std::sin(2*PI*f*i/48000); t.pcm[i*2] = t.pcm[i*2+1] = 4000*v; }
    s.deck[0].load(std::move(t)); s.deck[0].rate = 1.06f; s.deck[0].playing = true; std::vector<float> o(9600), all; for (int i = 0; i < 50; i++) { s.render(o.data(), 4800, 48000); all.insert(all.end(), o.begin(), o.end()); }
    double lo = 9, hi = 0; for (size_t a = 48000; a + 9600 < all.size(); a += 9600) { double e = 0; for (size_t k = a; k < a + 9600; k++) e += all[k]*all[k]; e = std::sqrt(e/9600); lo = std::min(lo, e); hi = std::max(hi, e); }
    double peak = 0; for (float v : all) peak = std::max(peak, (double)std::fabs(v));
    printf("key lock level wobble %.2f dB, centre-fader peak %.2f (source %.2f)\n", 20*std::log10(hi/lo), peak, 16000/32768.0); }
  { Engine s; s.deck[0].load(clicks(120, 0)); bool ok = s.grab(0, 0); s.pads.copy(0, 1, 12); std::vector<float> o(960);
    auto len = [&](int i) { s.pads.pad[i].hit = true; int n = 0; do { s.render(o.data(), 480, 48000); n++; } while (s.pads.pad[i].pos >= 0 && n < 1000); return n*10; };
    printf("pad grab %d: %d ms, one octave up %d ms\n", ok, len(0), len(1)); }
  { Track t; t.sr = 48000; t.bpm = 120; t.pcm.assign(48000*2*100, 0); for (size_t i = 48000*4; i < t.frames(); i++) { double amp = i < 48000*76 ? 9000 : 2000; t.pcm[i*2] = (int16_t)(amp*std::sin(i*0.05)); }
    double in, outro; sections(t, in, outro); printf("sound starts %.0f s (4), winds down %.0f s (76)\n", in, outro); }
  printf("low kill at 60 Hz: %.1f dB\n", 20*std::log10(tone(60,0)/tone(60,1)));
}
