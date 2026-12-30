# NairaHD DJ 0.1.0 (core build)

## Architecture
MediaExtractor/MediaCodec decode -> 16-bit PCM in native memory -> C++ engine
(varispeed, 3-band EQ, filter, crossfader, soft clip) -> Oboe low-latency output.
The audio callback never allocates, reads disk or blocks (try_lock only).

## Build the APK online (no Android Studio)
1. Create a GitHub repository and upload the unzipped contents, including .github.
2. Open the Actions tab, run "Build APK", then download the NairaHD-DJ-debug artifact.

## Build on a computer
1. Open this folder in Android Studio (install SDK 34, NDK and CMake when asked).
2. Run on a phone, or Build > Build APK(s). Gradle wrapper is not included;
   Android Studio or `gradle wrapper` creates it. Internet is needed to build.
3. Release: Build > Generate Signed App Bundle / APK, using your own key.

Engine test on a computer: g++ -O2 -std=c++17 tests/test.cpp -o t && ./t

## Status
Tested on desktop: BPM detection and sync on synthetic click tracks, low EQ.
Not yet compiled or tested on Android: JNI, Oboe, decoding, UI.
Added: beat loops, 4 hot cues (hold to clear, not saved), echo, waveform overview.
Added in 0.2.0: key lock, jog wheels (scratch and bend), 8 hot cues.
Added in 0.3.0: delay, reverb, flanger, chorus, phaser, filter sweep, beat roll,
backspin, manual loop in/out, halve/double.
Added in 0.4.0: music library (search, favourites, recent, one playlist), pause on
calls and unplug, visual delay setting.
Added in 0.5.0: Perform, Cues/Loops, FX and Mixer tabs; elapsed and remaining time.
Missing: scrolling waveforms, library/playlists,
latency calibration, headphone cue, background playback, splash.

## Limits
BPM range 85-175, constant tempo only; beats are aligned, not downbeats.
Bluetooth delay cannot be removed in software. A later delay setting can only
shift visuals to match what you hear. Ordinary Bluetooth gives no separate cue output.

## Windows version (desktop/)
Run the "Build Windows" GitHub action, or: cmake -S desktop -B out && cmake --build out --config Release
Drop songs on a deck, or pick one and press LOAD A / LOAD B. Shift-click a hot cue to clear it.
JUCE has its own licence; check it before distributing.
