#include <jni.h>
#include <oboe/Oboe.h>
#include <memory>
#include <cstdio>
#include <string>
#include "engine.h"
static Engine engine; static Track pending[3]; // deck A, deck B, background analysis
struct Out : oboe::AudioStreamDataCallback, oboe::AudioStreamErrorCallback {
  std::shared_ptr<oboe::AudioStream> s;
  bool start() {
    oboe::AudioStreamBuilder b;
    b.setPerformanceMode(oboe::PerformanceMode::LowLatency)->setSharingMode(oboe::SharingMode::Shared)
     ->setUsage(oboe::Usage::Media)->setContentType(oboe::ContentType::Music)
     ->setFormat(oboe::AudioFormat::Float)->setChannelCount(2)->setSampleRate(48000)
     ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::High)
     ->setDataCallback(this)->setErrorCallback(this);
    return b.openStream(s) == oboe::Result::OK && (s->setBufferSizeInFrames(s->getFramesPerBurst()*4), s->requestStart()) == oboe::Result::OK;
  }
  oboe::DataCallbackResult onAudioReady(oboe::AudioStream* st, void* data, int32_t n) override {
    engine.render(static_cast<float*>(data), n, st->getSampleRate()); return oboe::DataCallbackResult::Continue; }
  // Device unplugged or Bluetooth dropped: pause, then reopen on the new route.
  void onErrorAfterClose(oboe::AudioStream*, oboe::Result) override {
    start(); }
} out;
#define FN(r, name) extern "C" JNIEXPORT r JNICALL Java_com_nairahd_dj_Native_##name
FN(jboolean, start)(JNIEnv*, jobject) { return out.s ? true : out.start(); }
FN(void, begin)(JNIEnv*, jobject, jint d) { pending[d] = Track(); }
FN(void, append)(JNIEnv* env, jobject, jint d, jshortArray a, jint n) {
  auto& v = pending[d].pcm; size_t old = v.size(); v.resize(old + n); env->GetShortArrayRegion(a, 0, n, v.data() + old); }
FN(jdouble, finish)(JNIEnv*, jobject, jint d, jint sr) {
  Track& t = pending[d]; t.sr = sr; analyse(t); double bpm = t.bpm; engine.deck[d].load(std::move(t)); return bpm; }
FN(jdoubleArray, measure)(JNIEnv* env, jobject, jint slot, jint sr) {
  Track& t = pending[slot]; t.sr = sr; analyse(t);
  double v[3] = { t.bpm, t.first/sr, t.down/sr }; t = Track();
  jdoubleArray a = env->NewDoubleArray(3); env->SetDoubleArrayRegion(a, 0, 3, v); return a; }
// A known song is playable at once; audio is filled in as it decodes.
FN(jint, open)(JNIEnv*, jobject, jint d, jint sr, jint frames, jdouble bpm, jdouble first, jdouble down, jdouble start) {
  Track t; t.sr = sr; t.bpm = bpm; t.first = first*sr; t.down = down*sr; t.start = start*sr; t.pcm.assign((size_t)frames*2, 0);
  engine.deck[d].load(std::move(t)); return engine.deck[d].gen; }
FN(void, write)(JNIEnv* env, jobject, jint d, jint gen, jint offset, jshortArray a, jint n) {
  Deck& k = engine.deck[d]; std::lock_guard<std::mutex> l(k.writeLock);
  size_t at = (size_t)offset*2; if (gen != k.gen || at >= k.track.pcm.size()) return;
  env->GetShortArrayRegion(a, 0, (jsize)std::min((size_t)n, k.track.pcm.size() - at), k.track.pcm.data() + at); }
FN(void, setGrid)(JNIEnv*, jobject, jint d, jdouble bpm, jdouble first, jdouble down, jdouble start) {
  Deck& k = engine.deck[d]; std::lock_guard<std::mutex> l(k.lock); Track& t = k.track;
  t.bpm = bpm; t.first = first*t.sr; t.down = down*t.sr; t.start = start*t.sr; k.pos = t.start; }
FN(void, set)(JNIEnv*, jobject, jint d, jint p, jfloat v) {
  Deck& k = engine.deck[d];
  switch (p) { case 0: k.playing = v > 0; break; case 1: k.rate = v; k.sync = false; k.glide = false; break; case 2: k.vol = v; break;
    case 3: k.low = v; break; case 4: k.mid = v; break; case 5: k.high = v; break; case 6: k.filter = v; break;
    case 7: k.sync = v > 0; k.aligned = false; if (v > 0) engine.deck[1-d].sync = false; break;
    case 26: { std::lock_guard<std::mutex> l(k.lock); k.track.first += (double)v*k.track.sr; k.track.down += (double)v*k.track.sr; } break;
    case 29: engine.master = v; break;
    case 27: k.shift = k.shift + v; break; case 28: k.pattern = (int)v; break;
    case 23: k.sync = false; k.glide = true; break; case 24: k.sync = false; k.glide = false; k.rate = 1; break;
    case 25: { std::lock_guard<std::mutex> l(k.lock); if (k.beatLen() > 0) k.track.down = k.track.start = k.pos; } break; case 8: k.seek = v; break; case 9: engine.xfade = v; break; case 10: k.loop(v); break; case 11: k.echo = v; break;
    case 12: k.keylock = v > 0; break; case 13: k.bend = v; break;
    case 14: if (v > 0) k.scratch = k.pos.load(); k.held = v > 0; break;
    case 16: k.fxType = (int)v; break; case 17: k.fxAmt = v; break; case 18: k.roll = v; break;
    case 19: if (k.playing) k.spin = true; break; case 20: k.loopIn(); break; case 21: k.loopOut(); break;
    case 22: k.loopScale(v); break;
    case 15: k.scratch = std::max(0.0, k.scratch + (double)v*k.track.sr); break; } }
FN(jboolean, playing)(JNIEnv*, jobject, jint d) { return engine.deck[d].playing.load(); }
FN(jfloat, rate)(JNIEnv*, jobject, jint d) { return engine.deck[d].rate.load(); }
FN(jdouble, position)(JNIEnv*, jobject, jint d) { return engine.deck[d].pos.load(); }
// Waveform overview; call only while the deck is stopped.
FN(jfloatArray, peaks)(JNIEnv* env, jobject, jint d, jint n) {
  Deck& k = engine.deck[d]; std::vector<float> v(n, 0.f);
  { std::lock_guard<std::mutex> l(k.writeLock); size_t per = k.track.frames()/n;
    for (int i = 0; i < n; i++) for (size_t j = 0; j < per; j += 8)
      v[i] = std::max(v[i], std::abs(k.track.pcm[(i*per+j)*2])/32768.f); }
  jfloatArray a = env->NewFloatArray(n); env->SetFloatArrayRegion(a, 0, n, v.data()); return a; }
FN(jdouble, length)(JNIEnv*, jobject, jint d) { return (double)engine.deck[d].track.frames(); }
FN(jdouble, seconds)(JNIEnv*, jobject, jint d) { Deck& k = engine.deck[d]; return k.pos.load()/k.track.sr; }
FN(void, unload)(JNIEnv*, jobject, jint d) { engine.deck[d].load(Track()); }
FN(jdoubleArray, grid)(JNIEnv* env, jobject, jint d) { Track& t = engine.deck[d].track;
  double v[5] = { t.bpm, t.down/t.sr, (double)t.frames()/t.sr, t.first/t.sr, t.start/t.sr };
  jdoubleArray a = env->NewDoubleArray(5); env->SetDoubleArrayRegion(a, 0, 5, v); return a; }
FN(void, copy)(JNIEnv*, jobject, jint from, jint to) { Track t = engine.deck[from].track; engine.deck[to].load(std::move(t)); }
FN(jboolean, grabPad)(JNIEnv*, jobject, jint i, jint d) { return engine.grab(i, d); }
FN(void, hitPad)(JNIEnv*, jobject, jint i) { engine.pads.pad[i].hit = true; }
FN(void, tunePad)(JNIEnv*, jobject, jint i, jint semi) { engine.pads.pad[i].semi = semi; }
FN(void, copyPad)(JNIEnv*, jobject, jint from, jint to, jint semi) { engine.pads.copy(from, to, semi); }
FN(void, clearPad)(JNIEnv*, jobject, jint i) { engine.pads.set(i, {}, 48000, 0); }
FN(void, savePad)(JNIEnv* env, jobject, jint i, jstring p) { const char* c = env->GetStringUTFChars(p, nullptr); engine.pads.save(i, c); env->ReleaseStringUTFChars(p, c); }
FN(jint, restorePad)(JNIEnv* env, jobject, jint i, jstring p) { const char* c = env->GetStringUTFChars(p, nullptr); int r = engine.pads.restore(i, c); env->ReleaseStringUTFChars(p, c); return r; }
FN(jdoubleArray, loopRange)(JNIEnv* env, jobject, jint d) { Deck& k = engine.deck[d]; double v[2] = { k.loopA, k.loopB };
  jdoubleArray a = env->NewDoubleArray(2); env->SetDoubleArrayRegion(a, 0, 2, v); return a; }
FN(jdoubleArray, sections)(JNIEnv* env, jobject, jint d) { Deck& k = engine.deck[d]; double v[2];
  { std::lock_guard<std::mutex> l(k.writeLock); sections(k.track, v[0], v[1]); }
  jdoubleArray a = env->NewDoubleArray(2); env->SetDoubleArrayRegion(a, 0, 2, v); return a; }
