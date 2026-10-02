# Usage: python scripts/make-android-short-clips.py (needs numpy). Output: android/app/src/debug/assets/clips_short
# Short dictation clips cut from the bundled TTS clips, padded like a real
# tap-speak-tap recording (lead-in, short phrase, trailing pause), with a low
# room-noise floor. Fixed seed.
import os, wave
import numpy as np
src = os.path.join(os.path.dirname(__file__), "..", "android", "app", "src", "debug", "assets", "clips")
dst = os.path.join(os.path.dirname(__file__), "..", "android", "app", "src", "debug", "assets", "clips_short")
SR = 16000
def load(name):
    with wave.open(os.path.join(src, name + ".wav")) as w:
        return np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float32) / 32768
rng = np.random.default_rng(7)
def pink(n, dbfs):
    w = rng.standard_normal(n)
    f = np.fft.rfft(w); k = np.arange(len(f)); k[0] = 1
    p = np.fft.irfft(f / np.sqrt(k), n)
    p /= np.sqrt(np.mean(p ** 2))
    return p * 10 ** (dbfs / 20)
def save(name, x, text):
    x = np.clip(x, -1, 1)
    with wave.open(os.path.join(dst, name + ".wav"), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
        w.writeframes((x * 32767).astype(np.int16).tobytes())
    open(os.path.join(dst, name + ".txt"), "w", encoding="utf-8").write(text + "\n")
    print(name, "%.2f s" % (len(x) / SR))
def clip(srcname, t0, t1, lead, total, text, name, floor=-55):
    s = load(srcname)[int(t0 * SR):int(t1 * SR)]
    n = int(total * SR)
    x = np.zeros(n, np.float32)
    a = int(lead * SR)
    x[a:a + len(s)] = s[: n - a]
    x += pink(n, floor).astype(np.float32)
    save(name, x, text)
# user-like: 0.5-0.8 s of speech in about 2.2-2.4 s
clip("de", 0.17, 1.02, 0.40, 2.20, "Hallo Anna,", "de_hallo_2.2")
clip("de", 10.62, 11.40, 0.35, 2.35, "Danke dir!", "de_danke_2.35")
clip("en", 0.08, 0.70, 0.45, 2.20, "Hi Mark,", "en_himark_2.2")
clip("de_noisy", 10.62, 11.40, 0.35, 2.20, "Danke dir!", "de_noisy_danke_2.2", floor=-70)
# a longer phrase in 2.4-3 s
clip("de", 1.15, 3.42, 0.30, 2.90, "ich komme heute etwas später", "de_komme_2.9")
clip("en", 8.85, 10.45, 0.30, 2.45, "Let me know what works for you.", "en_letme_2.45")
# the first 2.2 s of the German clip, cut mid-phrase
clip("de", 0.0, 2.2, 0.0, 2.2, "Hallo Anna, ich komme", "de_head_2.2", floor=-70)
