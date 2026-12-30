#include <juce_audio_devices/juce_audio_devices.h>
#include <juce_audio_formats/juce_audio_formats.h>
#include <juce_gui_basics/juce_gui_basics.h>
#include "../app/src/main/cpp/engine.h"
namespace j = juce;

struct DeckView : j::Component, j::FileDragAndDropTarget, j::Timer {
    Engine& engine; const int n; Deck& d; const j::Colour accent;
    j::Label title, info; j::TextButton play{"PLAY"}, cue{"CUE"}, sync{"SYNC"}, lock{"KEY LOCK"}, set1{"SET 1"};
    j::TextButton loops[4], hots[4], exitLoop{"EXIT"};
    j::Slider pitch, knobs[7]; j::Label names[7]; j::ComboBox fx;
    std::vector<float> peaks; double cuePoint = 0, hot[4] = {-1, -1, -1, -1}, lastAngle = 0;
    j::Rectangle<int> wave, jog; bool scratching = false; std::atomic<int> latest{0};
    j::ThreadPool pool{1};

    void add(j::Button& b, std::function<void()> f) { addAndMakeVisible(b); b.onClick = f; b.setWantsKeyboardFocus(false);
        b.setColour(j::TextButton::buttonOnColourId, accent.darker()); }
    DeckView(Engine& e, int index) : engine(e), n(index), d(e.deck[index]),
        accent(index == 0 ? j::Colour(0xff00c8ff) : j::Colour(0xffff9600)) {
        title.setText("Drop a song here", j::dontSendNotification); title.setColour(j::Label::textColourId, accent);
        addAndMakeVisible(title); addAndMakeVisible(info);
        add(play, [this] { togglePlay(); }); add(cue, [this] { pressCue(); }); add(sync, [this] { toggleSync(); });
        add(lock, [this] { d.keylock = !d.keylock; lock.setToggleState(d.keylock, j::dontSendNotification); });
        lock.setToggleState(true, j::dontSendNotification);
        add(set1, [this] { const std::lock_guard<std::mutex> l(d.lock); d.track.down = d.pos.load(); });
        add(exitLoop, [this] { d.loop(0); });
        for (int i = 0; i < 4; i++) {
            const int beats = 1 << (i == 0 ? 0 : i + 1); // 1, 4, 8, 16
            loops[i].setButtonText("L" + j::String(beats)); add(loops[i], [this, beats] { d.loop(beats); });
            hots[i].setButtonText("CUE " + j::String(i + 1));
            add(hots[i], [this, i] { if (j::ModifierKeys::currentModifiers.isShiftDown()) hot[i] = -1;
                else if (hot[i] < 0) hot[i] = d.pos; else d.seek = hot[i]; });
        }
        addAndMakeVisible(pitch); pitch.setSliderStyle(j::Slider::LinearVertical); pitch.setRange(-8, 8, 0.05);
        pitch.setTextBoxStyle(j::Slider::TextBoxBelow, true, 52, 18); pitch.setDoubleClickReturnValue(true, 0);
        pitch.onValueChange = [this] { d.sync = false; d.rate = 1 + (float)pitch.getValue() / 100; };
        const char* labels[7] = {"HI", "MID", "LOW", "FILTER", "VOLUME", "ECHO", "FX AMT"};
        for (int i = 0; i < 7; i++) {
            auto& k = knobs[i]; addAndMakeVisible(k); addAndMakeVisible(names[i]);
            names[i].setText(labels[i], j::dontSendNotification); names[i].setJustificationType(j::Justification::centred);
            k.setSliderStyle(j::Slider::RotaryHorizontalVerticalDrag); k.setTextBoxStyle(j::Slider::NoTextBox, true, 0, 0);
            const double start = i < 3 ? 1.0 : i == 4 ? 1.0 : i == 6 ? 0.5 : 0.0;
            k.setRange(i == 3 ? -1.0 : 0.0, i < 3 ? 2.0 : 1.0); k.setValue(start, j::dontSendNotification);
            k.setDoubleClickReturnValue(true, start);
            k.onValueChange = [this, i] { const float v = (float)knobs[i].getValue();
                std::atomic<float>* target[7] = {&d.high, &d.mid, &d.low, &d.filter, &d.vol, &d.echo, &d.fxAmt};
                *target[i] = i == 5 ? v * 0.8f : v; };
        }
        addAndMakeVisible(fx);
        int id = 1; for (auto* s : {"FX OFF", "DELAY", "REVERB", "FLANGER", "CHORUS", "PHASER", "SWEEP"}) fx.addItem(s, id++);
        fx.setSelectedId(1); fx.onChange = [this] { d.fxType = fx.getSelectedId() - 1; };
        startTimerHz(60);
    }
    void togglePlay() { d.playing = !d.playing; }
    void pressCue() { if (d.playing) { d.playing = false; d.seek = cuePoint; } else cuePoint = d.pos; }
    void toggleSync() { const bool on = !d.sync; d.aligned = false; d.sync = on; if (on) engine.deck[1 - n].sync = false; }
    void load(const j::File& file) {
        if (d.playing) { info.setText("Stop the deck first", j::dontSendNotification); return; }
        const int token = ++latest;
        d.load(Track()); peaks.clear(); cuePoint = 0; for (auto& h : hot) h = -1;
        title.setText(file.getFileNameWithoutExtension(), j::dontSendNotification);
        info.setText("Loading...", j::dontSendNotification);
        j::Component::SafePointer<DeckView> safe(this);
        pool.addJob([this, safe, file, token] {
            j::AudioFormatManager formats; formats.registerBasicFormats();
            std::unique_ptr<j::AudioFormatReader> reader(formats.createReaderFor(file));
            auto track = std::make_shared<Track>(); auto detail = std::make_shared<std::vector<float>>();
            if (reader && reader->lengthInSamples > 0 && reader->lengthInSamples < reader->sampleRate * 900) {
                const int len = (int)reader->lengthInSamples;
                j::AudioBuffer<float> b(2, len); reader->read(&b, 0, len, 0, true, true);
                track->sr = (int)reader->sampleRate; track->pcm.resize((size_t)len * 2);
                for (int i = 0; i < len; i++) for (int c = 0; c < 2; c++)
                    track->pcm[(size_t)i * 2 + c] = (int16_t)(j::jlimit(-1.0f, 1.0f, b.getSample(c, i)) * 32767);
                analyse(*track);
                const int per = track->sr / 100;
                detail->resize((size_t)(len / per));
                for (size_t i = 0; i < detail->size(); i++) (*detail)[i] = b.getMagnitude((int)i * per, per);
            }
            j::MessageManager::callAsync([safe, track, detail, token] {
                if (safe == nullptr || token != safe->latest) return;
                if (track->pcm.empty()) { safe->info.setText("Cannot open file", j::dontSendNotification); return; }
                safe->peaks = *detail; safe->d.load(std::move(*track));
            });
        });
    }
    bool isInterestedInFileDrag(const j::StringArray&) override { return true; }
    void filesDropped(const j::StringArray& f, int, int) override { load(j::File(f[0])); }
    void timerCallback() override {
        const float r = d.rate; pitch.setValue((r - 1) * 100, j::dontSendNotification);
        if (!peaks.empty()) info.setText(j::String(d.track.bpm * r, 1) + " BPM   " + j::String(d.pos / d.track.sr, 0) + " s", j::dontSendNotification);
        play.setButtonText(d.playing ? "PAUSE" : "PLAY"); sync.setToggleState(d.sync, j::dontSendNotification);
        repaint();
    }
    void resized() override {
        auto a = getLocalBounds().reduced(6);
        auto head = a.removeFromTop(24); info.setBounds(head.removeFromRight(170)); title.setBounds(head);
        wave = a.removeFromTop(70); a.removeFromTop(6);
        auto row = [&a](std::initializer_list<j::Component*> items) { auto line = a.removeFromBottom(30);
            const int w = line.getWidth() / (int)items.size(); for (auto* c : items) c->setBounds(line.removeFromLeft(w).reduced(2)); };
        row({&loops[0], &loops[1], &loops[2], &loops[3], &exitLoop});
        row({&hots[0], &hots[1], &hots[2], &hots[3], &fx});
        row({&cue, &play, &sync, &lock, &set1});
        auto k = a.removeFromBottom(70); const int w = k.getWidth() / 7;
        for (int i = 0; i < 7; i++) { auto cell = k.removeFromLeft(w); names[i].setBounds(cell.removeFromBottom(18)); knobs[i].setBounds(cell); }
        pitch.setBounds(n == 0 ? a.removeFromLeft(56) : a.removeFromRight(56));
        jog = a.withSizeKeepingCentre(juce::jmin(a.getWidth(), a.getHeight()), juce::jmin(a.getWidth(), a.getHeight()));
    }
    void paint(j::Graphics& g) override {
        g.setColour(j::Colour(0xff17171b)); g.fillRect(wave);
        const double t = d.pos / juce::jmax(1, d.track.sr), span = 6.0 * d.rate, scale = wave.getWidth() / span;
        auto x = [&](double s) { return (float)(wave.getCentreX() + (s - t) * scale); };
        if (!peaks.empty()) {
            g.saveState(); g.reduceClipRegion(wave); g.setColour(accent);
            const float mid = (float)wave.getCentreY(), half = wave.getHeight() / 2.0f;
            for (int i = juce::jmax(0, (int)((t - span / 2) * 100)); i < juce::jmin((int)peaks.size(), (int)((t + span / 2) * 100)); i++)
                g.fillRect(x(i / 100.0), mid - peaks[(size_t)i] * half, (float)scale / 100 + 1, peaks[(size_t)i] * half * 2);
            if (d.track.bpm > 0) { const double beat = 60 / d.track.bpm, first = d.track.down / d.track.sr;
                for (int k = (int)std::ceil((t - span / 2 - first) / beat); first + k * beat < t + span / 2; k++) {
                    g.setColour(j::Colours::white.withAlpha(k % 4 == 0 ? 1.0f : 0.4f));
                    g.fillRect(x(first + k * beat), (float)wave.getY(), k % 4 == 0 ? 3.0f : 1.0f, (float)wave.getHeight()); } }
            g.restoreState();
        }
        g.setColour(j::Colours::red); g.fillRect(wave.getCentreX() - 1, wave.getY(), 2, wave.getHeight());
        const auto r = jog.toFloat().reduced(4); const auto c = r.getCentre(); const float rad = r.getWidth() / 2;
        g.setColour(j::Colour(0xff35353c)); g.fillEllipse(r);
        g.setColour(j::Colour(0xff111114)); g.fillEllipse(r.reduced(rad * 0.16f));
        g.setColour(accent); g.drawEllipse(r.reduced(rad * 0.16f), scratching ? 6.0f : 2.0f);
        const float angle = (float)(t / 1.8 * j::MathConstants<double>::twoPi);
        g.setColour(j::Colours::white); g.drawLine({c.getPointOnCircumference(rad * 0.3f, angle), c.getPointOnCircumference(rad * 0.8f, angle)}, 4.0f);
    }
    double angleOf(const j::MouseEvent& e) const { return std::atan2(e.y - jog.getCentreY(), e.x - jog.getCentreX()); }
    void mouseDown(const j::MouseEvent& e) override {
        lastAngle = angleOf(e);
        scratching = e.position.getDistanceFrom(jog.getCentre().toFloat()) < jog.getWidth() * 0.42f;
        if (scratching) { d.scratch = d.pos.load(); d.held = true; }
    }
    void mouseDrag(const j::MouseEvent& e) override {
        const double now = angleOf(e); double turn = std::remainder(now - lastAngle, j::MathConstants<double>::twoPi); lastAngle = now;
        if (scratching) d.scratch = juce::jmax(0.0, d.scratch + turn / j::MathConstants<double>::twoPi * 1.8 * d.track.sr);
        else if (jog.contains(e.getMouseDownPosition())) d.bend = (float)juce::jlimit(-0.1, 0.1, turn);
    }
    void mouseUp(const j::MouseEvent&) override { d.held = false; scratching = false; }
};

struct Main : j::Component, j::AudioIODeviceCallback, j::FileBrowserListener {
    Engine engine; DeckView a{engine, 0}, b{engine, 1}; j::Slider xfade; j::TextButton toA{"LOAD A"}, toB{"LOAD B"};
    j::WildcardFileFilter filter{"*.mp3;*.wav;*.flac;*.ogg;*.m4a;*.aac;*.aiff;*.wma", "*", "Audio"};
    j::FileBrowserComponent browser{j::FileBrowserComponent::openMode | j::FileBrowserComponent::canSelectFiles,
        j::File::getSpecialLocation(j::File::userMusicDirectory), &filter, nullptr};
    j::AudioDeviceManager device; std::vector<float> mix = std::vector<float>(65536); double rate = 48000;
    Main() {
        for (auto* c : std::initializer_list<j::Component*>{&a, &b, &xfade, &toA, &toB, &browser}) addAndMakeVisible(c);
        xfade.setSliderStyle(j::Slider::LinearHorizontal); xfade.setTextBoxStyle(j::Slider::NoTextBox, true, 0, 0);
        xfade.setRange(0, 1); xfade.setValue(0.5); xfade.onValueChange = [this] { engine.xfade = (float)xfade.getValue(); };
        toA.onClick = [this] { a.load(browser.getSelectedFile(0)); }; toB.onClick = [this] { b.load(browser.getSelectedFile(0)); };
        browser.addListener(this); setSize(1280, 800);
        device.initialiseWithDefaultDevices(0, 2); device.addAudioCallback(this);
    }
    ~Main() override { device.removeAudioCallback(this); }
    void resized() override {
        auto r = getLocalBounds(); auto top = r.removeFromTop(r.getHeight() * 65 / 100);
        a.setBounds(top.removeFromLeft(top.getWidth() / 2)); b.setBounds(top);
        auto mid = r.removeFromTop(34); toA.setBounds(mid.removeFromLeft(100).reduced(3)); toB.setBounds(mid.removeFromRight(100).reduced(3));
        xfade.setBounds(mid.withSizeKeepingCentre(320, 30)); browser.setBounds(r.reduced(6));
    }
    void audioDeviceAboutToStart(j::AudioIODevice* dev) override { rate = dev->getCurrentSampleRate(); }
    void audioDeviceStopped() override {}
    void audioDeviceIOCallbackWithContext(const float* const*, int, float* const* out, int channels, int frames,
                                          const j::AudioIODeviceCallbackContext&) override {
        const int count = juce::jmin(frames, (int)mix.size() / 2);
        engine.render(mix.data(), count, (int)rate);
        for (int c = 0; c < channels; c++) if (out[c]) for (int i = 0; i < frames; i++) out[c][i] = c < 2 && i < count ? mix[(size_t)i * 2 + c] : 0.0f;
    }
    void selectionChanged() override {}
    void fileClicked(const j::File&, const j::MouseEvent&) override {}
    void fileDoubleClicked(const j::File& f) override { (a.d.playing ? b : a).load(f); }
    void browserRootChanged(const j::File&) override {}
};

struct Window : j::DocumentWindow {
    Window() : DocumentWindow("NairaHD DJ", j::Colour(0xff0b0b0d), allButtons) {
        setUsingNativeTitleBar(true); setContentOwned(new Main(), true); setResizable(true, true);
        setResizeLimits(1100, 720, 4000, 3000); centreWithSize(getWidth(), getHeight()); setVisible(true); }
    void closeButtonPressed() override { j::JUCEApplication::getInstance()->systemRequestedQuit(); }
};
struct App : j::JUCEApplication {
    std::unique_ptr<Window> window;
    const j::String getApplicationName() override { return "NairaHD DJ"; }
    const j::String getApplicationVersion() override { return "0.1.0"; }
    void initialise(const j::String&) override { window = std::make_unique<Window>(); }
    void shutdown() override { window = nullptr; }
};
START_JUCE_APPLICATION(App)
