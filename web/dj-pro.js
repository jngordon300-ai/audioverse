// ---------------- DJ Pro (browser edition v0.14) ----------------
// Web Audio engine: each deck plays its decoded track through its own audio-thread player
// (AudioWorklet; ScriptProcessor fallback) so the record can run forwards, backwards or be held
// under the hand. Then GAIN → LOW/MID/HIGH → FILTER → ECHO → channel fader → master limiter.
// Live stations stay on a plain <audio> element (most stations don't allow Web Audio access).
const DECK_COL = ["#4FA3FF", "#FF5C7A"];
const CUE_COL = ["#FF4D4D", "#FF9F1C", "#FFE14D", "#5BE37D", "#34D2E0", "#4F7BFF", "#B36BFF", "#FF6BD6"];
const MAX_DECODE_S = 12 * 60;

/** Pure maths, mirrors the Android app's DjMath / ScratchMath / BeatDetector (tested in node). */
const DJM = {
  TEMPO_RANGE: .08, SYNC_RANGE: .16, EQ_MIN: -26, EQ_MAX: 6, MS_PER_TURN: 1800,
  gains(x, c){ x = Math.min(1, Math.max(0, x)); if (c === "linear") return [1 - x, x]; if (c === "cut") return [x < .95 ? 1 : 0, x > .05 ? 1 : 0]; return [Math.cos(x * Math.PI / 2), Math.sin(x * Math.PI / 2)]; },
  ceiling: c => c === "cut" ? .5 : c === "power" ? .7 : .9,
  eqDb: n => n >= 0 ? n * 6 : n * 26,
  syncTempo(own, target){
    if (!(own > 0 && target > 0)) return null;
    const best = [target, target * 2, target / 2].map(t => t / own).sort((a, b) => Math.abs(a - 1) - Math.abs(b - 1))[0];
    return Math.abs(best - 1) <= this.SYNC_RANGE + 1e-6 ? best : null;
  },
  /** ms to move deck B so its beats sit on deck A's (shortest way). */
  phaseMs(posA, a, posB, b){
    const ba = 60000 / a.bpm, bb = 60000 / b.bpm; if (!(ba > 0 && bb > 0)) return 0;
    const fa = (((posA - a.first) / ba) % 1 + 1) % 1, fb = (((posB - b.first) / bb) % 1 + 1) % 1;
    let d = fa - fb; if (d > .5) d -= 1; if (d < -.5) d += 1; return d * bb;
  },
  beat(env, fps, minBpm = 78, maxBpm = 160){
    if (env.length < fps * 8) return null;
    let mean = 0; for (let i = 0; i < env.length; i++) mean += env[i]; mean /= env.length;
    const e = new Float32Array(env.length); for (let i = 0; i < e.length; i++) e[i] = Math.max(0, env[i] - mean);
    const minLag = Math.max(2, Math.floor(fps * 60 / 180)), maxLag = Math.floor(fps * 60 / 70) + 1;
    if (maxLag >= e.length / 2) return null;
    const ac = new Float32Array(maxLag + 2);
    for (let lag = minLag; lag <= maxLag + 1; lag++) { let s = 0; const n = e.length - lag; for (let i = 0; i < n; i++) s += e[i] * e[i + lag]; ac[lag] = s / n; }
    let best = -1, bs = 0;
    for (let lag = minLag; lag <= maxLag; lag++) { const sc = ac[lag] + .5 * (lag * 2 <= maxLag + 1 ? ac[lag * 2] : 0); if (sc > bs) { bs = sc; best = lag; } }
    if (best <= 0 || bs <= 0) return null;
    const y0 = ac[best - 1], y1 = ac[best], y2 = ac[best + 1], den = y0 - 2 * y1 + y2;
    const sh = den ? Math.max(-.5, Math.min(.5, .5 * (y0 - y2) / den)) : 0;
    let bpm = 60 * fps / (best + sh); while (bpm < minBpm) bpm *= 2; while (bpm >= maxBpm) bpm /= 2;
    // Fine-tune tempo and phase together: the grid that lands on the most onset energy per beat
    // (stops a ±0.3 BPM error from drifting the grid over a whole track).
    // Also try the related tempos a strong offbeat can fool the first pass into (3/2, 4/3 …).
    const fold = x => { while (x < minBpm) x *= 2; while (x >= maxBpm) x /= 2; return x; };
    const cands = [...new Set([1, 2 / 3, 3 / 2, 3 / 4, 4 / 3].map(f => Math.round(fold(bpm * f) * 50) / 50))];
    let bo = 0, bmean = -1, bb = bpm, steps = 1;
    for (const base of cands) for (let c = base - .6; c <= base + .6001; c += .02) {
      const period = 60 * fps / c, st = Math.max(1, Math.floor(period));
      for (let off = 0; off < st; off++) { let s = 0, k = 0; for (let t = off; t < e.length - .5; t += period) { s += e[Math.round(t)]; k++; } const m = s / Math.max(1, k); if (m > bmean) { bmean = m; bo = off; bb = c; steps = st; } }
    }
    let tot = 0; for (let i = 0; i < e.length; i++) tot += e[i];
    const conf = Math.max(0, Math.min(1, (bmean / (Math.max(tot, 1e-9) / e.length) - 1) / Math.max(1, steps - 1) * 4));
    return { bpm: Math.round(bb * 100) / 100, first: bo * 1000 / fps, conf };
  },
  /** Waveform (100 points/s): peaks, bass share (colour), and the BPM grid. */
  analyze(L, R, sr){
    const fs = Math.max(1, Math.round(sr / 100)), frames = Math.floor(L.length / fs);
    const peaks = new Float32Array(frames), bass = new Float32Array(frames), onset = new Float32Array(frames);
    const k = Math.exp(-2 * Math.PI * 150 / sr); let lp = 0, lastLow = 0, maxP = 1e-3;
    for (let f = 0; f < frames; f++) {
      let pk = 0, all = 0, low = 0; const o = f * fs;
      for (let i = o; i < o + fs; i++) { const m = (L[i] + R[i]) * .5; lp = lp * k + m * (1 - k); const a = m < 0 ? -m : m; if (a > pk) pk = a; all += m * m; low += lp * lp; }
      peaks[f] = pk; if (pk > maxP) maxP = pk; bass[f] = all > 1e-9 ? Math.min(1, low / all) : 0; onset[f] = Math.max(0, low - lastLow); lastLow = low;
    }
    for (let f = 0; f < frames; f++) peaks[f] /= maxP;
    return { peaks, bass, beat: this.beat(onset, 100) };
  }
};

/** Runs on the audio thread: the needle. Rate follows tempo, or the hand while the record is held. */
class DeckCore {
  constructor(){ this.L = null; this.R = null; this.len = 0; this.pos = 0; this.playing = false; this.tempo = 1; this.rate = 0; this.held = false; this.target = 0; this.loop = null; this.ended = false; }
  msg(m){
    const clamp = v => Math.max(0, Math.min(this.len - 2, v));
    switch (m.t) {
      case "load": this.L = m.L; this.R = m.R || m.L; this.len = m.L.length; this.pos = 0; this.playing = false; this.rate = 0; this.held = false; this.loop = null; break;
      case "play": this.playing = m.v; if (m.v && this.pos >= this.len - 3) this.pos = 0; break;
      case "tempo": this.tempo = m.v; break;
      case "seek": this.pos = clamp(m.v); this.target = this.pos; break;
      case "nudge": this.pos = clamp(this.pos + m.v); this.target = this.pos; break;
      case "grab": this.held = m.v; this.target = this.pos; break;
      case "move": this.target = clamp(this.target + m.v); break;
      case "loop": this.loop = m.v; break;
    }
  }
  process(oL, oR, n){
    const L = this.L, R = this.R;
    if (!L || this.len < 3) { oL.fill(0); oR.fill(0); return; }
    let r = this.rate;
    if (this.held) { const want = Math.max(-8, Math.min(8, (this.target - this.pos) / (n * 2))); r += (want - r) * .35; }
    else { const want = this.playing ? this.tempo : 0; r += (want - r) * .5; if (Math.abs(r - want) < 1e-4) r = want; }
    this.rate = r;
    let p = this.pos; const lp = this.loop, max = this.len - 2;
    for (let i = 0; i < n; i++) {
      p += r;
      if (lp && !this.held && r > 0 && p >= lp.b) p -= (lp.b - lp.a);
      if (p < 0) p = 0; else if (p > max) { p = max; if (!this.held && this.playing) { this.playing = false; this.ended = true; } }
      const j = p | 0, f = p - j; oL[i] = L[j] + (L[j + 1] - L[j]) * f; oR[i] = R[j] + (R[j + 1] - R[j]) * f;
    }
    this.pos = p;
  }
}
const WORKLET_SRC = `${DeckCore.toString()}
class AvDeck extends AudioWorkletProcessor {
  constructor(){ super(); this.c = new DeckCore(); this.n = 0; this.port.onmessage = e => this.c.msg(e.data); }
  process(i, o){ const out = o[0]; const L = out[0], R = out[1] || out[0]; this.c.process(L, R, L.length);
    if (++this.n % 6 === 0 || this.c.ended) { this.port.postMessage({ pos: this.c.pos, playing: this.c.playing, ended: this.c.ended }); this.c.ended = false; }
    return true; }
}
registerProcessor("av-deck", AvDeck);`;

/** Sampler pads, synthesised here (same recipes as the app; royalty-free). */
const PADS = ["Kick", "Snare", "Clap", "Hi-Hat", "Open Hat", "Air Horn", "Siren", "Laser"];
function padPcm(name, sr){
  let seed = 1; const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
  const gen = (sec, f) => { const n = Math.floor(sec * sr), a = new Float32Array(n); for (let i = 0; i < n; i++) a[i] = Math.max(-1, Math.min(1, f(i / sr))) * .85; return a; };
  let ph = 0, last = 0;
  switch (name) {
    case "Kick": return gen(.45, t => { ph += 2 * Math.PI * (45 + 110 * Math.exp(-t * 28)) / sr; return Math.sin(ph) * Math.exp(-t * 7.5); });
    case "Snare": seed = 7; return gen(.28, t => .55 * (rnd() * 2 - 1) * Math.exp(-t * 18) + .45 * Math.sin(2 * Math.PI * 190 * t) * Math.exp(-t * 25));
    case "Clap": seed = 11; return gen(.3, t => (rnd() * 2 - 1) * (.5 * [0, .011, .023].reduce((s, o) => s + (t >= o ? Math.exp(-(t - o) * 60) : 0), 0) + .5 * Math.exp(-t * 14)));
    case "Hi-Hat": case "Open Hat": { const d = name === "Hi-Hat" ? .06 : .35; seed = 13; return gen(d + .05, t => { const w = rnd() * 2 - 1, hp = w - last; last = w; return .6 * hp * Math.exp(-t * (4 / d)); }); }
    case "Air Horn": return gen(1.1, t => { const env = Math.min(1, t * 30) * (t > .95 ? (1.1 - t) / .15 : 1), st = ((t * 8) | 0) % 2 === 0 || t > .5 ? 1 : .35;
      return env * st * [466, 470, 587, 699].reduce((s, f) => s + 2 * ((t * f) % 1) - 1, 0) / 4; });
    case "Siren": return gen(1.6, t => { ph += 2 * Math.PI * (750 + 350 * Math.sin(2 * Math.PI * 1.6 * t)) / sr; return Math.sin(ph) * Math.min(1, t * 20) * Math.min(1, (1.6 - t) * 10); });
    case "Laser": return gen(.35, t => { ph += 2 * Math.PI * (2400 * Math.exp(-t * 9) + 120) / sr; return (Math.sin(ph) >= 0 ? .7 : -.7) * Math.exp(-t * 6); });
  }
  return new Float32Array(1);
}

const fmtT = v => { v = Math.max(0, +v || 0); const m = Math.floor(v / 60), r = v - m * 60; return `${m}:${r < 10 ? "0" : ""}${r.toFixed(1)}`; };
const parseT = t => { t = String(t || "").trim(); if (!t) return null; const m = t.match(/^(?:(\d{1,3}):)?(\d{1,4}(?:\.\d+)?)$/); if (!m) return NaN; return (+(m[1] || 0)) * 60 + +m[2]; };
const DJ = {
  ctx: null, master: null, ready: null, worklet: false, pads: null, padGain: null,
  decks: [0, 1].map(n => ({
    n, item: null, live: false, el: null, url: null, sr: 44100, len: 0, pos: 0, playing: false, analyzing: false, err: "",
    wf: null, bpm: 0, first: 0, tempo: 1, trim: 1, k: { gain: 0, high: 0, mid: 0, low: 0, filt: 0 }, echo: false,
    cues: Array(8).fill(null), loop: null, loopBeats: 4, vinyl: true, held: false, bendBase: null, level: 0, token: 0
  })),

  /** Builds the audio graph on the first click (browsers need a gesture to start audio). */
  init(){
    if (this.ready) return this.ready;
    this.ready = (async () => {
      const ctx = this.ctx = new (window.AudioContext || window.webkitAudioContext)({ latencyHint: "interactive" });
      const lim = ctx.createDynamicsCompressor(); // master limiter: two decks + sampler can't clip
      lim.threshold.value = -1.5; lim.knee.value = 0; lim.ratio.value = 20; lim.attack.value = .002; lim.release.value = .12;
      this.master = ctx.createGain(); this.master.connect(lim); lim.connect(ctx.destination); this.limiter = lim;
      this.padGain = ctx.createGain(); this.padGain.gain.value = S.dj.padVol; this.padGain.connect(this.master);
      try {
        const url = URL.createObjectURL(new Blob([WORKLET_SRC], { type: "text/javascript" }));
        await ctx.audioWorklet.addModule(url); URL.revokeObjectURL(url); this.worklet = true;
      } catch (e) { this.worklet = false; this.workletErr = String(e && e.message || e); }
      this.decks.forEach(d => this.chain(d));
      this.pads = Object.fromEntries(PADS.map(p => { const pcm = padPcm(p, ctx.sampleRate), b = ctx.createBuffer(1, pcm.length, ctx.sampleRate); b.copyToChannel(pcm, 0); return [p, b]; }));
      this.applyAll();
    })();
    return this.ready;
  },
  chain(d){
    const c = this.ctx, mk = (type, f, q) => { const b = c.createBiquadFilter(); b.type = type; b.frequency.value = f; if (q) b.Q.value = q; return b; };
    if (this.worklet) {
      d.node = new AudioWorkletNode(c, "av-deck", { numberOfInputs: 0, outputChannelCount: [2] });
      d.send = m => d.node.port.postMessage(m, m.t === "load" ? [m.L.buffer].concat(m.R ? [m.R.buffer] : []) : []);
      d.node.port.onmessage = e => { d.pos = e.data.pos; if (d.playing !== e.data.playing && !d.held && performance.now() - (d.lock || 0) > 150) { d.playing = e.data.playing; DJX.refresh(); } };
    } else { // older browsers: same needle on the main thread
      const core = new DeckCore(); d.node = c.createScriptProcessor(1024, 1, 2);
      d.node.onaudioprocess = e => { core.process(e.outputBuffer.getChannelData(0), e.outputBuffer.getChannelData(1), 1024); d.pos = core.pos;
        if (core.ended) { core.ended = false; d.playing = false; DJX.refresh(); } };
      d.send = m => core.msg(m);
    }
    d.gainN = c.createGain(); d.low = mk("lowshelf", 180); d.mid = mk("peaking", 1000, .7); d.high = mk("highshelf", 4500);
    d.filt = mk("lowpass", 22000, .9); d.delay = c.createDelay(2); d.fb = c.createGain(); d.wet = c.createGain();
    d.chan = c.createGain(); d.meter = c.createAnalyser(); d.meter.fftSize = 512; d.meterBuf = new Float32Array(512);
    d.node.connect(d.gainN); d.gainN.connect(d.low); d.low.connect(d.mid); d.mid.connect(d.high); d.high.connect(d.filt);
    d.filt.connect(d.chan); d.filt.connect(d.delay); d.delay.connect(d.fb); d.fb.connect(d.delay); d.delay.connect(d.wet); d.wet.connect(d.chan);
    d.chan.connect(d.meter); d.chan.connect(this.master);
  },
  sec: d => d.pos / d.sr,
  liveBpm: d => d.bpm * d.tempo,
  other(d){ return this.decks[1 - d.n]; },
  msg(t){ S.dj.msg = t; S.dj.msgAt = performance.now(); DJX.refresh(); },

  // ---- strip / mix
  applyStrip(d){
    if (!this.ctx) return; const t = this.ctx.currentTime, set = (p, v) => p.setTargetAtTime(v, t, .015);
    set(d.gainN.gain, Math.pow(10, d.k.gain * 12 / 20));
    set(d.low.gain, DJM.eqDb(d.k.low)); set(d.mid.gain, DJM.eqDb(d.k.mid)); set(d.high.gain, DJM.eqDb(d.k.high));
    const f = d.k.filt, a = Math.abs(f);
    if (a < .03) { d.filt.type = "lowpass"; set(d.filt.frequency, 22000); }
    else if (f < 0) { d.filt.type = "lowpass"; set(d.filt.frequency, 20000 * Math.pow(150 / 20000, a)); }
    else { d.filt.type = "highpass"; set(d.filt.frequency, 20 * Math.pow(2500 / 20, a)); }
    const beat = d.bpm > 0 ? 60 / this.liveBpm(d) : .5;
    set(d.delay.delayTime, Math.min(1.9, beat * .75)); set(d.fb.gain, d.echo ? .45 : 0); set(d.wet.gain, d.echo ? .35 : 0);
  },
  applyMix(){
    const [ga, gb] = DJM.gains(S.dj.fader, S.dj.curve), ce = DJM.ceiling(S.dj.curve);
    [ga, gb].forEach((g, i) => { const d = this.decks[i], v = Math.min(1, g * d.trim * ce);
      if (d.el) d.el.volume = v;
      if (this.ctx) d.chan.gain.setTargetAtTime(d.live ? 0 : v, this.ctx.currentTime, .01); });
  },
  applyAll(){ this.decks.forEach(d => this.applyStrip(d)); this.applyMix(); },

  // ---- decks
  async load(n, it){
    await this.init(); if (this.ctx.state !== "running") this.ctx.resume();
    const d = this.decks[n], token = ++d.token;
    if (d.el) { d.el.pause(); d.el.removeAttribute("src"); d.el.load(); d.el = null; }
    if (d.url) { URL.revokeObjectURL(d.url); d.url = null; }
    d.send({ t: "load", L: new Float32Array(3), R: null }); // silence while loading
    Object.assign(d, { item: it, live: !!it.live, playing: false, pos: 0, len: 0, wf: null, bpm: 0, first: 0, err: "", loop: null, held: false,
      cues: store.get("av.dj.cues." + it.key, Array(8).fill(null)), analyzing: !it.live, mix: DJ.mixGet(it.key), mixFired: false });
    this.msg(`Deck ${n ? "B" : "A"}: ${it.title}`);
    if (it.live) { d.el = new Audio(it.url); d.el.preload = "none"; d.el.onplay = d.el.onpause = () => { d.playing = !d.el.paused; DJX.refresh(); };
      d.el.onerror = () => { d.err = "Can't play this station here"; DJX.refresh(); }; this.applyMix(); DJX.refresh(); return; }
    try {
      const ab = await it.song.file.arrayBuffer();
      const buf = await this.ctx.decodeAudioData(ab);
      if (token !== d.token) return;
      if (buf.duration > MAX_DECODE_S) throw new Error("Over 12 minutes: play it from Library");
      const L = buf.getChannelData(0), R = buf.numberOfChannels > 1 ? buf.getChannelData(1) : L;
      d.wf = DJM.analyze(L, R, buf.sampleRate);
      d.bpm = d.wf.beat?.bpm || 0; d.first = d.wf.beat?.first || 0;
      d.sr = buf.sampleRate; d.len = L.length;
      d.send({ t: "load", L: L.slice(), R: R === L ? null : R.slice() }); d.send({ t: "tempo", v: d.tempo });
    } catch (e) { if (token === d.token) d.err = e && e.message && /12 min/.test(e.message) ? e.message : "Can't decode this file in the browser"; }
    if (token !== d.token) return;
    d.analyzing = false; this.applyStrip(d); this.applyMix(); DJX.refresh();
  },
  async toggle(n){
    const d = this.decks[n]; if (!d.item) return; await this.init(); if (this.ctx.state !== "running") await this.ctx.resume();
    if (d.live) { if (d.el.paused) { pauseOthers("dj"); d.el.play().catch(() => { d.err = "Can't play this station here"; DJX.refresh(); }); } else d.el.pause(); return; }
    if (!d.len) return;
    d.playing = !d.playing; d.lock = performance.now(); if (d.playing) pauseOthers("dj"); d.send({ t: "play", v: d.playing }); DJX.refresh();
  },
  play(d){ if (!d.item || d.playing) return; this.toggle(d.n); },
  pauseAll(){ this.decks.forEach(d => { if (d.el) d.el.pause(); if (d.playing && !d.live) { d.playing = false; d.send && d.send({ t: "play", v: false }); } }); },
  cue(d){ if (d.live || !d.len) return; if (d.playing) { d.playing = false; d.send({ t: "play", v: false }); } d.send({ t: "seek", v: (d.cues.find(c => c != null) ?? 0) * d.sr }); d.pos = 0; DJX.refresh(); },
  seek(d, frac){ if (d.len) { d.send({ t: "seek", v: frac * d.len }); d.pos = frac * d.len; } },
  nudgeMs(d, ms){ if (d.len) d.send({ t: "nudge", v: ms / 1000 * d.sr }); },
  setTempo(d, t){ d.tempo = Math.min(1 + DJM.TEMPO_RANGE, Math.max(1 - DJM.TEMPO_RANGE, Math.round((t - 1) / .001) * .001 + 1)); this.sendTempo(d); },
  sendTempo(d){ d.send && d.send({ t: "tempo", v: d.tempo }); this.applyStrip(d); },
  sync(d){
    const o = this.other(d);
    if (!(d.bpm > 0 && o.bpm > 0)) return this.msg("Sync needs a BPM on both decks (files from your folders)");
    const t = DJM.syncTempo(d.bpm, this.liveBpm(o)); if (t == null) return this.msg("Tempos too far apart to sync");
    d.tempo = t; this.sendTempo(d);
    if (o.playing) { const corr = DJM.phaseMs(this.sec(o) * 1000, { bpm: o.bpm, first: o.first }, this.sec(d) * 1000, { bpm: d.bpm, first: d.first }); if (Math.abs(corr) > 1) this.nudgeMs(d, corr); }
    DJX.refresh();
  },
  hotCue(d, i){
    if (!d.len) return; const ex = d.cues[i];
    if (S.dj.clearCues && ex != null) d.cues[i] = null;
    else if (ex == null) d.cues[i] = this.sec(d);
    else { d.send({ t: "seek", v: ex * d.sr }); this.play(d); return; }
    store.set("av.dj.cues." + d.item.key, d.cues); DJX.refresh();
  },
  loopIn(d){ if (d.len) { d.loop = { a: this.sec(d), b: null, on: false }; this.sendLoop(d); } },
  loopOut(d){ if (d.loop && this.sec(d) > d.loop.a + .05) { d.loop.b = this.sec(d); d.loop.on = true; this.sendLoop(d); } },
  autoLoop(d, beats){ if (!d.len) return; const bs = d.bpm > 0 ? 60 / d.bpm : 1, a = this.sec(d); d.loop = { a, b: a + beats * bs, on: true }; d.loopBeats = beats; this.sendLoop(d); },
  toggleLoop(d){ if (d.loop && d.loop.b != null) { d.loop.on = !d.loop.on; this.sendLoop(d); } },
  sendLoop(d){ d.send({ t: "loop", v: d.loop && d.loop.on && d.loop.b != null ? { a: d.loop.a * d.sr, b: d.loop.b * d.sr } : null }); DJX.refresh(); },

  // ---- platter: VINYL grabs the record; otherwise scrub / bend
  grab(d){
    if (!d.len || d.live) return;
    if (d.vinyl) { d.held = true; d.send({ t: "grab", v: true }); }
    DJX.refresh();
  },
  turn(d, deg){
    if (!d.len || d.live) return;
    const ms = deg / 360 * DJM.MS_PER_TURN;
    if (d.held) d.send({ t: "move", v: ms / 1000 * d.sr });
    else if (!d.playing) this.nudgeMs(d, ms);
    else { if (d.bendBase == null) d.bendBase = d.tempo; d.send({ t: "tempo", v: d.bendBase * (1 + Math.max(-.12, Math.min(.12, deg / 20))) }); }
  },
  release(d){
    if (d.held) { d.held = false; d.send({ t: "grab", v: false }); if (d.playing) pauseOthers("dj"); }
    if (d.bendBase != null) { d.send({ t: "tempo", v: d.tempo }); d.bendBase = null; }
    DJX.refresh();
  },

  fade(to){
    const target = to ? 1 : 0, from = S.dj.fader, dur = S.dj.fadeSec * 1000, t0 = performance.now();
    this.play(this.decks[to]); S.dj.fading = true; cancelAnimationFrame(this.raf);
    const tick = now => { const t = Math.min(1, (now - t0) / dur), e = t * t * (3 - 2 * t); S.dj.fader = from + (target - from) * e; this.applyMix();
      if (t < 1) this.raf = requestAnimationFrame(tick);
      else { S.dj.fading = false; const out = this.decks[1 - to]; if (out.live && out.el) out.el.pause(); else if (out.playing) { out.playing = false; out.send({ t: "play", v: false }); } DJX.refresh(); } };
    this.raf = requestAnimationFrame(tick);
  },
  // ---- per-deck queues + AUTOPILOT: when the playing track nears its end, the other deck syncs, starts at cue 1 and fades in
  // ---- MIX PROGRAM: per-song mix points. OUT = when this song reaches it, the other deck starts at its IN point
  // (or the beginning) and the crossfade runs. Saved per song; travels with crates.
  mixGet(key){ const m = store.get("av.dj.mix." + key, null); return { in: m && m.in != null && m.in >= 0 ? +m.in : null, out: m && m.out != null && m.out > 0 ? +m.out : null }; },
  mixSave(d){ if (!d.item) return; const m = d.mix; if (m.in == null && m.out == null) store.set("av.dj.mix." + d.item.key, null); else store.set("av.dj.mix." + d.item.key, m); },
  setMix(d, which, v){
    if (!d.item || d.live || !d.len) return; const dur = d.len / d.sr;
    if (v === undefined) v = (S.dj.clearCues || d.mix[which] != null && Math.abs(d.mix[which] - this.sec(d)) < .25) ? null : this.sec(d);
    if (v != null) v = Math.max(0, Math.min(dur - .5, v));
    d.mix[which] = v; d.mixFired = false; this.mixSave(d);
    this.msg(v == null ? `Deck ${d.n ? "B" : "A"}: mix ${which.toUpperCase()} cleared` : `Deck ${d.n ? "B" : "A"}: mix ${which.toUpperCase()} at ${fmtT(v)}`);
  },
  startPoint(o){ return o.mix && o.mix.in != null ? o.mix.in : (S.dj.startAt === "cue" ? (o.cues.find(c => c != null) ?? 0) : 0); },
  mixInto(on, o, why){
    const st = this.startPoint(o) * o.sr; o.send({ t: "seek", v: st }); o.pos = st;
    if (on.bpm > 0 && o.bpm > 0 && S.dj.syncOnMix !== false) this.sync(o);
    this.msg(`${why}: Deck ${on.n ? "B" : "A"} → Deck ${o.n ? "B" : "A"} from ${fmtT(st / o.sr)}`); this.fade(o.n);
    if (S.dj.autopilot) { clearTimeout(this.refillT); this.refillT = setTimeout(() => { const it = this.nextFor(on.n); if (it && S.dj.autopilot) this.load(on.n, it); }, S.dj.fadeSec * 1000 + 400); }
  },
  programTick(){
    if (!S.dj.program || !this.ctx || S.dj.fading) return false;
    const on = this.decks.find(d => d.playing && !d.live && d.len && d.mix && d.mix.out != null); if (!on) return false;
    const o = this.other(on), t = this.sec(on);
    if (t < on.mix.out - .3) { on.mixFired = false; return true; }
    if (on.mixFired || t > on.mix.out + 3) return true;
    if (!o.item && !o.analyzing && S.dj.autopilot) { const it = this.nextFor(o.n); if (it) this.load(o.n, it); return true; }
    if (o.playing || !o.len || o.live) return true;
    on.mixFired = true; this.mixInto(on, o, "MIX PROGRAM"); return true;
  },
  nextFor(n){ const q = S.dj.queues; return q[n].shift() || q[1 - n].shift() || null; },
  autopilotTick(){
    if (this.programTick()) return;
    if (!S.dj.autopilot || !this.ctx) return;
    const on = this.decks.find(d => d.playing && !d.live && d.len); if (!on) return;
    const o = this.other(on), fade = S.dj.fadeSec;
    if (!o.item && !o.analyzing) { const it = this.nextFor(o.n); if (it) this.load(o.n, it); else return; }
    const rem = (on.len - on.pos) / on.sr / Math.max(.5, on.tempo);
    if (S.dj.fading || o.playing || !o.len || rem > fade + 1.5 || rem <= 0) return;
    this.mixInto(on, o, "AUTOPILOT");
  },
  async pad(name){ await this.init(); if (this.ctx.state !== "running") await this.ctx.resume(); const s = this.ctx.createBufferSource(); s.buffer = this.pads[name]; s.connect(this.padGain); s.start(); }
};

// ---------------- DJ Pro view (built once, kept across re-renders) ----------------
const DJX = {
  el: null, list: [], listSig: "",
  root(){ if (!this.el) this.build(); return this.el; },
  build(){
    const deckHtml = n => `<div class="dk ${n ? "b" : "a"}" id="dk${n}" style="--c:${DECK_COL[n]}">
      <div class="dkh"><div class="grow"><div class="t" id="dt${n}">Deck ${n ? "B" : "A"}</div><div class="d" id="dd${n}">Load a track below</div><div class="d amber" id="dq${n}"></div></div>
        <div class="bpmb"><b id="dbpm${n}">--.-</b><span id="dtm${n}"></span></div></div>
      <canvas class="ov" id="ov${n}" data-n="${n}"></canvas>
      <div class="dkm">
        <div class="tr"><button data-dj="sync" data-n="${n}">SYNC</button><button data-dj="cue" data-n="${n}" class="cuek">CUE</button><button data-dj="play" data-n="${n}" class="playk" id="dpl${n}">▶</button></div>
        <div class="plw"><canvas class="plat" id="pl${n}" data-n="${n}" title="Drag around the platter. VINYL on: scratch / rewind. Mouse wheel: nudge."></canvas>
          <button class="vin on" data-dj="vinyl" data-n="${n}" id="dvn${n}">VINYL</button></div>
        <div class="tp"><input type="range" class="vr" id="tp${n}" data-n="${n}" min="-80" max="80" step="1" value="0" title="Tempo ±8 % (double-click resets)"><span id="tpl${n}">0%</span></div>
      </div>
      <div class="cues">${CUE_COL.map((c, i) => `<button data-dj="hc" data-n="${n}" data-i="${i}" id="hc${n}_${i}" style="--k:${c}">${i + 1}</button>`).join("")}</div>
      <div class="mixr"><button data-dj="mxin" data-n="${n}" id="mxi${n}" title="Mix IN: where this song starts when it's mixed in (tap to set at the playhead, tap again near it to clear)">MIX IN <b id="mxiv${n}">start</b></button><button data-dj="mxout" data-n="${n}" id="mxo${n}" title="Mix OUT: when this song reaches it, the crossfade into the other deck begins">MIX OUT <b id="mxov${n}">--:--</b></button><button data-dj="mxedit" data-n="${n}" title="Type exact times">⏱</button></div>
      <div class="loops"><button data-dj="lin" data-n="${n}">IN</button><button data-dj="lout" data-n="${n}">OUT</button>${[1, 2, 4, 8].map(b => `<button data-dj="al" data-n="${n}" data-i="${b}" id="al${n}_${b}">${b}</button>`).join("")}<button data-dj="lt" data-n="${n}" id="lt${n}" class="wide">LOOP</button></div>
    </div>`;
    const strip = n => `<div class="strip">${[["gain", "GAIN"], ["high", "HIGH"], ["mid", "MID"], ["low", "LOW"], ["filt", "FILTER"]].map(([k, l]) =>
      `<div class="kn"><canvas class="knob" data-n="${n}" data-k="${k}" id="kn${n}${k}" title="Drag up/down · double-click resets"></canvas><span id="knl${n}${k}">${l}</span></div>`).join("")}
      <button data-dj="echo" data-n="${n}" id="ec${n}">ECHO</button></div>`;
    const ch = n => `<div class="ch"><canvas class="meter" id="mt${n}"></canvas><input type="range" class="vr" id="tr${n}" data-n="${n}" min="0" max="100" value="100" title="Deck volume (double-click resets)"></div>`;
    const el = document.createElement("div"); el.className = "djx"; el.id = "djx";
    el.innerHTML = `<div class="djtop"><b class="amber" style="letter-spacing:.15em">AUDIOVERSE DJ</b><span class="grow djmsg" id="djMsg"></span>
        <button data-dj="prog" id="djProg" title="MIX PROGRAM: when a song hits its MIX OUT time, the other deck starts at its MIX IN point (or the beginning) and crossfades in">MIX PROGRAM</button>
        <button data-dj="auto" id="djAuto" title="When a track nears its end, the other deck syncs and fades in; queues refill the decks">AUTOPILOT</button>
        <button data-dj="crates" title="Export, share and import song lists for Queue A / B">CRATES</button>
        <button data-dj="delcues" id="djDel">Delete cues</button></div>
      <canvas class="wave" id="wv0" data-n="0"></canvas><canvas class="wave" id="wv1" data-n="1"></canvas>
      <div class="djmain">${deckHtml(0)}
        <div class="mx"><div class="mxs">${strip(0)}${ch(0)}${ch(1)}${strip(1)}</div>
          <div class="xf"><b style="color:${DECK_COL[0]}">A</b><input type="range" id="xfader" min="0" max="1000" value="0"><b style="color:${DECK_COL[1]}">B</b></div>
          <div class="fx"><button data-dj="fade" data-n="0" style="color:${DECK_COL[0]}">◀ Fade</button><button data-dj="curve" id="djCurve">SMOOTH</button><button data-dj="secs" id="djSecs">8s</button><button data-dj="fade" data-n="1" style="color:${DECK_COL[1]}">Fade ▶</button></div>
        </div>${deckHtml(1)}</div>
      <div class="djbot">
        <div class="brw"><div class="row"><span class="mut" style="font-size:11px">LOAD TO</span><button data-dj="tgt" data-n="0" id="tg0">DECK A</button><button data-dj="tgt" data-n="1" id="tg1">DECK B</button>
          <span class="chips" style="margin:0">${[["songs", "Songs"], ["artists", "Artists"], ["folders", "Folders"], ["lists", "Playlists"], ["radio", "Radio"], ["q0", "Queue A"], ["q1", "Queue B"]].map(([k, l]) => `<span class="chip" data-dj="src" data-k="${k}" id="src_${k}">${l}</span>`).join("")}</span>
          <input type="search" id="djQ" placeholder="Search title, artist, album" class="grow" style="width:auto"></div>
          <div class="list" id="djList"></div></div>
        <div class="smp"><div class="row"><b class="amber" style="letter-spacing:.15em;font-size:12px">SAMPLER</b><span class="mut" style="font-size:11px">VOL</span><input type="range" id="padVol" min="0" max="100" value="80" class="grow"></div>
          <div class="pads">${PADS.map((p, i) => `<button data-dj="pad" data-k="${p}" style="--k:${CUE_COL[i]}">${p}</button>`).join("")}</div>
          <div class="mut" style="font-size:11px">Pad sounds are made in the page · royalty-free</div></div>
      </div>`;
    this.el = el; this.wire(el); addEventListener("resize", () => this.refresh()); requestAnimationFrame(t => this.frame(t));
  },
  mixEdit(d){
    if (!d.item || d.live || !d.len) { DJ.msg("Load a song on this deck first"); return; }
    const m = d.mix, dur = d.len / d.sr;
    modal(`<h3>Mix points · Deck ${d.n ? "B" : "A"}</h3><div class="mut">${esc(d.item.title)} · length ${fmtT(dur)}</div>
      <label class="row" style="margin-top:8px"><span style="width:90px">MIX IN</span><input id="mxIn" inputmode="decimal" placeholder="start (0:00)" value="${m.in != null ? fmtT(m.in) : ""}" class="grow"></label>
      <div class="mut" style="font-size:11px">Where this song starts when it's mixed in. Blank = ${S.dj.startAt === "cue" ? "hot cue 1, else the beginning" : "the beginning"}.</div>
      <label class="row" style="margin-top:8px"><span style="width:90px">MIX OUT</span><input id="mxOut" inputmode="decimal" placeholder="e.g. 3:42.5" value="${m.out != null ? fmtT(m.out) : ""}" class="grow"></label>
      <div class="mut" style="font-size:11px">When this song reaches this time, the other deck starts and the ${S.dj.fadeSec}s crossfade begins. Blank = off.</div>
      <label class="row" style="margin-top:8px"><span style="width:90px">No MIX IN</span><select id="mxStart" class="grow"><option value="zero"${S.dj.startAt !== "cue" ? " selected" : ""}>start from the beginning</option><option value="cue"${S.dj.startAt === "cue" ? " selected" : ""}>start from hot cue 1</option></select></label>
      <label class="row"><input type="checkbox" id="mxSync"${S.dj.syncOnMix !== false ? " checked" : ""}> Sync BPM when mixing in</label>
      <div class="row"><span class="warn grow" id="mxErr"></span><button data-act="close">Cancel</button><button class="pri" id="mxSave">Save</button></div>`);
    $("#mxSave").onclick = () => {
      const a = parseT($("#mxIn").value), b = parseT($("#mxOut").value);
      if (Number.isNaN(a) || Number.isNaN(b)) { $("#mxErr").textContent = "Use m:ss or m:ss.s, like 3:42.5"; return; }
      if (a != null && a >= dur || b != null && b >= dur) { $("#mxErr").textContent = `Times must be under ${fmtT(dur)}`; return; }
      S.dj.startAt = $("#mxStart").value; S.dj.syncOnMix = $("#mxSync").checked;
      DJ.setMix(d, "in", a); DJ.setMix(d, "out", b); modal("");
    };
  },
  wire(el){
    const deckOf = t => DJ.decks[+t.dataset.n];
    el.addEventListener("click", e => {
      const b = e.target.closest("[data-dj]"); if (!b) return; const d = b.dataset.n != null ? DJ.decks[+b.dataset.n] : null, a = b.dataset.dj;
      DJ.init();
      switch (a) {
        case "play": DJ.toggle(d.n); break; case "cue": DJ.cue(d); break; case "sync": DJ.sync(d); break;
        case "hc": DJ.hotCue(d, +b.dataset.i); break; case "lin": DJ.loopIn(d); break; case "lout": DJ.loopOut(d); break;
        case "al": DJ.autoLoop(d, +b.dataset.i); break; case "lt": DJ.toggleLoop(d); break;
        case "vinyl": d.vinyl = !d.vinyl; break; case "echo": d.echo = !d.echo; DJ.applyStrip(d); break;
        case "delcues": S.dj.clearCues = !S.dj.clearCues; break;
        case "crates": CRATE.open(); break;
        case "prog": S.dj.program = !S.dj.program; DJ.msg(S.dj.program ? "MIX PROGRAM armed: set MIX OUT on the playing song" : "MIX PROGRAM off"); break;
        case "mxin": DJ.setMix(d, "in"); break; case "mxout": DJ.setMix(d, "out"); break;
        case "mxedit": DJX.mixEdit(d); break;
        case "fade": DJ.fade(d.n); break;
        case "curve": S.dj.curve = { power: "linear", linear: "cut", cut: "power" }[S.dj.curve]; DJ.applyMix(); break;
        case "secs": S.dj.fadeSec = { 4: 8, 8: 16, 16: 32, 32: 4 }[S.dj.fadeSec] || 8; break;
        case "tgt": S.dj.target = d.n; break;
        case "src": S.dj.src = b.dataset.k; S.dj.group = null; this.listSig = ""; break;
        case "ld": DJ.load(+b.dataset.n, this.list[+b.dataset.i]); break;
        case "row": DJ.load(S.dj.target, this.list[+b.dataset.i]); break;
        case "grp": S.dj.group = this.groups[+b.dataset.i]; this.listSig = ""; break;
        case "ungrp": S.dj.group = null; this.listSig = ""; break;
        case "qall": S.dj.queues[+b.dataset.n].push(...this.list.filter(it => !it.live)); DJ.msg(`Queued ${this.list.length} on Deck ${+b.dataset.n ? "B" : "A"}`); this.listSig = ""; break;
        case "q": { const it = this.list[+b.dataset.i]; if (it) { S.dj.queues[+b.dataset.n].push(it); DJ.msg(`Queued on Deck ${+b.dataset.n ? "B" : "A"}: ${it.title}`); } this.listSig = ""; break; }
        case "qdel": S.dj.queues[+b.dataset.n].splice(+b.dataset.i, 1); this.listSig = ""; break;
        case "qup": { const q = S.dj.queues[+b.dataset.n], i = +b.dataset.i; if (i > 0) [q[i - 1], q[i]] = [q[i], q[i - 1]]; this.listSig = ""; break; }
        case "qnow": { const q = S.dj.queues[+b.dataset.n], [it] = q.splice(+b.dataset.i, 1); if (it) DJ.load(+b.dataset.n, it); this.listSig = ""; break; }
        case "qshuf": { const q = S.dj.queues[+b.dataset.n]; for (let i = q.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [q[i], q[j]] = [q[j], q[i]]; } this.listSig = ""; break; }
        case "qclr": S.dj.queues[+b.dataset.n] = []; this.listSig = ""; break;
        case "auto": S.dj.autopilot = !S.dj.autopilot; DJ.msg(S.dj.autopilot ? "AUTOPILOT on: queue songs on A and B" : "AUTOPILOT off"); break;
        case "pad": DJ.pad(b.dataset.k); break;
      }
      e.stopPropagation(); this.refresh();
    });
    el.addEventListener("input", e => {
      const t = e.target, id = t.id;
      if (id === "xfader") { cancelAnimationFrame(DJ.raf); S.dj.fading = false; let x = t.value / 1000; if (Math.abs(x - .5) < .025) x = .5; S.dj.fader = x; DJ.applyMix(); }
      else if (id.startsWith("tp")) { const d = deckOf(t); DJ.setTempo(d, 1 - t.value / 1000); this.refresh(); }
      else if (id.startsWith("tr")) { const d = deckOf(t); d.trim = t.value / 100; DJ.applyMix(); }
      else if (id === "padVol") { S.dj.padVol = t.value / 100; if (DJ.padGain) DJ.padGain.gain.value = S.dj.padVol; }
      else if (id === "djQ") { S.dj.q = t.value; this.listSig = ""; this.refresh(); }
      e.stopPropagation();
    });
    el.addEventListener("dblclick", e => {
      const t = e.target;
      if (t.id?.startsWith("tp")) { DJ.setTempo(deckOf(t), 1); t.value = 0; }
      else if (t.id?.startsWith("tr")) { const d = deckOf(t); d.trim = 1; t.value = 100; DJ.applyMix(); }
      else if (t.classList.contains("knob")) { deckOf(t).k[t.dataset.k] = 0; DJ.applyStrip(deckOf(t)); }
      this.refresh();
    });
    // knobs: drag up / down
    el.addEventListener("pointerdown", e => {
      const t = e.target;
      if (t.classList.contains("knob")) {
        DJ.init(); const d = deckOf(t), key = t.dataset.k; let y = e.clientY; t.setPointerCapture(e.pointerId);
        const mv = ev => { let v = d.k[key] - (ev.clientY - y) / 80; y = ev.clientY; v = Math.max(-1, Math.min(1, v)); d.k[key] = Math.abs(v) < .04 ? 0 : v; DJ.applyStrip(d); this.refresh(); };
        const up = () => { t.removeEventListener("pointermove", mv); t.removeEventListener("pointerup", up); t.removeEventListener("pointercancel", up); };
        t.addEventListener("pointermove", mv); t.addEventListener("pointerup", up); t.addEventListener("pointercancel", up); e.preventDefault();
      } else if (t.classList.contains("plat")) {
        const d = deckOf(t), r = t.getBoundingClientRect(), cx = r.left + r.width / 2, cy = r.top + r.height / 2;
        const ang = ev => Math.atan2(ev.clientY - cy, ev.clientX - cx); let last = ang(e);
        t.setPointerCapture(e.pointerId); DJ.grab(d);
        const mv = ev => { const a = ang(ev); let dd = (a - last) * 180 / Math.PI; if (dd > 180) dd -= 360; if (dd < -180) dd += 360; last = a; if (Math.abs(dd) > .05) DJ.turn(d, dd); };
        const up = () => { DJ.release(d); t.removeEventListener("pointermove", mv); t.removeEventListener("pointerup", up); t.removeEventListener("pointercancel", up); };
        t.addEventListener("pointermove", mv); t.addEventListener("pointerup", up); t.addEventListener("pointercancel", up); e.preventDefault();
      } else if (t.classList.contains("ov") || t.classList.contains("wave")) {
        const d = deckOf(t); if (!d.len) return; const r = t.getBoundingClientRect();
        if (t.classList.contains("ov")) { const go = ev => DJ.seek(d, Math.max(0, Math.min(1, (ev.clientX - r.left) / r.width))); go(e); t.setPointerCapture(e.pointerId); t.onpointermove = ev => ev.buttons && go(ev); }
        else { let x = e.clientX; t.setPointerCapture(e.pointerId); t.onpointermove = ev => { if (!ev.buttons) return; DJ.nudgeMs(d, -(ev.clientX - x) / r.width * 8000); x = ev.clientX; }; }
      }
    });
    el.addEventListener("wheel", e => { const t = e.target; if (!t.classList.contains("plat")) return; e.preventDefault(); const d = deckOf(t); DJ.turn(d, -Math.sign(e.deltaY) * 6); setTimeout(() => d.bendBase != null && !d.held && DJ.release(d), 120); }, { passive: false });
  },
  keyOf(s){ return S.dj.src === "artists" ? s.artist || "Unknown artist" : (s.path || "").split("/").slice(0, -1).join("/") || "(top)"; },
  items(){
    const q = (S.dj.q || "").toLowerCase(), src = S.dj.src;
    if (src === "artists" || src === "folders") {
      if (S.dj.group == null) { const c = {}; S.songs.forEach(s => { const k = this.keyOf(s); c[k] = (c[k] || 0) + 1; });
        this.groups = Object.keys(c).sort((a, b) => a.localeCompare(b)).filter(k => !q || k.toLowerCase().includes(q)); this.counts = c; return []; }
      return S.songs.filter(s => this.keyOf(s) === S.dj.group).map(songItem).filter(it => !q || (it.title + " " + it.sub).toLowerCase().includes(q));
    }
    if (src === "q0" || src === "q1") return S.dj.queues[+src[1]];
    return (src === "songs" ? S.songs.map(songItem) : src === "lists" ? S.playlists.flatMap(p => p.items.map(resolve)).filter(Boolean) : stations.filter(s => s.type === "audio").map(stationItem))
      .filter(it => !q || (it.title + " " + it.sub).toLowerCase().includes(q)).slice(0, 400);
  },
  listHtml(){
    const src = S.dj.src, A = DECK_COL[0], B = DECK_COL[1];
    if ((src === "artists" || src === "folders") && S.dj.group == null)
      return this.groups.slice(0, 1500).map((g, i) => `<div class="item" data-dj="grp" data-i="${i}"><div class="grow t">${esc(g)}</div><span class="mut">${this.counts[g]} ›</span></div>`).join("") || '<div class="mut" style="padding:8px">Add a music folder in Library first.</div>';
    if (src === "q0" || src === "q1") { const n = +src[1];
      return `<div class="row" style="padding:2px 6px"><b class="grow" style="color:${DECK_COL[n]}">Deck ${n ? "B" : "A"} queue · ${this.list.length}</b><button data-dj="qshuf" data-n="${n}">SHUFFLE</button><button data-dj="qclr" data-n="${n}">CLEAR</button></div>` +
        (this.list.map((it, i) => `<div class="item"><span class="mut" style="width:22px">${i + 1}</span><div class="grow"><div class="t">${esc(it.title)}</div><div class="d">${esc(it.sub)}</div></div>
          <button data-dj="qup" data-n="${n}" data-i="${i}">↑</button><button data-dj="qnow" data-n="${n}" data-i="${i}">LOAD NOW</button><button data-dj="qdel" data-n="${n}" data-i="${i}">✕</button></div>`).join("")
          || '<div class="mut" style="padding:8px">Empty. Use +Q on a song, or QUEUE ALL on an artist or folder.</div>'); }
    const head = S.dj.group != null ? `<div class="row" style="padding:2px 6px"><button class="link" data-dj="ungrp">‹ Back</button><b class="grow">${esc(S.dj.group)}</b>
      <button data-dj="qall" data-n="0" style="color:${A}">QUEUE ALL → A</button><button data-dj="qall" data-n="1" style="color:${B}">QUEUE ALL → B</button></div>` : "";
    return head + (this.list.map((it, i) => `<div class="item" data-dj="row" data-i="${i}"><button data-dj="ld" data-n="0" data-i="${i}" class="ldb" style="color:${A}">A</button>
        <div class="grow"><div class="t">${esc(it.title)}</div><div class="d">${esc(it.sub)}</div></div>${it.live ? '<span class="badge">LIVE</span>' : `<button data-dj="q" data-n="0" data-i="${i}" style="color:${A}">+Q A</button><button data-dj="q" data-n="1" data-i="${i}" style="color:${B}">+Q B</button>`}
        <button data-dj="ld" data-n="1" data-i="${i}" class="ldb" style="color:${B}">B</button></div>`).join("")
      || `<div class="mut" style="padding:8px">${src === "songs" ? "Add a music folder in Library first." : "Nothing here."}</div>`);
  },
  refresh(){
    if (!this.el) return; const $$ = id => this.el.querySelector("#" + id);
    const sig = S.dj.src + "|" + S.dj.group + "|" + S.dj.q + "|" + S.songs.length + "|" + S.playlists.reduce((s, p) => s + p.items.length, 0) + "|" + S.dj.queues[0].length + "|" + S.dj.queues[1].length;
    if (sig !== this.listSig) { this.listSig = sig; this.list = this.items(); $$("djList").innerHTML = this.listHtml(); }
    ["songs", "artists", "folders", "lists", "radio", "q0", "q1"].forEach(k => $$("src_" + k).classList.toggle("on", S.dj.src === k));
    [0, 1].forEach(n => $$("tg" + n).classList.toggle("on", S.dj.target === n));
    $$("djAuto").classList.toggle("on", !!S.dj.autopilot); $$("djProg").classList.toggle("on", !!S.dj.program);
    DJ.decks.forEach(d => { const m = d.mix || {}; $$(`mxiv${d.n}`).textContent = m.in != null ? fmtT(m.in) : "start"; $$(`mxov${d.n}`).textContent = m.out != null ? fmtT(m.out) : "--:--";
      $$(`mxi${d.n}`).classList.toggle("set", m.in != null); $$(`mxo${d.n}`).classList.toggle("set", m.out != null); });
    $$("djDel").classList.toggle("warnb", S.dj.clearCues); $$("djDel").textContent = S.dj.clearCues ? "Delete cues: ON" : "Delete cues";
    $$("djCurve").textContent = { power: "SMOOTH", linear: "LINEAR", cut: "CUT" }[S.dj.curve]; $$("djSecs").textContent = S.dj.fadeSec + "s";
    const xf = $$("xfader"); if (document.activeElement !== xf) xf.value = S.dj.fader * 1000;
    if (S.dj.msg && performance.now() - S.dj.msgAt > 3500) S.dj.msg = "";
    $$("djMsg").textContent = S.dj.msg || "";
    DJ.decks.forEach(d => { const n = d.n;
      $$("dt" + n).textContent = d.item ? d.item.title : `Deck ${n ? "B" : "A"}`;
      const nq = S.dj.queues[n]; $$("dq" + n).textContent = nq.length ? `Next: ${nq[0].title}${nq.length > 1 ? ` (+${nq.length - 1})` : ""}` : "";
      const dd = $$("dd" + n); dd.textContent = d.err || (d.analyzing ? "Decoding and finding the BPM…" : d.item ? d.item.sub : "Load a track below"); dd.classList.toggle("warn", !!d.err);
      $$("dbpm" + n).textContent = d.bpm > 0 ? DJ.liveBpm(d).toFixed(1) : "--.-";
      $$("dpl" + n).textContent = d.playing ? "❚❚" : "▶"; $$("dpl" + n).classList.toggle("on", d.playing);
      $$("dvn" + n).classList.toggle("on", d.vinyl);
      const tp = $$("tp" + n); if (document.activeElement !== tp) tp.value = Math.round(-(d.tempo - 1) * 1000);
      const p = (d.tempo - 1) * 100; $$("tpl" + n).textContent = Math.abs(p) < .05 ? "0%" : (p > 0 ? "+" : "") + p.toFixed(1) + "%";
      d.cues.forEach((c, i) => $$(`hc${n}_${i}`).classList.toggle("set", c != null));
      [1, 2, 4, 8].forEach(b => $$(`al${n}_${b}`).classList.toggle("on", !!(d.loop?.on && d.loopBeats === b)));
      $$("lt" + n).classList.toggle("on", !!d.loop?.on); $$("lt" + n).textContent = d.loop?.on ? "LOOP ON" : "LOOP";
      $$("ec" + n).classList.toggle("on", d.echo);
      $$("knl" + n + "filt").textContent = d.k.filt < -.03 ? "LPF" : d.k.filt > .03 ? "HPF" : "FILTER";
      this.el.querySelectorAll(`.knob[data-n="${n}"]`).forEach(c => this.knob(c, d.k[c.dataset.k], c.dataset.k === "filt" ? "#F5A524" : DECK_COL[n]));
    });
  },
  fit(c){ const dpr = window.devicePixelRatio || 1, w = Math.round(c.clientWidth * dpr), h = Math.round(c.clientHeight * dpr); if (c.width !== w || c.height !== h) { c.width = w; c.height = h; } const g = c.getContext("2d"); return [g, w, h, dpr]; },
  knob(c, v, col){
    const [g, w, h, dpr] = this.fit(c); if (!w) return; g.clearRect(0, 0, w, h); const r = Math.min(w, h) / 2, cx = w / 2, cy = h / 2;
    g.fillStyle = "#121418"; g.beginPath(); g.arc(cx, cy, r - 1, 0, 7); g.fill();
    const s = .75 * Math.PI, sweep = 1.5 * Math.PI, mid = s + sweep / 2, to = s + sweep * (v + 1) / 2;
    g.lineWidth = 3 * dpr; g.strokeStyle = "#2A2D35"; g.beginPath(); g.arc(cx, cy, r - 3 * dpr, s, s + sweep); g.stroke();
    g.strokeStyle = col; g.beginPath(); g.arc(cx, cy, r - 3 * dpr, Math.min(mid, to), Math.max(mid, to)); g.stroke();
    g.strokeStyle = "#F2F2F0"; g.beginPath(); g.moveTo(cx + Math.cos(to) * r * .2, cy + Math.sin(to) * r * .2); g.lineTo(cx + Math.cos(to) * r * .75, cy + Math.sin(to) * r * .75); g.stroke();
  },
  frame(){
    requestAnimationFrame(t => this.frame(t));
    if (performance.now() - (this.apAt || 0) > (S.dj.program ? 50 : 250)) { this.apAt = performance.now(); DJ.autopilotTick(); }
    if (S.tab !== "dj" || !this.el?.isConnected) return;
    DJ.decks.forEach(d => {
      const n = d.n, sec = DJ.sec(d), col = DECK_COL[n];
      // level
      let lv = 0; if (d.meter && (d.playing || d.held)) { d.meter.getFloatTimeDomainData(d.meterBuf); for (let i = 0; i < d.meterBuf.length; i++) { const a = Math.abs(d.meterBuf[i]); if (a > lv) lv = a; } }
      d.level = Math.max(lv, d.level * .9);
      this.el.querySelector("#dtm" + n).textContent = d.live ? (d.item ? "● LIVE" : "") : d.len ? `${fmt(sec)} · −${fmt(d.len / d.sr - sec)}` : "";
      this.drawWave(this.el.querySelector("#wv" + n), d, sec, col);
      this.drawOverview(this.el.querySelector("#ov" + n), d, sec, col);
      this.drawPlatter(this.el.querySelector("#pl" + n), d, sec, col);
      const [g, w, h] = this.fit(this.el.querySelector("#mt" + n)); g.fillStyle = "#121418"; g.fillRect(0, 0, w, h);
      const l = Math.min(1, d.level); g.fillStyle = l > .95 ? "#FFB4A8" : "#7BD88F"; g.fillRect(0, h * (1 - l), w, h * l);
    });
    if (S.dj.msg && performance.now() - S.dj.msgAt > 3500) { S.dj.msg = ""; this.el.querySelector("#djMsg").textContent = ""; }
  },
  drawWave(c, d, sec, col){
    const [g, w, h, dpr] = this.fit(c); if (!w) return; const mid = h / 2, win = 8, start = sec - win / 2, xOf = s => (s - start) / win * w;
    g.fillStyle = "#121418"; g.fillRect(0, 0, w, h);
    if (d.loop && d.loop.b != null) { g.fillStyle = d.loop.on ? "rgba(123,216,143,.18)" : "rgba(163,167,176,.15)"; g.fillRect(xOf(d.loop.a), 0, xOf(d.loop.b) - xOf(d.loop.a), h); }
    const wf = d.wf;
    if (wf) {
      const step = 2 * dpr;
      for (let x = 0; x < w; x += step) {
        const i = Math.floor((start + x / w * win) * 100); if (i < 0 || i >= wf.peaks.length) continue;
        const p = wf.peaks[i], b = wf.bass[i];
        g.fillStyle = `rgb(${Math.round(245 + (61 - 245) * b)},${Math.round(165 + (123 - 165) * b)},${Math.round(36 + (255 - 36) * b)})`;
        g.fillRect(x, mid - p * mid * .95, step, p * mid * 1.9);
      }
      if (d.bpm > 0) { const bs = 60 / d.bpm, f0 = d.first / 1000; for (let k = Math.floor((start - f0) / bs); ; k++) { const t = f0 + k * bs; if (t > start + win) break; const bar = ((k % 4) + 4) % 4 === 0;
        g.fillStyle = bar ? "rgba(255,255,255,.55)" : "rgba(255,255,255,.18)"; g.fillRect(xOf(t), 0, bar ? 2 * dpr : dpr, bar ? h : h * .22); } }
    } else {
      g.fillStyle = "#A3A7B0"; g.font = `${11 * dpr}px sans-serif`; g.textAlign = "center";
      g.fillText(!d.item ? `Deck ${d.n ? "B" : "A"}: load a track` : d.live ? "Live stream · no waveform or BPM" : d.analyzing ? "Decoding and finding the BPM…" : "No waveform", w / 2, mid + 4 * dpr);
    }
    d.cues.forEach((q, i) => { if (q != null) { g.fillStyle = CUE_COL[i]; g.fillRect(xOf(q), 0, 3 * dpr, h); } });
    if (d.mix) { if (d.mix.in != null) { g.fillStyle = "#7BD88F"; g.fillRect(xOf(d.mix.in), 0, 4 * dpr, h); g.fillText("IN", xOf(d.mix.in) + 6 * dpr, h - 6 * dpr); }
      if (d.mix.out != null) { g.fillStyle = "#FF5C7A"; g.fillRect(xOf(d.mix.out), 0, 4 * dpr, h); g.fillText("OUT", xOf(d.mix.out) + 6 * dpr, h - 6 * dpr); } }
    g.fillStyle = col; g.fillRect(w / 2 - 1.5 * dpr, 0, 3 * dpr, h);
    g.font = `bold ${11 * dpr}px sans-serif`; g.textAlign = "left"; g.fillText(d.n ? "B" : "A", 6 * dpr, 13 * dpr);
  },
  drawOverview(c, d, sec, col){
    const [g, w, h, dpr] = this.fit(c); if (!w) return; g.fillStyle = "#121418"; g.fillRect(0, 0, w, h);
    if (d.wf && d.len) {
      const pk = d.wf.peaks, cols = Math.max(1, Math.floor(w / (2 * dpr))), per = pk.length / cols; g.fillStyle = "rgba(163,167,176,.6)";
      for (let i = 0; i < cols; i++) { let m = 0; for (let j = Math.floor(i * per), e = Math.min(pk.length, Math.floor((i + 1) * per)); j < e; j++) if (pk[j] > m) m = pk[j]; g.fillRect(i * 2 * dpr, h / 2 - m * h / 2, 2 * dpr, m * h); }
      const dur = d.len / d.sr, x = sec / dur * w; g.fillStyle = col + "40"; g.fillRect(0, 0, x, h); g.fillStyle = "#fff"; g.fillRect(x - dpr, 0, 2 * dpr, h);
      d.cues.forEach((q, i) => { if (q != null) { g.fillStyle = CUE_COL[i]; g.fillRect(q / dur * w, 0, 3 * dpr, h * .45); } });
      if (d.mix) { if (d.mix.in != null) { g.fillStyle = "#7BD88F"; g.fillRect(d.mix.in / dur * w, 0, 3 * dpr, h); } if (d.mix.out != null) { g.fillStyle = "#FF5C7A"; g.fillRect(d.mix.out / dur * w, 0, 3 * dpr, h); } }
    }
  },
  drawPlatter(c, d, sec, col){
    const [g, w, h, dpr] = this.fit(c); if (!w) return; g.clearRect(0, 0, w, h);
    const r = Math.min(w, h) / 2 - 2 * dpr, cx = w / 2, cy = h / 2;
    g.fillStyle = "#0B0C0F"; g.beginPath(); g.arc(cx, cy, r, 0, 7); g.fill();
    if (d.held) { g.fillStyle = col + "22"; g.beginPath(); g.arc(cx, cy, r, 0, 7); g.fill(); }
    g.strokeStyle = d.held ? col : col + "8c"; g.lineWidth = 4 * dpr; g.beginPath(); g.arc(cx, cy, r - 2 * dpr, 0, 7); g.stroke();
    g.strokeStyle = "rgba(255,255,255,.05)"; g.lineWidth = dpr; for (let k = 1; k <= 3; k++) { g.beginPath(); g.arc(cx, cy, r * (.45 + k * .15), 0, 7); g.stroke(); }
    g.fillStyle = "#22252C"; g.beginPath(); g.arc(cx, cy, r * .32, 0, 7); g.fill();
    const a = (((sec * 1000) % DJM.MS_PER_TURN) / DJM.MS_PER_TURN) * 2 * Math.PI - Math.PI / 2;
    g.strokeStyle = "#fff"; g.lineWidth = 5 * dpr; g.beginPath(); g.moveTo(cx + Math.cos(a) * r * .55, cy + Math.sin(a) * r * .55); g.lineTo(cx + Math.cos(a) * r * .92, cy + Math.sin(a) * r * .92); g.stroke();
    g.strokeStyle = "#7BD88F"; g.lineWidth = 4 * dpr; g.beginPath(); g.arc(cx, cy, r * .24, -Math.PI / 2, -Math.PI / 2 + 2 * Math.PI * Math.min(1, d.level)); g.stroke();
  }
};

// ---------------- DJ Crates: export / import / match (AudioVerse crate v1) ----------------
// A crate is a song list (title, artist, album, length, optional deck A/B). It never contains audio, file paths
// or logins, so it is safe to share. Import accepts AudioVerse .json, .m3u/.m3u8, Exportify-style CSV
// (Spotify playlist export) and plain "Artist - Title" text. Songs are matched to music already in AudioVerse.
const CRATE = {
  norm(s){ return String(s || "").toLowerCase().normalize("NFKD").replace(/[̀-ͯ]/g, "")
    .replace(/\((?:feat|ft|with|featuring)[^)]*\)|\[(?:feat|ft|with)[^\]]*\]/g, " ").replace(/\b(feat|ft|featuring)\.?\s.*$/, " ")
    .replace(/\s-\s(?:remaster(?:ed)?|\d{4} remaster|radio edit|single version|album version|explicit|clean).*$/i, " ")
    .replace(/\((?:remaster(?:ed)?[^)]*|radio edit|single version|album version|explicit|clean|edit)\)/g, " ")
    .replace(/&/g, " and ").replace(/[^a-z0-9 ]+/g, " ").replace(/\s+/g, " ").trim(); },
  // -> [{title, artist, album, ms, deck}]
  parse(text, name = ""){
    text = String(text || "").replace(/^﻿/, ""); const out = []; const add = (title, artist, extra = {}) => {
      title = String(title || "").trim().slice(0, 200); artist = String(artist || "").trim().slice(0, 200);
      if (!title) return; const r = { title, artist, album: String(extra.album || "").slice(0, 200), ms: +extra.ms || 0, deck: extra.deck === "B" ? "B" : extra.deck === "A" ? "A" : "" };
      const ok = v => Number.isFinite(+v) && +v >= 0 && +v < 36e6; if (ok(extra.mixIn)) r.mixIn = Math.round(+extra.mixIn); if (ok(extra.mixOut) && +extra.mixOut > 0) r.mixOut = Math.round(+extra.mixOut); out.push(r); };
    const t = text.trim();
    if (t.startsWith("{")) { try { const j = JSON.parse(t); if (j.format !== "audioverse-crate") throw 0;
        (j.tracks || []).slice(0, 5000).forEach(x => add(x.title, x.artist, x)); return { name: String(j.name || name).slice(0, 60), tracks: out }; } catch { return { name, tracks: [], error: "That file isn't an AudioVerse crate." }; } }
    const lines = t.split(/\r?\n/);
    // CSV with a header row (e.g. Exportify: "Track Name","Artist Name(s)","Album Name",...,"Duration (ms)")
    if (/track name/i.test(lines[0] || "") && /artist/i.test(lines[0] || "")) {
      const csv = l => { const r = []; let cur = "", q = false; for (let i = 0; i < l.length; i++) { const c = l[i];
        if (q) { if (c === '"' && l[i + 1] === '"') { cur += '"'; i++; } else if (c === '"') q = false; else cur += c; }
        else if (c === '"') q = true; else if (c === ",") { r.push(cur); cur = ""; } else cur += c; } r.push(cur); return r; };
      const h = csv(lines[0]).map(x => x.toLowerCase()); const ti = h.findIndex(x => x.includes("track name")), ai = h.findIndex(x => x.includes("artist")),
        al = h.findIndex(x => x.includes("album name")), du = h.findIndex(x => x.includes("duration"));
      lines.slice(1, 5001).forEach(l => { if (!l.trim()) return; const c = csv(l); add(c[ti], (c[ai] || "").split(/[,;]/)[0], { album: c[al], ms: c[du] }); });
      return { name, tracks: out };
    }
    let ext = null, skipped = 0;
    for (const raw of lines.slice(0, 5000)) {
      const l = raw.trim(); if (!l) continue;
      if (/^#EXTINF/i.test(l)) { const m = l.match(/^#EXTINF:(-?\d+)[^,]*,(.*)$/i); ext = m ? { secs: +m[1], label: m[2] } : null; continue; }
      if (l.startsWith("#")) continue;
      if (/^https?:\/\//i.test(l) || /^spotify:/i.test(l)) { if (ext) { const [a, b] = CRATE.split(ext.label); add(b, a, { ms: ext.secs * 1000 }); ext = null; } else skipped++; continue; }
      if (ext) { const [a, b] = CRATE.split(ext.label); add(b, a, { ms: ext.secs * 1000 }); ext = null; continue; }
      const isPath = /\.(mp3|m4a|aac|flac|wav|ogg|opus)$/i.test(l) || /^([a-z]:)?[\\/]/i.test(l);
      const file = (isPath ? l.split(/[\\/]/).pop() : l).replace(/\.(mp3|m4a|aac|flac|wav|ogg|opus)$/i, "");
      const [a, b] = CRATE.split(file.replace(/^\d{1,3}[\s.\-_]+/, "")); add(b, a);
    }
    return { name, tracks: out, skipped };
  },
  split(label){ // "Artist - Title" | "Title by Artist" | "Title"
    const s = String(label || "").trim(); let m = s.match(/^(.+?)\s+[-–—]\s+(.+)$/); if (m) return [m[1], m[2]];
    m = s.match(/^(.+?)\s+by\s+(.+)$/i); if (m) return [m[2], m[1]]; return ["", s]; },
  // Match crate tracks to songs in the loaded library. Exact title + artist first, then title + partial artist,
  // then a unique title. Returns [{t, song|null, how}]
  match(tracks){
    const idx = new Map(); S.songs.forEach(s => { const k = CRATE.norm(s.title); if (!idx.has(k)) idx.set(k, []); idx.get(k).push(s); });
    return tracks.map(t => {
      const c = idx.get(CRATE.norm(t.title)) || []; const a = CRATE.norm(t.artist);
      let song = a && c.find(s => CRATE.norm(s.artist) === a) || null, how = song ? "exact" : "";
      if (!song && a) { const a1 = a.split(" and ")[0]; song = c.find(s => { const sa = CRATE.norm(s.artist); return sa.includes(a1) || a1.includes(sa); }) || null; if (song) how = "close"; }
      if (!song && c.length === 1 && !a) { song = c[0]; how = "title"; }
      return { t, song, how };
    });
  },
  fromItems(items, deck){ return items.filter(it => it.kind === "song" && it.song).map(it => { const m = DJ.mixGet(it.key), t = { title: it.song.title, artist: it.song.artist || "", album: it.song.album || "", ms: Math.round((it.song.duration || 0) * 1000) || 0, deck };
    if (m.in != null) t.mixIn = Math.round(m.in * 1000); if (m.out != null) t.mixOut = Math.round(m.out * 1000); return t; }); },
  toJSON(name, tracks){ return JSON.stringify({ format: "audioverse-crate", version: 1, name, created: new Date().toISOString(), app: "AudioVerse", tracks }, null, 1); },
  toM3U(name, tracks){ return "#EXTM3U\n#PLAYLIST:" + name.replace(/\n/g, " ") + "\n" + tracks.map(t => `#EXTINF:${Math.round((t.ms || 0) / 1000) || -1},${t.artist ? t.artist + " - " : ""}${t.title}\n${(t.artist ? t.artist + " - " : "") + t.title}.mp3`).join("\n") + "\n"; },
  toText(name, tracks){ return name + "\n" + tracks.map((t, i) => `${i + 1}. ${t.artist ? t.artist + " - " : ""}${t.title}${t.deck ? "  [" + t.deck + "]" : ""}`).join("\n"); },
  fileName(name, ext){ return (name.replace(/[^\w \-]+/g, "").trim().slice(0, 60) || "AudioVerse crate") + ext; },
  download(name, ext, body, type){ const a = document.createElement("a"); a.href = URL.createObjectURL(new Blob([body], { type })); a.download = CRATE.fileName(name, ext); document.body.appendChild(a); a.click(); setTimeout(() => { URL.revokeObjectURL(a.href); a.remove(); }, 2000); },
  last: null, // last import result
  open(){
    const qa = S.dj.queues[0].length, qb = S.dj.queues[1].length;
    modal(`<h3>DJ crates</h3>
      <div class="mut" style="font-size:12px">A crate is a song list you can curate anywhere and load into Queue A / Queue B. Crates never contain audio, file paths or logins.</div>
      <h4 style="margin:10px 0 4px">Export the queues</h4>
      <input type="text" id="crName" maxlength="60" placeholder="Crate name" value="${esc(S.dj.crateName || "My crate")}">
      <div class="row" style="flex-wrap:wrap;margin-top:6px"><button data-act="crexp" data-k="json" ${qa + qb ? "" : "disabled"}>Save crate (.json)</button><button data-act="crexp" data-k="m3u" ${qa + qb ? "" : "disabled"}>.m3u8</button><button data-act="crexp" data-k="text" ${qa + qb ? "" : "disabled"}>Copy as text</button>${navigator.share ? `<button data-act="crexp" data-k="share" ${qa + qb ? "" : "disabled"}>Share…</button>` : ""}</div>
      <div class="mut" style="font-size:11px">Queue A: ${qa} · Queue B: ${qb} songs</div>
      <h4 style="margin:12px 0 4px">Import a crate</h4>
      <div class="mut" style="font-size:11px">AudioVerse crate (.json), .m3u/.m3u8, a Spotify playlist CSV (e.g. from Exportify), or paste one song per line as "Artist - Title".</div>
      <input type="file" id="crFile" accept=".json,.m3u,.m3u8,.txt,.csv,application/json,audio/x-mpegurl,text/plain,text/csv" style="margin-top:6px">
      <textarea id="crText" rows="5" maxlength="400000" placeholder="Usher - Nice & Slow&#10;Method Man - All I Need" style="width:100%;margin-top:6px"></textarea>
      <div class="row"><button class="pri" data-act="crimp">Match to my music</button><span class="warn" id="crErr"></span></div>
      <div id="crResult"></div>
      <div class="row" style="justify-content:flex-end;margin-top:8px"><button data-act="close">Close</button></div>`);
  },
  showResult(){
    const r = CRATE.last; if (!r) return; const got = r.m.filter(x => x.song), miss = r.m.filter(x => !x.song);
    $("#crResult").innerHTML = `<h4 style="margin:10px 0 4px">${esc(r.name || "Imported crate")}: ${got.length} of ${r.m.length} found in your music</h4>
      ${got.length ? `<div class="row" style="flex-wrap:wrap"><button data-act="crload" data-k="0">All → Queue A</button><button data-act="crload" data-k="1">All → Queue B</button><button data-act="crload" data-k="split">Split A / B</button><button data-act="crsave">Save as playlist</button></div>` : ""}
      <div class="list" style="max-height:220px;overflow:auto;margin-top:6px">${r.m.map(x => `<div class="item"><div class="grow"><div class="t">${x.song ? "✓" : "✗"} ${esc(x.t.title)}</div><div class="d">${esc(x.t.artist)}${x.song && x.how !== "exact" ? ` · matched: ${esc(x.song.artist)} – ${esc(x.song.title)}` : ""}${x.t.deck ? " · deck " + x.t.deck : ""}${x.t.mixOut != null ? " · out " + fmtT(x.t.mixOut / 1000) : ""}</div></div>${x.song ? "" : `<a class="link" target="_blank" rel="noopener noreferrer" href="https://open.spotify.com/search/${encodeURIComponent((x.t.artist + " " + x.t.title).trim())}">Spotify</a>`}</div>`).join("")}</div>
      ${miss.length ? `<div class="row"><span class="mut grow" style="font-size:11px">${miss.length} not in your music: add the files, or play them from Spotify in djay.</span><button data-act="crmiss">Copy missing</button></div>` : ""}
      ${r.skipped ? `<div class="mut" style="font-size:11px">${r.skipped} bare links skipped (a link alone has no song name).</div>` : ""}`;
  },
  async act(a, k){
    const name = ($("#crName")?.value || "My crate").trim().slice(0, 60) || "My crate"; S.dj.crateName = name;
    if (a === "crexp") {
      const tracks = [...CRATE.fromItems(S.dj.queues[0], "A"), ...CRATE.fromItems(S.dj.queues[1], "B")];
      if (k === "json") CRATE.download(name, ".avcrate.json", CRATE.toJSON(name, tracks), "application/json");
      else if (k === "m3u") CRATE.download(name, ".m3u8", CRATE.toM3U(name, tracks), "audio/x-mpegurl");
      else if (k === "text") { try { await navigator.clipboard.writeText(CRATE.toText(name, tracks)); DJ.msg("Crate copied as text"); } catch { DJ.msg("Couldn't copy"); } }
      else if (k === "share") { const f = new File([CRATE.toJSON(name, tracks)], CRATE.fileName(name, ".avcrate.json"), { type: "application/json" });
        try { if (navigator.canShare && navigator.canShare({ files: [f] })) await navigator.share({ files: [f], title: name }); else await navigator.share({ title: name, text: CRATE.toText(name, tracks) }); } catch {} }
      return;
    }
    if (a === "crimp") {
      const f = $("#crFile").files[0]; let text = $("#crText").value, nm = "";
      if (f) { if (f.size > 4 * 1024 * 1024) { $("#crErr").textContent = "That file is too large for a crate (4 MB max)."; return; } text = await f.text(); nm = f.name.replace(/\.(avcrate\.json|json|m3u8?|txt|csv)$/i, ""); }
      const p = CRATE.parse(text, nm); if (p.error || !p.tracks.length) { $("#crErr").textContent = p.error || "No songs found. Use one \"Artist - Title\" per line."; return; }
      $("#crErr").textContent = ""; CRATE.last = { name: p.name || nm || "Imported crate", m: CRATE.match(p.tracks), skipped: p.skipped || 0 }; CRATE.showResult(); return;
    }
    const r = CRATE.last; if (!r) return; const got = r.m.filter(x => x.song);
    if (a === "crload") {
      got.forEach(x => { if (x.t.mixIn == null && x.t.mixOut == null) return; const key = "song:" + x.song.id, cur = DJ.mixGet(key);
        if (cur.in == null && cur.out == null) store.set("av.dj.mix." + key, { in: x.t.mixIn != null ? x.t.mixIn / 1000 : null, out: x.t.mixOut != null ? x.t.mixOut / 1000 : null }); });
      got.forEach((x, i) => { const n = k === "split" ? (x.t.deck ? (x.t.deck === "B" ? 1 : 0) : i % 2) : +k; S.dj.queues[n].push(songItem(x.song)); });
      DJX.listSig = ""; DJ.msg(`Loaded ${got.length} songs from "${r.name}"`); modal(""); return;
    }
    if (a === "crsave") { S.playlists.push({ id: Date.now(), name: (r.name || "Imported crate").slice(0, 40), items: got.map(x => toEntry(songItem(x.song))) }); savePlaylists(); DJ.msg(`Saved playlist "${r.name}"`); modal(""); return; }
    if (a === "crmiss") { try { await navigator.clipboard.writeText(CRATE.toText(r.name + " (missing)", r.m.filter(x => !x.song).map(x => x.t))); DJ.msg("Missing songs copied"); } catch {} }
  }
};
