# DESIGN.md: QuickNote

## Identity & Mood
QuickNote adalah buku catatan harian dan utilitas tangkapan teks untuk Android. Karakter visualnya tenang, taktil, dan tidak mencolok seperti buku catatan kertas berjilid rapi dengan tinta pena kobalt. Permukaan aplikasi mengutamakan bidang tulis yang bersih dan garis pembatas tipis di atas kertas hangat, bukan tumpukan kartu dashboard berbobot seragam.

## Design Read & Dials
- **Page kind & audience**: Aplikasi catatan harian dan asisten tangkapan layar mobile untuk pengguna Android harian.
- **Visual language**: Editorial Paper & Cobalt Ink.
- **Dial**: `ENERGY 2 / RHYTHM 2 / MOTION 1`
  - **ENERGY 2 (Balanced)**: Judul halaman memakai serif editorial (`Georgia` / serif sistem) untuk memberi karakter buku catatan cetak, dipadukan dengan sans-serif sistem yang padat untuk isi catatan dan kontrol.
  - **RHYTHM 2 (Varied with restraint)**: Hanya satu komponen fokus per layar yang memakai bidang terangkat (`surface`). Bagian lainnya dipisahkan oleh ruang kosong struktural dan garis tipis (`1px rule`), bukan kartu berulang.
  - **MOTION 1 (Calm)**: Transisi hanya pada perubahan status kontrol, fokus input, dan pergantian tema tanpa animasi berulang.

## Color System (2 Core Neutrals + 1 Deliberate Accent)

### Light Theme (Warm Paper & Charcoal Ink)
- `canvas` (`#FAF8F5`): Kertas gading hangat sebagai latar dasar aplikasi agar tidak silau dan berbeda dari putih generik.
- `well` (`#F2EFE9`): Bidang lekuk untuk area sekunder dan grup segmen.
- `surface` (`#FFFFFF`): Hanya dipakai satu kali per layar untuk lembar tulis utama atau bilah kontrol fokus.
- `inkPrimary` (`#18181B`): Tinta arang utama (`16.71:1` di atas `#FAF8F5`, lulus WCAG AAA).
- `inkSecondary` (`#52525B`): Tinta sekunder untuk keterangan dan metadata (`7.29:1` di atas `#FAF8F5`, `6.74:1` di atas `#F2EFE9`, lulus WCAG AA).
- `borderStrong` (`#78716C`): Garis batas input dan tombol sekunder (`4.53:1` di atas `#FAF8F5`, lulus kontras non-teks `3:1` dan teks `4.5:1`).
- `ruleHairline` (`#D6D1C7`): Garis pemisah antarbagian catatan.
- `accent` (`#1D4ED8`): Tinta kobalt tua khusus untuk satu aksi utama di tiap layar dan penanda fokus (`6.70:1` dengan teks putih, `6.32:1` di atas `#FAF8F5`).
- `accentTint` / `accentOnTint` (`#EFF6FF` / `#1E3A8A`): Latar penanda jawaban dan teksnya (`9.52:1`).
- `readyTint` / `readyInk` (`#DCFCE7` / `#166534`): Penanda status siap (`8.80:1`).
- `errorTint` / `errorInk` (`#FEF2F2` / `#991B1B`): Penanda galat atau layar terkunci (`8.90:1`).

### Dark Theme (Carbon Cover & Parchment Ink)
- `canvas` (`#141413`): Latar hitam arang hangat untuk penggunaan malam hari.
- `well` (`#1E1E1C`): Bidang lekuk sekunder.
- `surface` (`#252522`): Lembar tulis fokus.
- `inkPrimary` (`#F5F3EE`): Tinta perkamen terang (`16.62:1` di atas `#141413`).
- `inkSecondary` (`#B8B4AA`): Tinta abu hangat (`7.43:1` di atas `#252522`).
- `borderStrong` (`#9A958B`): Garis batas kontrol interaktif (`5.21:1` di atas `#252522`, lulus `3:1` dan `4.5:1`).
- `ruleHairline` (`#33322E`): Garis pemisah tipis.
- `accent` (`#2563EB`): Aksen tombol utama dengan teks `#FFFFFF` (`5.17:1`), serta `#93C5FD` untuk teks tautan/aksen di atas latar gelap (`10.22:1`).
- `accentTint` / `accentOnTint` (`#172554` / `#DBEAFE`): Kotak ringkasan jawaban di tema gelap (`9.40:1`).
- `readyTint` / `readyInk` (`#132A1C` / `#86EFAC`): Penanda status siap (`10.87:1`).
- `errorTint` / `errorInk` (`#2D1618` / `#FCA5A5`): Penanda galat (`8.93:1`).

## Typography, Radius & Identity Motif
- **Identity Motif**: Kepala halaman bergaya buku catatan dengan judul serif tegas, penomoran arsip dua digit (`01`, `02`), dan garis batas margin kiri tipis pada kutipan jawaban.
- **Radius Scale** (bukan bentuk kapsul/pill):
  - `12px`: Lembar tulis fokus dan panel mengambang Android.
  - `8px`: Tombol aksi, input teks, dan pemilih segmen.
  - `6px`: Label status fungsional dan lencana `QN`.
- **Elevation**: Nol bayangan (`elevation: 0`) di seluruh layar dalam aplikasi; hierarki dibangun lewat kontras bidang kertas dan garis `1px`. Bayangan (`6dp`) hanya dipakai pada jendela overlay mengambang Android agar terpisah secara fisik dari aplikasi lain di bawahnya.
- **Icons**: Hanya ikon fungsional literal (salin, buku catatan, arsip, setelan, jam sesi, mata sandi, tema terang/gelap) yang selalu berdampingan dengan label teks atau atribut semantik; dilarang memakai ikon kilau/bintang AI generik.
- **Archive Ledger & Reasoning Well**: Daftar arsip disusun sebagai buku besar berpenomoran (`01`, `02`) dengan pembatas `1px` tanpa kotak kartu berulang, sedangkan langkah penalaran model diletakkan dalam bidang lekuk (`well`) yang dapat diperluas agar tetap terbaca pada layar sempit maupun perbesaran teks 200%.
