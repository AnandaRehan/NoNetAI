# NoNet AI

Asisten AI Android yang berjalan **sepenuhnya offline** setelah model diunduh sekali.
Tidak ada chat, dokumen, atau suara yang dikirim ke server.

## Fitur

- Chat streaming dengan model bahasa lokal (LiteRT-LM dan llama.cpp)
- Riwayat chat tersimpan lokal (Room)
- Unduh model sekali, lalu bisa dipakai tanpa internet
- Notifikasi progres saat AI menjawab di latar belakang, lengkap dengan tombol **Hentikan**
- Impor/ekspor file model lewat penyimpanan HP untuk backup atau pindah perangkat
- Impor file `.litertlm` atau `.gguf` di luar katalog, lalu pakai seperti model bawaan
- Pilihan model sesuai RAM perangkat:
  - **Qwen3 0.6B** — 614 MB, untuk HP RAM 4 GB ke atas
  - **Qwen3 1.7B (int4)** — 977 MB, rekomendasi untuk RAM 6 GB
  - **Gemma 4 E2B** — 2,6 GB, untuk RAM 8 GB ke atas
- Tanya jawab dokumen PDF/TXT/MD: teks dicari secara lokal, potongan yang relevan
  dimasukkan ke konteks model
- Input suara Bahasa Indonesia lewat pengenalan suara **on-device** Android 12+
  (audio tidak dikirim ke server)
- Jawaban bisa dibacakan dengan TTS Android, termasuk mode otomatis
- Pengaturan persona (system prompt), temperature, dan akselerasi GPU eksperimental
- UI Bahasa Indonesia, tema terang/gelap, edge-to-edge

## Build

Prasyarat: JDK 17+, Android SDK dengan platform 37 dan build-tools yang sesuai.
Library llama.cpp sudah membawa `.so` siap pakai, jadi NDK tidak diperlukan untuk build app.

Build debug lokal memakai package `com.ehan.nonetai.debug` dan label
"NoNet AI (Debug)", jadi bisa dipasang berdampingan dengan app utama:

```bash
./gradlew :app:assembleDebug
```

APK hasil build ada di `app/build/outputs/apk/debug/app-debug.apk`.

Untuk membuat APK debug yang memperbarui app utama (package `com.ehan.nonetai`):

```bash
./gradlew :app:assembleDebug -PnoDebugSuffix
```

Build release dengan signing sendiri membutuhkan keempat nilai berikut (environment
variable, `~/.gradle/gradle.properties`, atau `local.properties`):

```properties
RELEASE_STORE_FILE=/path/ke/release.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

Tanpa konfigurasi lengkap, `assembleRelease` berhenti dengan pesan error yang jelas.
Build debug tetap bisa tanpa signing dan memakai debug key.

## Catatan perangkat

- Aplikasi ini membutuhkan **Android 8.0+ (minSdk 26)** dan library native
  **arm64-v8a** atau **x86_64**. HP Android 32-bit saja tidak didukung.
- Model disimpan di penyimpanan privat aplikasi (`files/models`). Menghapus data aplikasi
  juga menghapus model yang sudah diunduh.
- File model bisa dibackup lewat ikon simpan di kartu model, lalu diimpor lagi kalau
  aplikasi dipasang ulang. Impor model katalog memeriksa ukuran dan SHA-256; impor model
  lain memeriksa header `.litertlm` (`LITERTLM`) atau `.gguf` (`GGUF` + versi), membaca
  metadata GGUF, lalu menyimpan metadata dan SHA-256-nya di aplikasi.
- GGUF dijalankan dengan llama.cpp dan selalu memakai CPU (switch GPU hanya untuk
  LiteRT-LM). Gunakan model chat dengan kuantisasi Q4/Q5 dan ukuran file yang muat di RAM.
  Template yang dikenali: ChatML (Qwen), Llama 3, Gemma, Llama 2, Mistral, dan Phi-3;
  model dengan template lain memakai ChatML sebagai fallback.
- Model GGUF tidak perlu ada di katalog. Setelah diimpor, model muncul di daftar dan bisa
  dipilih, diekspor, atau dihapus seperti model bawaan.
- Library llama.cpp yang dipakai saat ini memproses prompt dalam satu batch maksimal 512
  token. Supaya app tidak crash, NoNet AI membatasi prompt GGUF ke 500 token: giliran
  percakapan paling lama dibuang otomatis, dan pesan/dokumen yang terlalu panjang ditolak
  dengan pesan yang jelas. Jawaban tetap bisa panjang sampai batas konteks model.
- Saat AI mulai menjawab, app menampilkan notifikasi progres dengan tombol **Hentikan**.
  Notifikasi tetap ada kalau app ditinggal ke background, jadi generasi bisa dihentikan
  tanpa membuka app. Di Android 13+ app meminta izin notifikasi sekali; kalau ditolak,
  chat tetap jalan tetapi tombol Hentikan di notifikasi tidak terlihat.
- Update APK harus memakai package dan signing key yang sama. Build debug default punya
  package `.debug`, jadi bukan update untuk app utama; pakai `-PnoDebugSuffix` atau build
  release dengan key yang sama. Kalau package/key berbeda, Android menganggapnya aplikasi
  lain, sehingga model dan chat tidak ikut terbawa. Ekspor model dulu sebelum uninstall
  atau ganti key.
- Unduhan yang terputus bisa dilanjutkan: data parsial disimpan sebagai `.part`.
- Akselerasi GPU bersifat eksperimental. Jika gagal, aplikasi otomatis memakai CPU.
- Input suara memakai `SpeechRecognizer` on-device. Di HP tanpa fitur tersebut tombol
  mikrofon akan menjelaskan bahwa input suara offline tidak tersedia.
- TTS memakai mesin suara Android. Sebaiknya unduh suara Bahasa Indonesia lewat
  Pengaturan Android → Bahasa & input → Output teks-ke-suara. Kalau belum ada, aplikasi
  memakai suara default yang tersedia di HP.
- Dokumen yang didukung adalah PDF berbasis teks (bukan hasil scan) dan file teks. Batas
  ukuran file 60 MB dan sekitar 1,5 juta karakter per dokumen. Pencarian dokumen memakai
  BM25 lokal, jadi tidak perlu model embedding tambahan.

## Arsitektur singkat

| Bagian | Teknologi |
| --- | --- |
| Inference | LiteRT-LM (`litertlm-android`) + llama.cpp (`io.github.fadizg.kmpai:llm`) |
| Riwayat chat | Room |
| Dokumen & pencarian | PDFBox-Android, chunking teks, BM25 lokal |
| Suara | `SpeechRecognizer` on-device + Android TTS |
| Pengaturan | DataStore Preferences |
| UI | Jetpack Compose + Material 3 |
| Navigasi | Navigation Compose |
| Unduh model | OkHttp (resume + verifikasi ukuran/SHA-256) |

Model katalog diunduh dari organisasi publik `litert-community` di Hugging Face. Aplikasi
ini tidak memerlukan akun atau token Hugging Face. Model GGUF diimpor dari penyimpanan HP
dan dijalankan sepenuhnya lokal lewat llama.cpp.
