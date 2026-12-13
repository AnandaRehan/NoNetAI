# NoNet AI

Asisten AI Android yang berjalan **sepenuhnya offline** setelah model diunduh sekali.
Tidak ada chat, dokumen, atau suara yang dikirim ke server.

## Fitur

- Chat streaming dengan model bahasa lokal (LiteRT-LM / Google AI Edge)
- Riwayat chat tersimpan lokal (Room)
- Unduh model sekali, lalu bisa dipakai tanpa internet
- Impor/ekspor file model lewat penyimpanan HP untuk backup atau pindah perangkat
- Impor file `.litertlm` lain di luar katalog, lalu pakai seperti model bawaan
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

```bash
./gradlew :app:assembleDebug
```

APK hasil build ada di `app/build/outputs/apk/debug/app-debug.apk`.

Untuk build release dengan signing sendiri, isi environment variable berikut (atau
simpan di `~/.gradle/gradle.properties`):

```properties
RELEASE_STORE_FILE=/path/ke/release.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

Tanpa konfigurasi tersebut, build release memakai debug key agar APK tetap bisa dipasang
(hasilnya tidak bisa dipublikasikan ke Play Store).

## Catatan perangkat

- LiteRT-LM hanya menyediakan library native **arm64-v8a** dan **x86_64**.
  HP Android 32-bit saja tidak didukung.
- Model disimpan di penyimpanan privat aplikasi (`files/models`). Menghapus data aplikasi
  juga menghapus model yang sudah diunduh.
- File model bisa dibackup lewat ikon simpan di kartu model, lalu diimpor lagi kalau
  aplikasi dipasang ulang. Impor model katalog memeriksa ukuran dan SHA-256; impor model
  lain memeriksa header format LiteRT-LM (`LITERTLM`) lalu menyimpan metadata dan
  SHA-256-nya di aplikasi. File GGUF/llama.cpp tidak didukung.
- Update APK harus memakai package dan signing key yang sama. Kalau tidak, Android
  menganggapnya aplikasi lain, sehingga model dan chat tidak ikut terbawa. Ekspor model
  dulu sebelum uninstall atau ganti key.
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
| Inference | `com.google.ai.edge.litertlm:litertlm-android` |
| Riwayat chat | Room |
| Dokumen & pencarian | PDFBox-Android, chunking teks, BM25 lokal |
| Suara | `SpeechRecognizer` on-device + Android TTS |
| Pengaturan | DataStore Preferences |
| UI | Jetpack Compose + Material 3 |
| Navigasi | Navigation Compose |
| Unduh model | OkHttp (resume + verifikasi ukuran/SHA-256) |

Model diunduh dari organisasi publik `litert-community` di Hugging Face. Aplikasi ini
tidak memerlukan akun atau token Hugging Face.
