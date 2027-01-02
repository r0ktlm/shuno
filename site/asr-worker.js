// Shuno WebAssembly TinyASR Worker — runs 100% locally in the browser.
const MODELS_BASE = 'https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models';
const CACHE_NAME = 'shuno-tinyasr-models-v10';

const MODEL_FILES = {
  bn: { file: 'bn.tzf.gz', lang: 'bn', label: 'বাংলা (Bengali)' },
  en: { file: 'en-ru-uk.tzf.gz', lang: 'en', label: 'English' },
  hi: { file: 'hi-mr-ur.tzf.gz', lang: 'hi', label: 'हिन्दी (Hindi)' },
  ar: { file: 'ar.tzf.gz', lang: 'ar', label: 'العربية (Arabic)' },
  es: { file: 'es-it-pt.tzf.gz', lang: 'es', label: 'Español' },
  fr: { file: 'fr-de.tzf.gz', lang: 'fr', label: 'Français' },
};

let wasm = null;
let loadedModelKey = null;

async function initWasm() {
  if (wasm) return wasm;
  const resp = await fetch('./shuno_tinyasr.wasm');
  if (!resp.ok) throw new Error(`Could not load shuno_tinyasr.wasm (${resp.status})`);
  const bytes = await resp.arrayBuffer();
  const { instance } = await WebAssembly.instantiate(bytes, {});
  wasm = instance.exports;
  return wasm;
}

function readOutput(exports) {
  const ptr = exports.wasm_output_ptr();
  const len = exports.wasm_output_len();
  const view = new Uint8Array(exports.memory.buffer, ptr, len);
  return new TextDecoder().decode(view);
}

async function gunzip(buffer) {
  const ds = new DecompressionStream('gzip');
  const writer = ds.writable.getWriter();
  writer.write(buffer);
  writer.close();
  const out = await new Response(ds.readable).arrayBuffer();
  return new Uint8Array(out);
}

async function fetchCachedModel(filename, onProgress) {
  const url = `${MODELS_BASE}/${filename}`;
  const cache = 'caches' in self ? await caches.open(CACHE_NAME) : null;
  let resp = cache ? await cache.match(url) : null;

  if (!resp) {
    const netResp = await fetch(url);
    if (!netResp.ok) throw new Error(`Model download failed (${netResp.status}): ${filename}`);

    const total = Number(netResp.headers.get('content-length') || 0);
    const reader = netResp.body.getReader();
    const chunks = [];
    let received = 0;

    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      chunks.push(value);
      received += value.length;
      onProgress(received, total);
    }

    const gz = new Uint8Array(received);
    let offset = 0;
    for (const c of chunks) {
      gz.set(c, offset);
      offset += c.length;
    }

    if (cache) {
      await cache.put(url, new Response(gz, { headers: { 'Content-Type': 'application/gzip' } }));
    }
    return await gunzip(gz);
  }

  onProgress(1, 1);
  const gz = new Uint8Array(await resp.arrayBuffer());
  return await gunzip(gz);
}

async function ensureModelLoaded(modelKey) {
  const exports = await initWasm();
  if (loadedModelKey === modelKey) return exports;

  const spec = MODEL_FILES[modelKey] || MODEL_FILES.bn;

  postMessage({ type: 'status', phase: 'loading', message: `Loading VAD model...`, percent: 5 });
  const vadBytes = await fetchCachedModel('silero_vad.onnx.gz', (got, total) => {
    const pct = total ? Math.round((got / total) * 15) : 10;
    postMessage({ type: 'status', phase: 'loading', message: `Downloading Silero VAD...`, percent: pct });
  });

  const asrBytes = await fetchCachedModel(spec.file, (got, total) => {
    const pct = total ? 15 + Math.round((got / total) * 75) : 50;
    const mb = (got / (1024 * 1024)).toFixed(1);
    const totMb = total ? ` / ${(total / (1024 * 1024)).toFixed(1)} MB` : '';
    postMessage({
      type: 'status',
      phase: 'loading',
      message: `Downloading ${spec.label}: ${mb}${totMb}`,
      percent: pct,
    });
  });

  postMessage({ type: 'status', phase: 'loading', message: `Initializing TinyASR (${spec.label})...`, percent: 94 });

  const asrPtr = exports.wasm_alloc(asrBytes.length);
  new Uint8Array(exports.memory.buffer, asrPtr, asrBytes.length).set(asrBytes);

  const vadPtr = exports.wasm_alloc(vadBytes.length);
  new Uint8Array(exports.memory.buffer, vadPtr, vadBytes.length).set(vadBytes);

  const rc = exports.wasm_load_models(asrPtr, asrBytes.length, vadPtr, vadBytes.length);
  exports.wasm_dealloc(asrPtr, asrBytes.length);
  exports.wasm_dealloc(vadPtr, vadBytes.length);

  if (rc !== 0) {
    throw new Error(`TinyASR load error: ${readOutput(exports)}`);
  }

  loadedModelKey = modelKey;
  postMessage({ type: 'status', phase: 'ready', message: `Ready (${spec.label})`, percent: 100 });
  return exports;
}

self.onmessage = async (ev) => {
  const msg = ev.data;
  try {
    if (msg.type === 'start') {
      const exports = await ensureModelLoaded(msg.modelKey);
      const spec = MODEL_FILES[msg.modelKey] || MODEL_FILES.bn;
      const langBytes = new TextEncoder().encode(spec.lang);
      const langPtr = exports.wasm_alloc(langBytes.length);
      new Uint8Array(exports.memory.buffer, langPtr, langBytes.length).set(langBytes);
      const rc = exports.wasm_session_start(langPtr, langBytes.length);
      exports.wasm_dealloc(langPtr, langBytes.length);
      if (rc !== 0) throw new Error(readOutput(exports));
      postMessage({ type: 'started' });
    } else if (msg.type === 'push') {
      if (!wasm) return;
      const pcm = msg.pcm;
      const byteLen = pcm.length * 4;
      const ptr = wasm.wasm_alloc(byteLen);
      new Float32Array(wasm.memory.buffer, ptr, pcm.length).set(pcm);
      const rc = wasm.wasm_session_push(ptr, pcm.length);
      wasm.wasm_dealloc(ptr, byteLen);
      if (rc === 0) {
        postMessage({ type: 'events', payload: JSON.parse(readOutput(wasm)) });
      }
    } else if (msg.type === 'finish') {
      if (!wasm) return;
      const rc = wasm.wasm_session_finish();
      if (rc === 0) {
        postMessage({ type: 'events', payload: JSON.parse(readOutput(wasm)), final: true });
      }
    } else if (msg.type === 'transcribe_file') {
      const exports = await ensureModelLoaded(msg.modelKey);
      const spec = MODEL_FILES[msg.modelKey] || MODEL_FILES.bn;
      postMessage({ type: 'status', phase: 'working', message: `Transcribing audio locally...`, percent: 50 });

      const langBytes = new TextEncoder().encode(spec.lang);
      const langPtr = exports.wasm_alloc(langBytes.length);
      new Uint8Array(exports.memory.buffer, langPtr, langBytes.length).set(langBytes);

      const pcm = msg.pcm;
      const byteLen = pcm.length * 4;
      const pcmPtr = exports.wasm_alloc(byteLen);
      new Float32Array(exports.memory.buffer, pcmPtr, pcm.length).set(pcm);

      const rc = exports.wasm_transcribe_file(langPtr, langBytes.length, pcmPtr, pcm.length);
      exports.wasm_dealloc(langPtr, langBytes.length);
      exports.wasm_dealloc(pcmPtr, byteLen);

      if (rc !== 0) throw new Error(readOutput(exports));
      const text = readOutput(exports);
      postMessage({ type: 'file_result', text });
      postMessage({ type: 'status', phase: 'ready', message: `Done`, percent: 100 });
    }
  } catch (err) {
    postMessage({ type: 'error', message: err.message || String(err) });
  }
};
