# LocalGemini Agent (Android Native — RAM 6GB Optimized)

Aplikasi Android **100% Native Views (Kotlin + XML, tanpa Compose/WebView)** bergaya **Gemini + Antigravity** yang dirancang khusus agar hemat RAM untuk perangkat Android **RAM 6GB**.

## Fitur Utama
- **UI/UX Ultra-Hemat RAM:** Native XML + `RecyclerView` + `SimpleMarkdown` (`SpannableStringBuilder`), cache bitmap dibatasi 8MB (`RGB_565`), indikator Free RAM real-time di top bar.
- **Dynamic RAM Swapping (6GB Safe):** LLM (`llama.cpp`) otomatis di-*unload* sebelum `stable-diffusion.cpp` dimuat untuk generate gambar 512×512, lalu langsung dibebaskan kembali.
- **Agentic ReAct Loop ala Antigravity:**
  - `web_search` & `fetch_url` (DuckDuckGo + Jsoup, tanpa API key)
  - `list_files`, `read_file`, `write_file`, `edit_file`, `delete_file`
  - `run_shell` (eksekusi perintah shell lokal di folder workspace)
  - `generate_image` (on-device Stable Diffusion)
- **Mode Hybrid:** Bisa dipakai 100% Lokal On-Device **atau** disambungkan ke API Open-Source / Ollama (`OpenAI-compatible`).
- **Model Manager:** Katalog model open-source khusus RAM 6GB (Qwen2.5-Coder 1.5B/3B, Llama 3.2 1B, SD-Turbo Q4_0) dengan unduhan *resumable*.

## Cara Build APK

### Opsi 1: Otomatis via GitHub Actions (Tanpa Install Android Studio)
1. Push folder `LocalGeminiAgent` ini ke repository GitHub kamu.
2. Buka tab **Actions** → jalankan workflow **Build LocalGeminiAgent APK (ARM64 Native)**.
3. Workflow otomatis mengunduh `llama.cpp` + `stable-diffusion.cpp`, mengompilasi native ARM64, dan menghasilkan file `.apk` siap install di tab **Artifacts**.

### Opsi 2: Build Lokal di Android Studio
1. Install **Android Studio** (termasuk JDK 17, Android SDK 34, NDK 26+, CMake 3.22.1).
2. (Opsional untuk mengaktifkan engine C++ lokal penuh) jalankan di folder proyek:
   ```bash
   git clone --depth 1 https://github.com/ggml-org/llama.cpp.git app/src/main/cpp/third_party/llama.cpp
   git clone --depth 1 --recursive https://github.com/leejet/stable-diffusion.cpp.git app/src/main/cpp/third_party/stable-diffusion.cpp
   ```
3. Buka folder `LocalGeminiAgent` di Android Studio → **Build > Build APK(s)**.
