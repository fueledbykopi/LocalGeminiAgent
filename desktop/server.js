'use strict';

const http = require('http');
const fs = require('fs');
const path = require('path');
const os = require('os');
const { spawn, execFile } = require('child_process');
const { URL } = require('url');

const PORT = parseInt(process.env.LG_PORT || '8787', 10);
const LLAMA_PORT = parseInt(process.env.LG_LLAMA_PORT || '11434', 10);

const ROOT_DIR = __dirname;
const PUBLIC_DIR = path.join(ROOT_DIR, 'public');
const MODELS_DIR = path.join(ROOT_DIR, 'models');
const BIN_DIR = path.join(ROOT_DIR, 'bin');
const WORKSPACE_DIR = path.join(ROOT_DIR, 'workspace');
const DATA_DIR = path.join(ROOT_DIR, 'data');

for (const d of [PUBLIC_DIR, MODELS_DIR, BIN_DIR, WORKSPACE_DIR, DATA_DIR]) {
  fs.mkdirSync(d, { recursive: true });
}

const SETTINGS_FILE = path.join(DATA_DIR, 'settings.json');
const SESSIONS_FILE = path.join(DATA_DIR, 'sessions.json');

// Curated ultra-efficient GGUF models (tuned for 4GB-8GB RAM laptops & LAN serving to Oppo A38)
const MODEL_CATALOG = [
  {
    id: 'qwen3-0.6b',
    name: 'Qwen3 0.6B (Q4_K_M) — Ultra-Ringan Reasoning',
    shortName: 'Qwen3 0.6B',
    fileName: 'Qwen3-0.6B-Q4_K_M.gguf',
    sizeLabel: '~397 MB',
    ramNeededLabel: '~0.7 GB RAM',
    recommendedFor4Gb: true,
    supportsNativeThinking: true,
    description: 'Paling kencang & adem untuk laptop RAM 4GB (AMD A9 / 2-core). Mendukung Reasoning ON/OFF (/think).',
    downloadUrl: 'https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf',
    fallbackUrls: [],
    expectedMinBytes: 300_000_000
  },
  {
    id: 'llama32-1b',
    name: 'Llama 3.2 1B Instruct (Q4_K_M)',
    shortName: 'Llama 3.2 1B',
    fileName: 'Llama-3.2-1B-Instruct-Q4_K_M.gguf',
    sizeLabel: '~770 MB',
    ramNeededLabel: '~1.1 GB RAM',
    recommendedFor4Gb: true,
    supportsNativeThinking: false,
    description: 'Ringan, respons cepat untuk chat harian & web search di RAM 4GB.',
    downloadUrl: 'https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf',
    fallbackUrls: [],
    expectedMinBytes: 650_000_000
  },
  {
    id: 'qwen3-1.7b',
    name: 'Qwen3 1.7B (Q4_K_M) — Reasoning Seimbang',
    shortName: 'Qwen3 1.7B',
    fileName: 'Qwen3-1.7B-Q4_K_M.gguf',
    sizeLabel: '~1.06 GB',
    ramNeededLabel: '~1.4 GB RAM',
    recommendedFor4Gb: true,
    supportsNativeThinking: true,
    description: 'Kualitas Bahasa Indonesia & reasoning jauh lebih pintar, tetap muat di RAM 4GB (tutup browser berat).',
    downloadUrl: 'https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf',
    fallbackUrls: [],
    expectedMinBytes: 900_000_000
  },
  {
    id: 'qwen25-coder-1.5b',
    name: 'Qwen2.5-Coder 1.5B Instruct (Q4_K_M)',
    shortName: 'Qwen2.5-Coder 1.5B',
    fileName: 'qwen2.5-coder-1.5b-instruct-q4_k_m.gguf',
    sizeLabel: '~1.06 GB',
    ramNeededLabel: '~1.4 GB RAM',
    recommendedFor4Gb: true,
    supportsNativeThinking: false,
    description: 'Spesialis coding & tool-calling agent di laptop RAM 4GB.',
    downloadUrl: 'https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf',
    fallbackUrls: [],
    expectedMinBytes: 900_000_000
  },
  {
    id: 'deepseek-r1-1.5b',
    name: 'DeepSeek-R1 Distill Qwen 1.5B (Q4_K_M)',
    shortName: 'DeepSeek-R1 1.5B',
    fileName: 'DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf',
    sizeLabel: '~1.06 GB',
    ramNeededLabel: '~1.4 GB RAM',
    recommendedFor4Gb: true,
    supportsNativeThinking: true,
    description: 'Spesialis Deep Reasoning (<think>) untuk logika & matematika.',
    downloadUrl: 'https://huggingface.co/bartowski/DeepSeek-R1-Distill-Qwen-1.5B-GGUF/resolve/main/DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf',
    fallbackUrls: [
      'https://huggingface.co/unsloth/DeepSeek-R1-Distill-Qwen-1.5B-GGUF/resolve/main/DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf'
    ],
    expectedMinBytes: 900_000_000
  },
  {
    id: 'gemma2-2b',
    name: 'Gemma 2 2B Instruct (Q4_K_M)',
    shortName: 'Gemma 2 2B',
    fileName: 'gemma-2-2b-it-Q4_K_M.gguf',
    sizeLabel: '~1.63 GB',
    ramNeededLabel: '~2.0 GB RAM',
    recommendedFor4Gb: false,
    supportsNativeThinking: false,
    description: 'Kualitas Bahasa Indonesia sangat baik (disarankan RAM 6GB+ atau tutup semua app lain).',
    downloadUrl: 'https://huggingface.co/bartowski/gemma-2-2b-it-GGUF/resolve/main/gemma-2-2b-it-Q4_K_M.gguf',
    fallbackUrls: [],
    expectedMinBytes: 1_400_000_000
  }
];

const DEFAULT_SETTINGS = {
  inferenceMode: 'local', // 'local' | 'hybrid'
  activeModelPath: '',
  contextSize: 2048,
  cpuThreads: Math.max(1, Math.min(os.cpus().length, 4)),
  kvCacheQuant8: true,
  reasoningLevel: 'medium', // 'off' | 'low' | 'medium' | 'high'
  showReasoningBox: true,
  temperature: 0.6,
  maxOutputTokens: 1024,
  webSearchEnabled: true,
  hfToken: '',
  remoteBaseUrl: 'https://api.groq.com/openai/v1',
  remoteApiKey: '',
  remoteModelName: 'qwen/qwen3-32b'
};

function loadJson(file, fallback) {
  try {
    if (fs.existsSync(file)) {
      return Object.assign(Array.isArray(fallback) ? [] : {}, fallback, JSON.parse(fs.readFileSync(file, 'utf8')));
    }
  } catch (_) {}
  return Array.isArray(fallback) ? [...fallback] : { ...fallback };
}

function saveJson(file, data) {
  const tmp = `${file}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify(data, null, 2), 'utf8');
  fs.renameSync(tmp, file);
}

let settings = loadJson(SETTINGS_FILE, DEFAULT_SETTINGS);
let sessionsStore = (() => {
  try {
    if (fs.existsSync(SESSIONS_FILE)) {
      const parsed = JSON.parse(fs.readFileSync(SESSIONS_FILE, 'utf8'));
      if (Array.isArray(parsed)) return parsed;
    }
  } catch (_) {}
  return [];
})();

function saveSettings() {
  saveJson(SETTINGS_FILE, settings);
}

function saveSessions() {
  saveJson(SESSIONS_FILE, sessionsStore);
}

function ensureAtLeastOneSession() {
  if (sessionsStore.length === 0) {
    sessionsStore.push({
      id: String(Date.now()),
      title: 'Chat Baru',
      updatedAt: Date.now(),
      messages: []
    });
    saveSessions();
  }
}
ensureAtLeastOneSession();

// ---------------- Llama Server Process Lifecycle ----------------
let llamaProc = null;
let llamaRunningModelPath = '';
let llamaStatus = 'stopped'; // 'stopped' | 'starting' | 'running' | 'error'
let llamaLastLog = '';
let engineInstallState = { status: 'idle', progress: 0, message: '' };
let activeChatAbort = null;

function findLlamaServerExe() {
  const direct = path.join(BIN_DIR, 'llama-server.exe');
  if (fs.existsSync(direct)) return direct;
  // Also search 1 level deep in case zip had a subfolder
  try {
    for (const entry of fs.readdirSync(BIN_DIR, { withFileTypes: true })) {
      if (entry.isDirectory()) {
        const nested = path.join(BIN_DIR, entry.name, 'llama-server.exe');
        if (fs.existsSync(nested)) return nested;
      }
    }
  } catch (_) {}
  return null;
}

function getLanIps() {
  const ips = [];
  const nets = os.networkInterfaces();
  for (const name of Object.keys(nets)) {
    for (const net of nets[name] || []) {
      if (net.family === 'IPv4' && !net.internal && !net.address.startsWith('169.254.')) {
        ips.push(net.address);
      }
    }
  }
  return ips;
}

function isValidGgufFile(filePath) {
  try {
    if (!fs.existsSync(filePath)) return false;
    const stat = fs.statSync(filePath);
    if (stat.size < 64) return false;
    const fd = fs.openSync(filePath, 'r');
    const buf = Buffer.alloc(4);
    const read = fs.readSync(fd, buf, 0, 4, 0);
    fs.closeSync(fd);
    return read === 4 && buf.toString('ascii') === 'GGUF';
  } catch (_) {
    return false;
  }
}

function getModelDisplayName(modelPath) {
  if (!modelPath) return '';
  const base = path.basename(modelPath);
  const found = MODEL_CATALOG.find(m => m.fileName.toLowerCase() === base.toLowerCase());
  return found ? found.shortName : path.basename(modelPath, path.extname(modelPath)).slice(0, 28);
}

function stopLlamaServer() {
  return new Promise((resolve) => {
    if (!llamaProc) {
      llamaRunningModelPath = '';
      llamaStatus = 'stopped';
      resolve();
      return;
    }
    const proc = llamaProc;
    const pid = proc.pid;
    llamaProc = null;
    llamaRunningModelPath = '';
    llamaStatus = 'stopped';

    let settled = false;
    const done = () => {
      if (!settled) {
        settled = true;
        resolve();
      }
    };
    proc.once('exit', done);
    try {
      proc.kill('SIGTERM');
    } catch (_) {}

    if (process.platform === 'win32' && pid) {
      setTimeout(() => {
        if (!settled) {
          execFile('taskkill', ['/PID', String(pid), '/T', '/F'], () => done());
        }
      }, 600);
    } else {
      setTimeout(done, 1200);
    }
  });
}

async function waitForLlamaHealth(timeoutMs = 90000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    if (!llamaProc || llamaStatus === 'stopped') return false;
    try {
      const resp = await fetch(`http://127.0.0.1:${LLAMA_PORT}/health`, { signal: AbortSignal.timeout(1500) });
      if (resp.ok) return true;
    } catch (_) {}
    await new Promise(r => setTimeout(r, 450));
  }
  return false;
}

async function startLlamaServer(modelPath) {
  const exe = findLlamaServerExe();
  if (!exe) {
    throw new Error('Engine llama-server.exe belum terpasang. Klik "Pasang Engine Windows" di Model Manager terlebih dahulu.');
  }
  if (!modelPath || !fs.existsSync(modelPath)) {
    throw new Error('File model GGUF belum dipilih atau belum diunduh.');
  }
  if (!isValidGgufFile(modelPath)) {
    throw new Error('File model bukan GGUF valid.');
  }

  // Always stop existing process before starting a new one so 3.4GB RAM never overflows!
  if (llamaProc) {
    await stopLlamaServer();
  }

  const threads = Math.max(1, Math.min(parseInt(settings.cpuThreads, 10) || os.cpus().length, os.cpus().length));
  const ctx = Math.max(512, Math.min(parseInt(settings.contextSize, 10) || 2048, 4096));
  const args = [
    '-m', modelPath,
    '--host', '0.0.0.0',
    '--port', String(LLAMA_PORT),
    '-t', String(threads),
    '-c', String(ctx),
    '-b', '256',
    '-ub', '128',
    '--cache-reuse', '256',
    '-fa', 'on',
    '--alias', getModelDisplayName(modelPath)
  ];
  if (settings.kvCacheQuant8) {
    args.push('-ctk', 'q8_0', '-ctv', 'q8_0');
  }

  llamaStatus = 'starting';
  llamaRunningModelPath = modelPath;
  llamaLastLog = `Memuat ${path.basename(modelPath)} (threads=${threads}, ctx=${ctx}, kvQ8=${settings.kvCacheQuant8})...`;

  const child = spawn(exe, args, {
    cwd: path.dirname(exe),
    windowsHide: true,
    stdio: ['ignore', 'pipe', 'pipe']
  });
  llamaProc = child;

  const appendLog = (chunk) => {
    const line = chunk.toString('utf8').trim();
    if (line) llamaLastLog = line.slice(-260);
  };
  child.stdout.on('data', appendLog);
  child.stderr.on('data', appendLog);
  child.on('exit', (code) => {
    if (llamaProc === child) {
      llamaProc = null;
      llamaRunningModelPath = '';
      llamaStatus = code === 0 ? 'stopped' : 'error';
      if (code !== 0) llamaLastLog = `llama-server berhenti (exit code ${code}): ${llamaLastLog}`;
    }
  });

  const healthy = await waitForLlamaHealth(90000);
  if (!healthy) {
    await stopLlamaServer();
    llamaStatus = 'error';
    throw new Error(`llama-server gagal siap dalam batas waktu. Log terakhir: ${llamaLastLog}`);
  }
  llamaStatus = 'running';
  return true;
}

// ---------------- 1-Click Official Windows llama-server.exe Installer ----------------
async function installLlamaEngine() {
  if (engineInstallState.status === 'installing') return;
  engineInstallState = { status: 'installing', progress: 5, message: 'Mencari rilis terbaru llama.cpp Windows x64 CPU...' };
  try {
    const relRes = await fetch('https://api.github.com/repos/ggml-org/llama.cpp/releases?per_page=10', {
      headers: { 'User-Agent': 'LocalGeminiAgent-Desktop/2.1' }
    });
    if (!relRes.ok) throw new Error(`GitHub API HTTP ${relRes.status}`);
    const releases = await relRes.json();
    let asset = null;
    let tag = '';
    for (const r of releases) {
      const found = (r.assets || []).find(a => /win-cpu-x64\.zip$/i.test(a.name));
      if (found) {
        asset = found;
        tag = r.tag_name;
        break;
      }
    }
    if (!asset) throw new Error('Asset win-cpu-x64.zip tidak ditemukan di rilis terbaru llama.cpp.');

    engineInstallState = { status: 'installing', progress: 15, message: `Mengunduh ${asset.name} (${(asset.size / 1048576).toFixed(1)} MB)...` };
    const zipPath = path.join(BIN_DIR, 'llama-win-cpu-x64.zip');
    const dlRes = await fetch(asset.browser_download_url, {
      headers: { 'User-Agent': 'LocalGeminiAgent-Desktop/2.1' },
      redirect: 'follow'
    });
    if (!dlRes.ok || !dlRes.body) throw new Error(`Gagal download engine (HTTP ${dlRes.status})`);

    const total = parseInt(dlRes.headers.get('content-length') || String(asset.size || 0), 10);
    let received = 0;
    const ws = fs.createWriteStream(zipPath);
    for await (const chunk of dlRes.body) {
      ws.write(chunk);
      received += chunk.length;
      if (total > 0) {
        const pct = 15 + Math.round((received / total) * 65);
        engineInstallState = {
          status: 'installing',
          progress: pct,
          message: `Mengunduh ${asset.name} (${(received / 1048576).toFixed(1)} / ${(total / 1048576).toFixed(1)} MB)...`
        };
      }
    }
    await new Promise((resolve, reject) => { ws.end(resolve); ws.on('error', reject); });

    engineInstallState = { status: 'installing', progress: 85, message: 'Mengekstrak llama-server.exe...' };
    await new Promise((resolve, reject) => {
      execFile('powershell.exe', [
        '-NoProfile', '-Command',
        `Expand-Archive -Path '${zipPath.replace(/'/g, "''")}' -DestinationPath '${BIN_DIR.replace(/'/g, "''")}' -Force`
      ], (err, _out, stderr) => {
        if (err) reject(new Error(stderr || err.message));
        else resolve();
      });
    });

    try { fs.unlinkSync(zipPath); } catch (_) {}
    const exe = findLlamaServerExe();
    if (!exe) throw new Error('Ekstraksi selesai tetapi llama-server.exe tidak ditemukan.');

    engineInstallState = { status: 'done', progress: 100, message: `Engine llama.cpp (${tag}) siap digunakan!` };
  } catch (err) {
    engineInstallState = { status: 'error', progress: 0, message: `Gagal pasang engine: ${err.message}` };
  }
}

// ---------------- Resumable GGUF Downloader with Auto-Mirror ----------------
const downloads = new Map(); // id -> { status, downloadedBytes, totalBytes, speedBps, etaSec, sourceLabel, error, controller }
const customSpecs = new Map();

function getSpecById(id) {
  return MODEL_CATALOG.find(m => m.id === id) || customSpecs.get(id) || null;
}

function buildCandidateUrls(spec) {
  const urls = [];
  const add = (u) => {
    if (!u || urls.includes(u)) return;
    urls.push(u);
    if (u.startsWith('https://huggingface.co/')) {
      const mirror = u.replace('https://huggingface.co/', 'https://hf-mirror.com/');
      if (!urls.includes(mirror)) urls.push(mirror);
    }
  };
  add(spec.downloadUrl);
  for (const fb of (spec.fallbackUrls || [])) add(fb);
  return urls;
}

async function runModelDownload(spec) {
  const targetFile = path.join(MODELS_DIR, spec.fileName);
  const partFile = path.join(MODELS_DIR, `${spec.fileName}.part`);
  const candidates = buildCandidateUrls(spec);
  const controller = new AbortController();

  const state = {
    modelId: spec.id,
    modelName: spec.name,
    fileName: spec.fileName,
    status: 'connecting',
    downloadedBytes: fs.existsSync(partFile) ? fs.statSync(partFile).size : 0,
    totalBytes: 0,
    speedBps: 0,
    etaSec: -1,
    sourceLabel: '',
    error: '',
    controller,
    stoppedAction: null
  };
  downloads.set(spec.id, state);

  let lastError = 'Gagal mengunduh model.';

  for (let mIdx = 0; mIdx < candidates.length; mIdx++) {
    if (state.stoppedAction) break;
    const url = candidates[mIdx];
    const sourceLabel = url.includes('hf-mirror.com')
      ? `Mirror #${mIdx + 1} (hf-mirror)`
      : `Source #${mIdx + 1} (HuggingFace)`;

    for (let attempt = 1; attempt <= 2; attempt++) {
      if (state.stoppedAction) break;
      const existingBytes = fs.existsSync(partFile) ? fs.statSync(partFile).size : 0;
      state.status = 'connecting';
      state.sourceLabel = `${sourceLabel} (coba #${attempt})`;
      state.downloadedBytes = existingBytes;

      try {
        const headers = { 'User-Agent': 'LocalGeminiAgent-Desktop/2.1', 'Accept': '*/*' };
        if (settings.hfToken && (url.includes('huggingface.co') || url.includes('hf-mirror.com'))) {
          headers['Authorization'] = `Bearer ${settings.hfToken}`;
        }
        if (existingBytes > 0) {
          headers['Range'] = `bytes=${existingBytes}-`;
        }

        const resp = await fetch(url, { headers, redirect: 'follow', signal: controller.signal });
        if (resp.status === 416) {
          if (isValidGgufFile(partFile)) {
            if (fs.existsSync(targetFile)) fs.unlinkSync(targetFile);
            fs.renameSync(partFile, targetFile);
            finalizeDownloadSuccess(spec, targetFile, state, sourceLabel);
            return;
          }
          try { fs.unlinkSync(partFile); } catch (_) {}
          continue;
        }
        if ([401, 403, 404, 410].includes(resp.status)) {
          lastError = `HTTP ${resp.status} dari ${sourceLabel}`;
          break; // switch mirror immediately
        }
        if (!resp.ok && resp.status !== 206) {
          lastError = `HTTP ${resp.status} dari ${sourceLabel}`;
          continue;
        }

        const isResumed = resp.status === 206 && existingBytes > 0;
        const contentLen = parseInt(resp.headers.get('content-length') || '0', 10);
        const totalBytes = contentLen > 0 ? (isResumed ? existingBytes + contentLen : contentLen) : 0;
        if (!isResumed && fs.existsSync(partFile)) fs.unlinkSync(partFile);

        let downloaded = isResumed ? existingBytes : 0;
        state.status = 'downloading';
        state.totalBytes = totalBytes;
        state.downloadedBytes = downloaded;

        let lastTickTime = Date.now();
        let lastTickBytes = downloaded;
        let smoothSpeed = 0;

        const ws = fs.createWriteStream(partFile, { flags: isResumed ? 'a' : 'w' });
        try {
          for await (const chunk of resp.body) {
            if (state.stoppedAction) break;
            ws.write(chunk);
            downloaded += chunk.length;
            const now = Date.now();
            if (now - lastTickTime >= 350) {
              const dtSec = (now - lastTickTime) / 1000;
              const instSpeed = (downloaded - lastTickBytes) / Math.max(dtSec, 0.05);
              smoothSpeed = smoothSpeed === 0 ? instSpeed : smoothSpeed * 0.7 + instSpeed * 0.3;
              state.downloadedBytes = downloaded;
              state.speedBps = Math.round(smoothSpeed);
              state.etaSec = totalBytes > downloaded && smoothSpeed > 1000
                ? Math.round((totalBytes - downloaded) / smoothSpeed)
                : -1;
              lastTickTime = now;
              lastTickBytes = downloaded;
            }
          }
        } finally {
          await new Promise(r => ws.end(r));
        }

        if (state.stoppedAction) break;

        state.status = 'verifying';
        state.downloadedBytes = fs.existsSync(partFile) ? fs.statSync(partFile).size : downloaded;

        if (!isValidGgufFile(partFile) || state.downloadedBytes < Math.min(spec.expectedMinBytes || 1_000_000, 1_000_000)) {
          try { fs.unlinkSync(partFile); } catch (_) {}
          lastError = `File dari ${sourceLabel} rusak/bukan GGUF valid.`;
          break; // try next mirror
        }

        if (fs.existsSync(targetFile)) fs.unlinkSync(targetFile);
        fs.renameSync(partFile, targetFile);
        finalizeDownloadSuccess(spec, targetFile, state, sourceLabel);
        return;
      } catch (err) {
        if (state.stoppedAction || err.name === 'AbortError') break;
        lastError = `${sourceLabel}: ${err.message}`;
        await new Promise(r => setTimeout(r, 1500));
      }
    }
  }

  if (state.stoppedAction === 'pause') {
    state.status = 'paused';
    state.speedBps = 0;
    state.etaSec = -1;
  } else if (state.stoppedAction === 'cancel') {
    try { if (fs.existsSync(partFile)) fs.unlinkSync(partFile); } catch (_) {}
    downloads.delete(spec.id);
  } else {
    state.status = 'failed';
    state.error = lastError;
    state.speedBps = 0;
  }
}

function finalizeDownloadSuccess(spec, targetFile, state, sourceLabel) {
  const size = fs.statSync(targetFile).size;
  state.status = 'completed';
  state.downloadedBytes = size;
  state.totalBytes = size;
  state.speedBps = 0;
  state.etaSec = 0;
  state.sourceLabel = sourceLabel;
  if (!settings.activeModelPath || !fs.existsSync(settings.activeModelPath)) {
    settings.activeModelPath = targetFile;
    saveSettings();
  }
}

function listAllModels() {
  const known = new Set();
  const items = MODEL_CATALOG.map(spec => {
    known.add(spec.fileName.toLowerCase());
    const fullPath = path.join(MODELS_DIR, spec.fileName);
    const partPath = path.join(MODELS_DIR, `${spec.fileName}.part`);
    const downloaded = fs.existsSync(fullPath) && fs.statSync(fullPath).size > 1_000_000;
    const dl = downloads.get(spec.id);
    return {
      ...spec,
      fullPath,
      downloaded,
      fileSize: downloaded ? fs.statSync(fullPath).size : 0,
      partialBytes: fs.existsSync(partPath) ? fs.statSync(partPath).size : 0,
      isSelected: settings.activeModelPath === fullPath,
      isRunning: llamaStatus === 'running' && llamaRunningModelPath === fullPath,
      downloadState: dl ? {
        status: dl.status,
        downloadedBytes: dl.downloadedBytes,
        totalBytes: dl.totalBytes,
        speedBps: dl.speedBps,
        etaSec: dl.etaSec,
        sourceLabel: dl.sourceLabel,
        error: dl.error
      } : null
    };
  });

  // Also include any custom / manually dropped .gguf files in desktop/models/
  try {
    for (const f of fs.readdirSync(MODELS_DIR)) {
      if (!f.toLowerCase().endsWith('.gguf') || known.has(f.toLowerCase())) continue;
      const fullPath = path.join(MODELS_DIR, f);
      const stat = fs.statSync(fullPath);
      if (!stat.isFile() || stat.size < 1_000_000) continue;
      items.push({
        id: `custom_${f}`,
        name: f,
        shortName: path.basename(f, '.gguf').slice(0, 24),
        fileName: f,
        sizeLabel: `${(stat.size / 1048576).toFixed(0)} MB`,
        ramNeededLabel: 'File lokal',
        recommendedFor4Gb: stat.size < 1_500_000_000,
        supportsNativeThinking: /qwen3|deepseek-r1|r1-distill|qwq/i.test(f),
        description: 'Model GGUF lokal / kustom di folder desktop/models.',
        fullPath,
        downloaded: true,
        fileSize: stat.size,
        partialBytes: 0,
        isCustom: true,
        isSelected: settings.activeModelPath === fullPath,
        isRunning: llamaStatus === 'running' && llamaRunningModelPath === fullPath,
        downloadState: null
      });
    }
  } catch (_) {}

  // Sort: running first -> downloaded -> recommended for 4GB
  items.sort((a, b) => Number(b.isRunning) - Number(a.isRunning) || Number(b.downloaded) - Number(a.downloaded) || Number(b.recommendedFor4Gb) - Number(a.recommendedFor4Gb));
  return items;
}

// ---------------- Agent Tools (Safe Workspace + Web Search) ----------------
function resolveWorkspacePath(relPath) {
  const clean = (relPath || '').replace(/^[/\\]+/, '');
  const full = path.resolve(WORKSPACE_DIR, clean);
  if (!full.startsWith(WORKSPACE_DIR)) throw new Error('Akses path di luar workspace ditolak.');
  return full;
}

async function runTool(name, args = {}) {
  try {
    switch (name) {
      case 'web_search': {
        if (!settings.webSearchEnabled) return 'Web search sedang dimatikan di Pengaturan.';
        const q = String(args.query || '').trim();
        if (!q) return 'Query kosong.';
        const res = await fetch(`https://html.duckduckgo.com/html/?q=${encodeURIComponent(q)}`, {
          headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36' },
          signal: AbortSignal.timeout(12000)
        });
        const html = await res.text();
        const matches = [...html.matchAll(/class="result__a"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)<\/a>[\s\S]*?class="result__snippet"[^>]*>([\s\S]*?)<\/(?:a|div)>/g)];
        if (matches.length === 0) return `Tidak ada hasil ditemukan untuk: ${q}`;
        return matches.slice(0, 5).map((m, i) => {
          const title = m[2].replace(/<[^>]+>/g, '').trim();
          const snippet = m[3].replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();
          return `${i + 1}. ${title}\n   ${snippet}`;
        }).join('\n\n');
      }
      case 'fetch_url': {
        let u = String(args.url || '').trim();
        if (!u) return 'URL kosong.';
        if (!/^https?:\/\//i.test(u)) u = `https://${u}`;
        const res = await fetch(u, {
          headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)' },
          signal: AbortSignal.timeout(12000)
        });
        const raw = await res.text();
        const text = raw
          .replace(/<script[\s\S]*?<\/script>/gi, ' ')
          .replace(/<style[\s\S]*?<\/style>/gi, ' ')
          .replace(/<[^>]+>/g, ' ')
          .replace(/\s+/g, ' ')
          .trim();
        return text.slice(0, 2800) + (text.length > 2800 ? '... [truncated]' : '');
      }
      case 'list_files': {
        const dir = resolveWorkspacePath(args.path || '');
        if (!fs.existsSync(dir)) return 'Folder tidak ditemukan.';
        const entries = fs.readdirSync(dir, { withFileTypes: true });
        if (entries.length === 0) return '(workspace kosong)';
        return entries.map(e => `${e.isDirectory() ? '[DIR]' : '[FILE]'} ${e.name}`).join('\n');
      }
      case 'read_file': {
        const p = resolveWorkspacePath(args.path);
        if (!fs.existsSync(p)) return `File tidak ditemukan: ${args.path}`;
        return fs.readFileSync(p, 'utf8').slice(0, 6000);
      }
      case 'write_file': {
        const p = resolveWorkspacePath(args.path);
        fs.mkdirSync(path.dirname(p), { recursive: true });
        fs.writeFileSync(p, String(args.content ?? ''), 'utf8');
        return `File disimpan: ${args.path}`;
      }
      case 'edit_file': {
        const p = resolveWorkspacePath(args.path);
        if (!fs.existsSync(p)) return `File tidak ditemukan: ${args.path}`;
        const cur = fs.readFileSync(p, 'utf8');
        const target = String(args.target || '');
        if (!target || !cur.includes(target)) return 'Teks target tidak ditemukan di file.';
        fs.writeFileSync(p, cur.replace(target, String(args.replacement ?? '')), 'utf8');
        return `File berhasil diedit: ${args.path}`;
      }
      case 'delete_file': {
        const p = resolveWorkspacePath(args.path);
        if (fs.existsSync(p)) fs.unlinkSync(p);
        return `File dihapus: ${args.path}`;
      }
      case 'run_shell': {
        const cmd = String(args.command || '').trim();
        if (!cmd) return 'Perintah kosong.';
        return await new Promise((resolve) => {
          execFile('powershell.exe', ['-NoProfile', '-Command', cmd], {
            cwd: WORKSPACE_DIR,
            timeout: 15000,
            maxBuffer: 512 * 1024
          }, (err, stdout, stderr) => {
            const out = `${stdout || ''}${stderr ? '\n' + stderr : ''}`.trim();
            resolve((out || (err ? err.message : '(selesai tanpa output)')).slice(0, 3000));
          });
        });
      }
      default:
        return `Tool tidak dikenal: ${name}`;
    }
  } catch (err) {
    return `Tool error (${name}): ${err.message}`;
  }
}

// ---------------- Reasoning Parser & Prompt Builder ----------------
function parseReasoning(raw) {
  if (!raw) return { reasoning: '', answer: '', isThinking: false };
  let think = '';
  let answer = '';
  let idx = 0;
  let isThinking = false;

  while (idx < raw.length) {
    const t1 = raw.indexOf('<think>', idx);
    const t2 = raw.indexOf('<thought>', idx);
    let openPos = -1, openTag = '', closeTag = '';
    if (t1 !== -1 && (t2 === -1 || t1 < t2)) {
      openPos = t1; openTag = '<think>'; closeTag = '</think>';
    } else if (t2 !== -1) {
      openPos = t2; openTag = '<thought>'; closeTag = '</thought>';
    }
    if (openPos === -1) {
      answer += raw.slice(idx);
      break;
    }
    answer += raw.slice(idx, openPos);
    const start = openPos + openTag.length;
    const closePos = raw.indexOf(closeTag, start);
    if (closePos === -1) {
      think += (think ? '\n\n' : '') + raw.slice(start).trim();
      isThinking = true;
      break;
    } else {
      think += (think ? '\n\n' : '') + raw.slice(start, closePos).trim();
      idx = closePos + closeTag.length;
    }
  }
  return {
    reasoning: think.trim(),
    answer: answer.replace(/<\/think>|<\/thought>/g, '').trim(),
    isThinking
  };
}

function buildSystemPrompt(mode, reasoningLevel) {
  const modeGuide = mode === 'coding'
    ? 'Fokus pada tugas coding: baca file workspace sebelum mengedit, tulis kode bersih dan siap jalan.'
    : 'Jawab dalam bahasa user secara ringkas, akurat, dan terstruktur.';
  const reasonGuide = {
    off: 'Mode Cepat: Langsung berikan jawaban akhir tanpa blok <think>.',
    low: 'Mode Reasoning Low: Pikirkan singkat (2-4 poin) dalam <think>...</think> sebelum jawaban akhir.',
    medium: 'Mode Reasoning Medium: Analisis langkah demi langkah dalam <think>...</think>, lalu berikan jawaban akhir rapi di luar tag.',
    high: 'Mode Deep Reasoning High: Analisis mendalam & verifikasi logika dalam <think>...</think> sebelum jawaban akhir.'
  }[reasoningLevel] || '';

  return `Kamu adalah LocalGemini Agent Desktop, asisten AI dan coding agent lokal di Windows.
${modeGuide}
${reasonGuide}

Jika membutuhkan tool, keluarkan HANYA satu blok di luar <think>:
<tool>{"name":"NAMA_TOOL","args":{...}}</tool>

Daftar tools:
- web_search: {"query":"..."}
- fetch_url: {"url":"..."}
- list_files: {"path":""}
- read_file: {"path":"file.txt"}
- write_file: {"path":"file.txt","content":"..."}
- edit_file: {"path":"file.txt","target":"...","replacement":"..."}
- delete_file: {"path":"file.txt"}
- run_shell: {"command":"..."}

Jika tidak perlu tool, langsung jawab user tanpa tag <tool>.`;
}

async function streamLlmTurn(messages, reasoningLevel, onChunk, signal) {
  const isHybrid = settings.inferenceMode === 'hybrid';
  const baseUrl = isHybrid ? settings.remoteBaseUrl.replace(/\/+$/, '') : `http://127.0.0.1:${LLAMA_PORT}/v1`;
  const model = isHybrid ? settings.remoteModelName : (getModelDisplayName(llamaRunningModelPath) || 'local-model');

  // Soft-switch Qwen3 /think or /no_think on last user message for local Qwen3 models
  const isQwen3 = !isHybrid && /qwen3/i.test(path.basename(llamaRunningModelPath || ''));
  const finalMessages = messages.map((m, idx) => {
    if (isQwen3 && m.role === 'user' && idx === messages.length - 1) {
      const dir = reasoningLevel === 'off' ? ' /no_think' : ' /think';
      return { role: m.role, content: m.content.endsWith(dir) ? m.content : m.content + dir };
    }
    return m;
  });

  const thinkBudget = { off: 0, low: 256, medium: 512, high: 1024 }[reasoningLevel] ?? 512;
  const maxTokens = Math.min(4096, (parseInt(settings.maxOutputTokens, 10) || 1024) + thinkBudget);

  const payload = {
    model,
    messages: finalMessages,
    temperature: Number(settings.temperature) || 0.6,
    max_tokens: maxTokens,
    stream: true
  };
  if (isHybrid && reasoningLevel !== 'off') {
    payload.reasoning_effort = reasoningLevel;
  }

  const headers = { 'Content-Type': 'application/json' };
  if (isHybrid && settings.remoteApiKey) {
    headers['Authorization'] = `Bearer ${settings.remoteApiKey}`;
  }

  let resp = await fetch(`${baseUrl}/chat/completions`, {
    method: 'POST',
    headers,
    body: JSON.stringify(payload),
    signal
  });

  // Fallback without reasoning_effort if strict API rejects it with HTTP 400
  if (resp.status === 400 && payload.reasoning_effort) {
    delete payload.reasoning_effort;
    resp = await fetch(`${baseUrl}/chat/completions`, {
      method: 'POST',
      headers,
      body: JSON.stringify(payload),
      signal
    });
  }

  if (!resp.ok || !resp.body) {
    const errText = await resp.text().catch(() => '');
    throw new Error(`HTTP ${resp.status}: ${errText.slice(0, 260)}`);
  }

  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let fullText = '';
  let inApiReason = false;

  for await (const chunk of resp.body) {
    buffer += decoder.decode(chunk, { stream: true });
    let nl;
    while ((nl = buffer.indexOf('\n')) !== -1) {
      const line = buffer.slice(0, nl).trim();
      buffer = buffer.slice(nl + 1);
      if (!line.startsWith('data:')) continue;
      const dataStr = line.slice(5).trim();
      if (dataStr === '[DONE]') break;
      try {
        const json = JSON.parse(dataStr);
        const delta = json.choices?.[0]?.delta;
        if (!delta) continue;
        const rChunk = delta.reasoning_content || delta.reasoning || '';
        if (rChunk) {
          if (!inApiReason) {
            inApiReason = true;
            fullText += '<think>';
            onChunk('<think>');
          }
          fullText += rChunk;
          onChunk(rChunk);
        }
        const cChunk = delta.content || '';
        if (cChunk) {
          if (inApiReason) {
            inApiReason = false;
            fullText += '</think>\n';
            onChunk('</think>\n');
          }
          fullText += cChunk;
          onChunk(cChunk);
        }
      } catch (_) {}
    }
  }
  if (inApiReason) {
    fullText += '</think>\n';
    onChunk('</think>\n');
  }
  return fullText;
}

// ---------------- HTTP Server & OpenAI LAN Proxy ----------------
function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on('data', c => chunks.push(c));
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function sendJson(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Access-Control-Allow-Origin': '*'
  });
  res.end(body);
}

function proxyToLlama(req, res) {
  if (llamaStatus !== 'running') {
    sendJson(res, 503, { error: { message: 'Local llama-server di laptop belum dijalankan. Klik Start/Pilih Model di LocalGemini Desktop.' } });
    return;
  }
  const proxyReq = http.request({
    hostname: '127.0.0.1',
    port: LLAMA_PORT,
    path: req.url,
    method: req.method,
    headers: { ...req.headers, host: `127.0.0.1:${LLAMA_PORT}` }
  }, (proxyRes) => {
    res.writeHead(proxyRes.statusCode || 200, proxyRes.headers);
    proxyRes.pipe(res);
  });
  proxyReq.on('error', (err) => {
    sendJson(res, 502, { error: { message: `Proxy error ke llama-server: ${err.message}` } });
  });
  req.pipe(proxyReq);
}

const server = http.createServer(async (req, res) => {
  if (req.method === 'OPTIONS') {
    res.writeHead(204, {
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Methods': 'GET,POST,DELETE,OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type,Authorization'
    });
    res.end();
    return;
  }

  const parsedUrl = new URL(req.url, `http://127.0.0.1:${PORT}`);
  const pathname = parsedUrl.pathname;

  // OpenAI-compatible LAN API proxy (so Oppo A38 can connect to http://<LAN-IP>:8787/v1 OR :11434/v1)
  if (pathname.startsWith('/v1/')) {
    proxyToLlama(req, res);
    return;
  }

  // Static Frontend
  if (req.method === 'GET' && (pathname === '/' || pathname === '/index.html')) {
    const html = fs.readFileSync(path.join(PUBLIC_DIR, 'index.html'), 'utf8');
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    res.end(html);
    return;
  }

  try {
    // Status & Hardware / LAN Info
    if (req.method === 'GET' && pathname === '/api/status') {
      const totalMb = Math.round(os.totalmem() / 1048576);
      const freeMb = Math.round(os.freemem() / 1048576);
      const lanIps = getLanIps();
      const primaryIp = lanIps[0] || '127.0.0.1';
      sendJson(res, 200, {
        ram: { totalMb, freeMb, usedMb: totalMb - freeMb },
        cpu: { model: os.cpus()[0]?.model || 'CPU', cores: os.cpus().length },
        lan: {
          ips: lanIps,
          llamaApiUrl: `http://${primaryIp}:${LLAMA_PORT}/v1`,
          proxyApiUrl: `http://${primaryIp}:${PORT}/v1`,
          desktopUrl: `http://127.0.0.1:${PORT}`
        },
        engine: {
          installed: Boolean(findLlamaServerExe()),
          installState: engineInstallState,
          status: llamaStatus,
          runningModelPath: llamaRunningModelPath,
          runningModelName: getModelDisplayName(llamaRunningModelPath),
          lastLog: llamaLastLog
        },
        settings
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/engine/install') {
      installLlamaEngine(); // runs async, UI polls /api/status
      sendJson(res, 200, { ok: true, state: engineInstallState });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/models') {
      sendJson(res, 200, { models: listAllModels(), activeModelPath: settings.activeModelPath });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/models/download') {
      const body = JSON.parse(await readBody(req) || '{}');
      const spec = getSpecById(body.id);
      if (!spec) return sendJson(res, 404, { error: 'Model tidak ditemukan.' });
      const existing = downloads.get(spec.id);
      if (existing && ['connecting', 'downloading', 'verifying'].includes(existing.status)) {
        return sendJson(res, 200, { ok: true, alreadyRunning: true });
      }
      runModelDownload(spec);
      sendJson(res, 200, { ok: true });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/models/custom-url') {
      const body = JSON.parse(await readBody(req) || '{}');
      let url = String(body.url || '').trim();
      if (!/^https?:\/\//i.test(url)) return sendJson(res, 400, { error: 'URL harus diawali http:// atau https://' });
      if (url.includes('huggingface.co/') && url.includes('/blob/')) {
        url = url.replace('/blob/', '/resolve/');
      }
      const rawName = decodeURIComponent(url.split('?')[0].split('/').pop() || `custom_${Date.now()}.gguf`);
      const fileName = rawName.toLowerCase().endsWith('.gguf') ? rawName : `${rawName}.gguf`;
      const id = `custom_dl_${Date.now()}`;
      const spec = {
        id,
        name: fileName,
        shortName: path.basename(fileName, '.gguf').slice(0, 24),
        fileName,
        downloadUrl: url,
        fallbackUrls: [],
        expectedMinBytes: 5_000_000
      };
      customSpecs.set(id, spec);
      runModelDownload(spec);
      sendJson(res, 200, { ok: true, id });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/models/pause') {
      const body = JSON.parse(await readBody(req) || '{}');
      const dl = downloads.get(body.id);
      if (dl) {
        dl.stoppedAction = 'pause';
        try { dl.controller.abort(); } catch (_) {}
      }
      sendJson(res, 200, { ok: true });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/models/cancel') {
      const body = JSON.parse(await readBody(req) || '{}');
      const dl = downloads.get(body.id);
      if (dl) {
        dl.stoppedAction = 'cancel';
        try { dl.controller.abort(); } catch (_) {}
      } else {
        const spec = getSpecById(body.id);
        if (spec) {
          const partFile = path.join(MODELS_DIR, `${spec.fileName}.part`);
          if (fs.existsSync(partFile)) fs.unlinkSync(partFile);
        }
      }
      sendJson(res, 200, { ok: true });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/models/delete') {
      const body = JSON.parse(await readBody(req) || '{}');
      const filePath = body.fullPath;
      if (!filePath || !path.resolve(filePath).startsWith(MODELS_DIR)) {
        return sendJson(res, 400, { error: 'Path model tidak valid.' });
      }
      if (llamaRunningModelPath === filePath) {
        await stopLlamaServer();
      }
      if (fs.existsSync(filePath)) fs.unlinkSync(filePath);
      if (fs.existsSync(`${filePath}.part`)) fs.unlinkSync(`${filePath}.part`);
      if (settings.activeModelPath === filePath) {
        settings.activeModelPath = '';
        saveSettings();
      }
      sendJson(res, 200, { ok: true });
      return;
    }

    // Start / Switch / Stop Model Runtime
    if (req.method === 'POST' && pathname === '/api/runtime/start') {
      const body = JSON.parse(await readBody(req) || '{}');
      const targetPath = body.modelPath || settings.activeModelPath;
      if (body.setHybrid) {
        if (body.stopLocalFirst) await stopLlamaServer();
        settings.inferenceMode = 'hybrid';
        saveSettings();
        return sendJson(res, 200, { ok: true, mode: 'hybrid' });
      }
      settings.inferenceMode = 'local';
      settings.activeModelPath = targetPath;
      saveSettings();
      if (body.startProcess !== false) {
        await startLlamaServer(targetPath);
      } else if (body.stopOldIfRunning && llamaProc && llamaRunningModelPath !== targetPath) {
        await stopLlamaServer();
      }
      sendJson(res, 200, { ok: true, status: llamaStatus, runningModelName: getModelDisplayName(llamaRunningModelPath) });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/runtime/stop') {
      if (activeChatAbort) {
        try { activeChatAbort.abort(); } catch (_) {}
      }
      await stopLlamaServer();
      sendJson(res, 200, { ok: true, status: llamaStatus });
      return;
    }

    // Settings
    if (req.method === 'POST' && pathname === '/api/settings') {
      const body = JSON.parse(await readBody(req) || '{}');
      settings = { ...settings, ...body };
      saveSettings();
      sendJson(res, 200, { ok: true, settings });
      return;
    }

    // Sessions & Chat History Delete / Close
    if (req.method === 'GET' && pathname === '/api/sessions') {
      ensureAtLeastOneSession();
      sendJson(res, 200, {
        sessions: sessionsStore
          .slice()
          .sort((a, b) => b.updatedAt - a.updatedAt)
          .map(s => ({ id: s.id, title: s.title, updatedAt: s.updatedAt, messageCount: s.messages.length }))
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/sessions') {
      const s = { id: String(Date.now()), title: 'Chat Baru', updatedAt: Date.now(), messages: [] };
      sessionsStore.unshift(s);
      saveSessions();
      sendJson(res, 200, { session: s });
      return;
    }

    if (req.method === 'DELETE' && pathname === '/api/sessions') {
      sessionsStore = [];
      ensureAtLeastOneSession();
      saveSessions();
      sendJson(res, 200, { ok: true, activeSession: sessionsStore[0] });
      return;
    }

    const sessionMatch = pathname.match(/^\/api\/sessions\/([^/]+)(\/clear)?$/);
    if (sessionMatch) {
      const sid = sessionMatch[1];
      const isClear = Boolean(sessionMatch[2]);
      const idx = sessionsStore.findIndex(s => s.id === sid);
      if (req.method === 'GET' && !isClear) {
        if (idx === -1) return sendJson(res, 404, { error: 'Sesi tidak ditemukan.' });
        return sendJson(res, 200, { session: sessionsStore[idx] });
      }
      if (req.method === 'POST' && isClear) {
        if (idx !== -1) {
          sessionsStore[idx].messages = [];
          sessionsStore[idx].title = 'Chat Baru';
          sessionsStore[idx].updatedAt = Date.now();
          saveSessions();
        }
        return sendJson(res, 200, { ok: true });
      }
      if (req.method === 'DELETE' && !isClear) {
        if (idx !== -1) sessionsStore.splice(idx, 1);
        ensureAtLeastOneSession();
        saveSessions();
        return sendJson(res, 200, { ok: true, nextSessionId: sessionsStore[0].id });
      }
    }

    // Workspace API
    if (req.method === 'GET' && pathname === '/api/workspace/files') {
      const entries = fs.readdirSync(WORKSPACE_DIR, { withFileTypes: true }).map(e => ({
        name: e.name,
        isDir: e.isDirectory(),
        size: e.isFile() ? fs.statSync(path.join(WORKSPACE_DIR, e.name)).size : 0
      }));
      sendJson(res, 200, { workspaceDir: WORKSPACE_DIR, files: entries });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/workspace/read') {
      const p = resolveWorkspacePath(parsedUrl.searchParams.get('path') || '');
      if (!fs.existsSync(p)) return sendJson(res, 404, { error: 'File tidak ditemukan' });
      sendJson(res, 200, { content: fs.readFileSync(p, 'utf8') });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/workspace/write') {
      const body = JSON.parse(await readBody(req) || '{}');
      const p = resolveWorkspacePath(body.path);
      fs.mkdirSync(path.dirname(p), { recursive: true });
      fs.writeFileSync(p, String(body.content ?? ''), 'utf8');
      sendJson(res, 200, { ok: true });
      return;
    }

    // Stop Active Generation
    if (req.method === 'POST' && pathname === '/api/chat/stop') {
      if (activeChatAbort) {
        try { activeChatAbort.abort(); } catch (_) {}
      }
      sendJson(res, 200, { ok: true });
      return;
    }

    // Streaming Agent Chat (SSE)
    if (req.method === 'POST' && pathname === '/api/chat/stream') {
      const body = JSON.parse(await readBody(req) || '{}');
      const session = sessionsStore.find(s => s.id === body.sessionId) || sessionsStore[0];
      const prompt = String(body.prompt || '').trim();
      const mode = body.mode === 'coding' ? 'coding' : 'normal';
      const reasoningLevel = body.reasoningLevel || settings.reasoningLevel || 'medium';

      if (!prompt) return sendJson(res, 400, { error: 'Prompt kosong.' });

      res.writeHead(200, {
        'Content-Type': 'text/event-stream; charset=utf-8',
        'Cache-Control': 'no-cache',
        'Connection': 'keep-alive',
        'Access-Control-Allow-Origin': '*'
      });

      const sendEvent = (event, data) => {
        res.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
      };

      const abortController = new AbortController();
      activeChatAbort = abortController;

      try {
        // Auto-start local llama-server if local mode selected and not yet running
        if (settings.inferenceMode === 'local') {
          if (!settings.activeModelPath || !fs.existsSync(settings.activeModelPath)) {
            throw new Error('Belum ada model lokal yang dipilih. Klik tombol ⚡ Model atau buka Model Manager untuk mengunduh Qwen3 0.6B (~397MB).');
          }
          if (llamaStatus !== 'running' || llamaRunningModelPath !== settings.activeModelPath) {
            sendEvent('status', { text: `Memuat ${getModelDisplayName(settings.activeModelPath)} ke RAM...` });
            await startLlamaServer(settings.activeModelPath);
          }
        }

        if (session.messages.length === 0) {
          session.title = prompt.slice(0, 42);
        }
        const historyMsgs = session.messages.slice(-6).map(m => ({
          role: m.role,
          content: String(m.content || '').slice(0, 1200)
        }));
        session.messages.push({ id: `${Date.now()}_u`, role: 'user', content: prompt });
        session.updatedAt = Date.now();
        saveSessions();

        const conversation = [
          { role: 'system', content: buildSystemPrompt(mode, reasoningLevel) },
          ...historyMsgs,
          { role: 'user', content: prompt }
        ];

        const steps = [];
        let accReasoning = '';
        let lastAnswer = '';
        const toolRegex = /<tool>\s*(\{[\s\S]*?\})\s*<\/tool>/;

        for (let iter = 1; iter <= 5; iter++) {
          let turnRaw = '';
          const fullTurn = await streamLlmTurn(conversation, reasoningLevel, (tok) => {
            turnRaw += tok;
            const parsed = parseReasoning(turnRaw);
            const combinedReason = [accReasoning, parsed.reasoning].filter(Boolean).join('\n\n---\n\n');
            const visible = parsed.answer.includes('<tool>')
              ? parsed.answer.split('<tool>')[0].trim()
              : parsed.answer.replace(toolRegex, '');
            sendEvent('delta', {
              answer: visible,
              reasoning: combinedReason,
              isThinking: parsed.isThinking
            });
          }, abortController.signal);

          const parsedFinal = parseReasoning(fullTurn);
          if (parsedFinal.reasoning) {
            accReasoning = accReasoning ? `${accReasoning}\n\n---\n\n${parsedFinal.reasoning}` : parsedFinal.reasoning;
          }
          lastAnswer = parsedFinal.answer;

          const match = parsedFinal.answer.match(toolRegex);
          if (!match) break;

          let toolObj;
          try {
            toolObj = JSON.parse(match[1]);
          } catch (e) {
            conversation.push({ role: 'assistant', content: parsedFinal.answer });
            conversation.push({ role: 'user', content: `<tool_result name="error">JSON tool tidak valid: ${e.message}</tool_result>` });
            continue;
          }

          const toolName = toolObj.name || 'unknown';
          const stepIdx = steps.length;
          steps.push({ toolName, summary: `Menjalankan ${toolName}...`, outputPreview: '' });
          sendEvent('steps', { steps });

          const output = await runTool(toolName, toolObj.args || {});
          steps[stepIdx] = { toolName, summary: `${toolName} selesai`, outputPreview: output.slice(0, 180) };
          sendEvent('steps', { steps });

          conversation.push({ role: 'assistant', content: parsedFinal.answer });
          conversation.push({
            role: 'user',
            content: `<tool_result name="${toolName}">\n${output}\n</tool_result>\nLanjutkan menjawab user secara ringkas dan jelas.`
          });
        }

        const cleanedFinal = lastAnswer.replace(toolRegex, '').trim() || lastAnswer;
        const aiMsg = {
          id: `${Date.now()}_a`,
          role: 'assistant',
          content: cleanedFinal,
          reasoningText: accReasoning,
          steps
        };
        session.messages.push(aiMsg);
        session.updatedAt = Date.now();
        saveSessions();

        sendEvent('done', { message: aiMsg, sessionTitle: session.title });
      } catch (err) {
        const msgText = err.name === 'AbortError'
          ? '[Dihentikan oleh pengguna]'
          : `[Error] ${err.message}`;
        sendEvent('error', { message: msgText });
      } finally {
        if (activeChatAbort === abortController) activeChatAbort = null;
        res.end();
      }
      return;
    }

    sendJson(res, 404, { error: 'Endpoint tidak ditemukan.' });
  } catch (err) {
    sendJson(res, 500, { error: err.message });
  }
});

// Clean shutdown so llama-server.exe never stays orphaned in RAM
for (const sig of ['SIGINT', 'SIGTERM']) {
  process.on(sig, async () => {
    await stopLlamaServer();
    process.exit(0);
  });
}

server.listen(PORT, '0.0.0.0', () => {
  const lanIps = getLanIps();
  console.log('======================================================');
  console.log('  LocalGemini Agent Desktop v2.1 (Ultra-Low RAM)');
  console.log(`  Desktop UI  : http://127.0.0.1:${PORT}`);
  for (const ip of lanIps) {
    console.log(`  LAN HP API  : http://${ip}:${PORT}/v1  (atau :${LLAMA_PORT}/v1)`);
  }
  console.log(`  RAM Total   : ${(os.totalmem() / 1073741824).toFixed(1)} GB | CPU: ${os.cpus().length} threads`);
  console.log('======================================================');
});
