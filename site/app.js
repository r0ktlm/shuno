// Shuno Landing Page + Live WebAssembly TinyASR Controller

let lang = 'bn';
let theme = 'light';
let activeGallery = 'desktop';

const I18N = {
  bn: {
    nav_demo: 'লাইভ ডেমো',
    nav_platforms: 'সব প্ল্যাটফর্ম',
    nav_designs: 'ডিজাইন',
    nav_privacy: 'গোপনীয়তা',
    eyebrow: 'ওপেন সোর্স · অফলাইন · কোনো অ্যাকাউন্ট নেই',
    hero_h1_1: 'তুমি বলো, ',
    hero_h1_2: 'শুনো লিখবে।',
    hero_sub: 'বাংলা, ইংরেজি বা দুটো মিশিয়ে কথা বলো — সরাসরি তোমার ডিভাইসে লেখা হয়ে যাবে। Windows, Linux, macOS ও Android-এর জন্য একটাই অফলাইন ইঞ্জিন।',
    cta_download: 'ডাউনলোড করো',
    cta_try: 'ব্রাউজারে চেষ্টা করো',
    fact1_n: '১০০% অফলাইন',
    fact1_l: 'কথা কখনো সার্ভারে যায় না',
    fact2_n: '৪টি প্ল্যাটফর্ম',
    fact2_l: 'Windows · Linux · macOS · Android',
    fact3_n: 'GPLv3',
    fact3_l: 'সম্পূর্ণ মুক্ত ও ওপেন সোর্স',
    demo_title: 'সরাসরি ব্রাউজারে বলো (WebAssembly)',
    demo_badge: 'অডিও ডিভাইসেই থাকে',
    btn_record: 'বলো (Record)',
    btn_stop: 'থামাও (Stop)',
    btn_file: 'অডিও ফাইল দাও',
    btn_clear: 'মুছো',
    demo_ready: 'প্রস্তুত। প্রথমবার ব্যবহারে ভাষার মডেল (~৩৫ MB) ব্রাউজারে ক্যাশ হবে।',
    demo_placeholder: 'এখানে লেখা দেখা যাবে। রেকর্ড চাপো, অথবা যেকোনো অডিও/ভিডিও ফাইল ছেড়ে দাও।',
    sec_platforms: 'চারটি প্ল্যাটফর্ম, একটাই ইঞ্জিন',
    sec_platforms_lead: 'একই Rust কোর (`shuno-core`) ও TinyASR ইঞ্জিন ফোন থেকে কম্পিউটারে একরকম ফলাফল দেয়।',
    sec_designs: 'মাত্রার নকশা — আসল স্ক্রিন',
    sec_designs_lead: 'বাংলা অক্ষর যেমন মাত্রা থেকে ঝোলে, শুনোর মেনু, দিন, প্লেয়ার আর ভয়েস টাইপিংও সেই এক দাগ থেকে ঝোলে।',
    tab_desktop: 'ডেস্কটপ অ্যাপ',
    tab_overlay: 'ভয়েস টাইপিং ওভারলে',
    tab_android: 'অ্যান্ড্রয়েড অ্যাপ',
  },
  en: {
    nav_demo: 'Live Demo',
    nav_platforms: 'Platforms',
    nav_designs: 'Designs',
    nav_privacy: 'Privacy',
    eyebrow: 'Open Source · 100% Offline · No Account',
    hero_h1_1: 'You speak. ',
    hero_h1_2: 'Shuno writes.',
    hero_sub: 'Speak in Bangla, English, or mix both — transcribed right on your device. One shared offline Rust engine across Windows, Linux, macOS, and Android.',
    cta_download: 'Download Releases',
    cta_try: 'Try in Browser',
    fact1_n: '100% Offline',
    fact1_l: 'Audio never leaves your device',
    fact2_n: '4 Platforms',
    fact2_l: 'Windows · Linux · macOS · Android',
    fact3_n: 'GPLv3',
    fact3_l: 'Free and open source forever',
    demo_title: 'Try TinyASR Live (WebAssembly)',
    demo_badge: 'Runs locally in browser',
    btn_record: 'Record',
    btn_stop: 'Stop',
    btn_file: 'Transcribe file',
    btn_clear: 'Clear',
    demo_ready: 'Ready. The selected language model (~35 MB) caches in your browser on first use.',
    demo_placeholder: 'Transcript appears here. Click Record, or drop an audio/video file.',
    sec_platforms: 'Four platforms, one speech engine',
    sec_platforms_lead: 'The same Rust core (shuno-core) and TinyASR models deliver identical accuracy on desktop and mobile.',
    sec_designs: 'Built on the matra — real screens',
    sec_designs_lead: 'Bangla letters hang from a single line (মাত্রা). On Shuno, navigation, days, audio playback, and voice typing all hang from that line.',
    tab_desktop: 'Desktop App',
    tab_overlay: 'Voice Typing Overlay',
    tab_android: 'Android App',
  },
};

const SCREENS = {
  desktop: [
    { file: 'desktop/H1', title_bn: 'খাতা — প্রতিটি দিন এক দাগ', title_en: 'Notes — every day is one line', desc_bn: 'নতুন রেকর্ড ও ফাইল আমদানি মাত্রা থেকে ঝুলে থাকে।', desc_en: 'Recordings and imported files hang cleanly from day lines.' },
    { file: 'desktop/R2', title_bn: 'দুই কণ্ঠ, এক রেখা', title_en: 'Two voices, one line', desc_bn: 'তোমার কথা ওপরে, কলের ওপাশের কথা নিচে — কোনো রঙের ওপর নির্ভর না করেই স্পষ্ট।', desc_en: 'Your voice pushes the line up; computer call audio pulls it down.' },
    { file: 'desktop/T1', title_bn: 'ট্রান্সক্রিপ্ট ও প্লেয়ার', title_en: 'Transcript & audio scrubber', desc_bn: 'যেকোনো শব্দে ক্লিক করে শোনো, ডাবল-ক্লিকে এডিট করো, DOCX/SRT/TXT-এ নাও।', desc_en: 'Click any word to jump playback, double-click to edit in place, export to DOCX/SRT/TXT.' },
    { file: 'desktop/P1', title_bn: 'Windows, macOS ও Linux', title_en: 'Windows, macOS & Linux', desc_bn: 'প্রতিটি সিস্টেমের নিজস্ব শর্টকাট ও উইন্ডো আচরণ, একটাই Rust কোডবেস।', desc_en: 'Native controls and shortcuts per OS from one pure-Rust Slint codebase.' },
  ],
  overlay: [
    { file: 'desktop/K3', title_bn: 'কার্সরের নিচে সরাসরি লেখা', title_en: 'Voice typing right at your cursor', desc_bn: 'যেকোনো অ্যাপে Ctrl Alt Space চেপে বলো — ফোকাস না সরিয়েই লেখা বসবে।', desc_en: 'Hold Ctrl Alt Space in any app — non-activating slate never steals focus.' },
    { file: 'desktop/L1', title_bn: 'অফলাইন ভাষা ব্যবস্থাপনা', title_en: 'On-demand offline languages', desc_bn: 'স্লিম বাইনারি (~20 MB), বাংলা ও ইংরেজিসহ ৮০+ ভাষা প্রয়োজনে নামিয়ে নাও।', desc_en: 'Slim binary (~20 MB) with SHA-256 verified on-demand downloads for 80+ languages.' },
  ],
  android: [
    { file: 'android/H1', title_bn: 'ফোনের খাতা', title_en: 'Phone Notes', desc_bn: 'সব রেকর্ড ও ট্রান্সক্রিপ্ট অফলাইনে সাজানো।', desc_en: 'All recordings and transcripts organized offline.' },
    { file: 'android/B1', title_bn: 'ভাসমান ভয়েস বাটন', title_en: 'Floating Voice Button', desc_bn: 'যেকোনো অ্যাপের কিবোর্ডের পাশে বাংলা ও ইংরেজি বলো।', desc_en: 'Dictate in any Android app without switching keyboards.' },
    { file: 'android/R2', title_bn: 'স্ক্রিন বন্ধ রেখেও রেকর্ড', title_en: 'Screen-off Recording', desc_bn: 'দীর্ঘ ক্লাস বা মিটিং নিরাপদে রেকর্ড হয়।', desc_en: 'Reliable foreground recording for long classes and meetings.' },
    { file: 'android/T1', title_bn: 'শব্দে ক্লিক করে শোনো', title_en: 'Tap-to-seek Transcript', desc_bn: 'এডিট, সার্চ, বুকমার্ক আর শেয়ার এক জায়গায়।', desc_en: 'Edit, search, bookmark, and export in one tap.' },
  ],
};

function applyI18n() {
  const dict = I18N[lang];
  document.documentElement.lang = lang;
  document.querySelectorAll('[data-i18n]').forEach((el) => {
    const key = el.dataset.i18n;
    if (dict[key]) el.textContent = dict[key];
  });
  document.getElementById('langToggle').textContent = lang === 'bn' ? 'English' : 'বাংলা';
  document.getElementById('themeToggle').textContent =
    theme === 'light'
      ? (lang === 'bn' ? 'কালো' : 'Black')
      : (lang === 'bn' ? 'সাদা' : 'White');
  renderGallery();
}

function renderGallery() {
  const grid = document.getElementById('galleryGrid');
  grid.className = activeGallery === 'android' ? 'gallery-grid android-grid' : 'gallery-grid';
  const suffix = theme === 'dark' ? '-dark.png' : '.png';
  const items = SCREENS[activeGallery] || [];
  grid.innerHTML = items
    .map(
      (item) => `
      <figure class="screen-frame">
        <img src="./assets/screens/${item.file}${suffix}" alt="${lang === 'bn' ? item.title_bn : item.title_en}" loading="lazy">
        <figcaption class="screen-cap">
          <strong>${lang === 'bn' ? item.title_bn : item.title_en}</strong>
          ${lang === 'bn' ? item.desc_bn : item.desc_en}
        </figcaption>
      </figure>`
    )
    .join('');

  document.querySelectorAll('.gallery-tab').forEach((btn) => {
    btn.classList.toggle('active', btn.dataset.gallery === activeGallery);
  });
}

// ==================== WebAssembly TinyASR Live Demo ====================
const worker = new Worker('./asr-worker.js');
let audioCtx = null;
let mediaStream = null;
let processorNode = null;
let recording = false;
let committedText = '';
let partialText = '';
let currentRms = 0;

const recordBtn = document.getElementById('recordBtn');
const fileBtn = document.getElementById('fileBtn');
const fileInput = document.getElementById('fileInput');
const clearBtn = document.getElementById('clearBtn');
const modelSelect = document.getElementById('modelSelect');
const statusEl = document.getElementById('demoStatus');
const progressTrack = document.getElementById('progressTrack');
const progressFill = document.getElementById('progressFill');
const outputEl = document.getElementById('demoOutput');
const wavePathEl = document.getElementById('demoWavePath');

function updateOutput() {
  if (!committedText && !partialText) {
    outputEl.innerHTML = `<span class="placeholder">${I18N[lang].demo_placeholder}</span>`;
    return;
  }
  const safeCommitted = committedText.replace(/</g, '&lt;');
  const safePartial = partialText.replace(/</g, '&lt;');
  outputEl.innerHTML = `${safeCommitted}${safeCommitted && safePartial ? ' ' : ''}<span class="partial">${safePartial}</span>`;
  outputEl.scrollTop = outputEl.scrollHeight;
}

function downsampleTo16k(input, inRate) {
  if (inRate === 16000) return input;
  const ratio = inRate / 16000;
  const outLen = Math.floor(input.length / ratio);
  const out = new Float32Array(outLen);
  for (let i = 0; i < outLen; i++) {
    const idx = i * ratio;
    const lo = Math.floor(idx);
    const hi = Math.min(lo + 1, input.length - 1);
    const frac = idx - lo;
    out[i] = input[lo] * (1 - frac) + input[hi] * frac;
  }
  return out;
}

worker.onmessage = (ev) => {
  const msg = ev.data;
  if (msg.type === 'status') {
    statusEl.textContent = msg.message;
    if (msg.phase === 'loading' || msg.phase === 'working') {
      progressTrack.classList.add('active');
      progressFill.style.width = `${msg.percent || 0}%`;
    } else {
      progressTrack.classList.remove('active');
    }
  } else if (msg.type === 'started') {
    statusEl.textContent = lang === 'bn' ? 'শুনছি... কথা বলো' : 'Listening... speak now';
  } else if (msg.type === 'events') {
    const p = msg.payload;
    if (p.replace) {
      committedText = p.committed || '';
    } else if (p.committed) {
      committedText = committedText ? `${committedText} ${p.committed}` : p.committed;
    }
    partialText = msg.final ? '' : (p.partial || '');
    updateOutput();
  } else if (msg.type === 'file_result') {
    committedText = msg.text || '';
    partialText = '';
    updateOutput();
  } else if (msg.type === 'error') {
    statusEl.textContent = `Error: ${msg.message}`;
    progressTrack.classList.remove('active');
    stopRecording();
  }
};

async function startRecording() {
  try {
    mediaStream = await navigator.mediaDevices.getUserMedia({ audio: true });
    audioCtx = new AudioContext();
    const source = audioCtx.createMediaStreamSource(mediaStream);
    processorNode = audioCtx.createScriptProcessor(4096, 1, 1);

    recording = true;
    recordBtn.classList.remove('btn-primary');
    recordBtn.classList.add('btn-danger');
    recordBtn.textContent = I18N[lang].btn_stop;

    worker.postMessage({ type: 'start', modelKey: modelSelect.value });

    processorNode.onaudioprocess = (e) => {
      if (!recording) return;
      const input = e.inputBuffer.getChannelData(0);
      let sum = 0;
      for (let i = 0; i < input.length; i++) sum += input[i] * input[i];
      currentRms = Math.sqrt(sum / input.length);

      const pcm16k = downsampleTo16k(input, audioCtx.sampleRate);
      worker.postMessage({ type: 'push', pcm: pcm16k }, [pcm16k.buffer]);
    };

    source.connect(processorNode);
    processorNode.connect(audioCtx.destination);
  } catch (err) {
    statusEl.textContent = `Microphone error: ${err.message}`;
  }
}

function stopRecording() {
  if (!recording) return;
  recording = false;
  currentRms = 0;
  recordBtn.classList.remove('btn-danger');
  recordBtn.classList.add('btn-primary');
  recordBtn.textContent = I18N[lang].btn_record;

  if (processorNode) {
    processorNode.disconnect();
    processorNode = null;
  }
  if (mediaStream) {
    mediaStream.getTracks().forEach((t) => t.stop());
    mediaStream = null;
  }
  if (audioCtx) {
    audioCtx.close();
    audioCtx = null;
  }
  worker.postMessage({ type: 'finish' });
}

recordBtn.addEventListener('click', () => {
  if (recording) stopRecording();
  else startRecording();
});

fileBtn.addEventListener('click', () => fileInput.click());

async function handleAudioFile(file) {
  if (!file) return;
  statusEl.textContent = lang === 'bn' ? `ফাইল পড়া হচ্ছে: ${file.name}` : `Decoding ${file.name}...`;
  try {
    const arr = await file.arrayBuffer();
    const ctx = new AudioContext();
    const decoded = await ctx.decodeAudioData(arr);
    // Mix to mono
    const len = decoded.length;
    const mono = new Float32Array(len);
    const ch = decoded.numberOfChannels;
    for (let c = 0; c < ch; c++) {
      const data = decoded.getChannelData(c);
      for (let i = 0; i < len; i++) mono[i] += data[i] / ch;
    }
    const pcm16k = downsampleTo16k(mono, decoded.sampleRate);
    await ctx.close();
    worker.postMessage({ type: 'transcribe_file', modelKey: modelSelect.value, pcm: pcm16k }, [pcm16k.buffer]);
  } catch (err) {
    statusEl.textContent = `Could not decode file: ${err.message}`;
  }
}

fileInput.addEventListener('change', (e) => {
  if (e.target.files && e.target.files[0]) handleAudioFile(e.target.files[0]);
});

outputEl.addEventListener('dragover', (e) => {
  e.preventDefault();
  outputEl.style.borderColor = 'var(--green)';
});
outputEl.addEventListener('dragleave', () => {
  outputEl.style.borderColor = 'var(--line)';
});
outputEl.addEventListener('drop', (e) => {
  e.preventDefault();
  outputEl.style.borderColor = 'var(--line)';
  if (e.dataTransfer.files && e.dataTransfer.files[0]) handleAudioFile(e.dataTransfer.files[0]);
});

clearBtn.addEventListener('click', () => {
  committedText = '';
  partialText = '';
  updateOutput();
});

// Reactive matra wave animation (30 fps only when recording)
let smoothAmp = 0;
function animateWave(ts) {
  const target = recording ? Math.min(1, currentRms * 12) : 0;
  smoothAmp += (target - smoothAmp) * 0.25;
  const w = 480;
  const h = 36;
  const mid = h / 2;
  const t = ts / 1000;
  if (smoothAmp < 0.01) {
    wavePathEl.setAttribute('d', `M0 ${mid} L${w} ${mid}`);
  } else {
    let d = '';
    const N = 64;
    for (let i = 0; i <= N; i++) {
      const u = i / N;
      const x = u * w;
      const env = Math.pow(Math.sin(Math.PI * u), 1.4);
      const y = mid + env * smoothAmp * 14 * (0.6 * Math.sin(x * 0.08 - t * 5) + 0.4 * Math.sin(x * 0.14 + t * 3));
      d += (i ? 'L' : 'M') + x.toFixed(1) + ' ' + y.toFixed(1);
    }
    wavePathEl.setAttribute('d', d);
  }
  requestAnimationFrame(animateWave);
}
requestAnimationFrame(animateWave);

// Theme & language toggles
document.getElementById('langToggle').addEventListener('click', () => {
  lang = lang === 'bn' ? 'en' : 'bn';
  applyI18n();
  updateOutput();
});

document.getElementById('themeToggle').addEventListener('click', () => {
  theme = theme === 'light' ? 'dark' : 'light';
  document.documentElement.dataset.theme = theme;
  applyI18n();
});

document.querySelectorAll('.gallery-tab').forEach((btn) => {
  btn.addEventListener('click', () => {
    activeGallery = btn.dataset.gallery;
    renderGallery();
  });
});

applyI18n();
updateOutput();
