# Docker, Rekonsiliasi, Outbox, Redis

Catatan belajar per pull request, lengkap dengan jawaban versi interview.

## PR #3: Dockerfile multi-stage

Analogi **bekal makan siang**:

| Istilah | Analogi |
| --- | --- |
| Dockerfile | Resep |
| `docker build` | Memasak |
| Image | Kotak bekal yang sudah jadi |
| Container | Kotak bekal yang sedang dimakan (app berjalan) |

**Multi-stage** = masak di dapur, yang dibawa hanya kotaknya. Tahap 1 (`eclipse-temurin:21-jdk`) berisi JDK, Maven, Node.js, dan source code untuk membuat `app.jar`. Tahap 2 (`eclipse-temurin:21-jre`) hanya mengambil `app.jar`.

**Urutan langkah** = bumbu dasar disimpan. `COPY pom.xml` + download library (jarang berubah) diletakkan sebelum `COPY src` (sering berubah). Docker memakai ulang hasil langkah yang tidak berubah. Kalau satu langkah berubah, langkah itu dan semua langkah sesudahnya dijalankan ulang; langkah sebelumnya tetap `CACHED`.

**User `ledger`, bukan root** = jangan beri kunci master gedung. Kalau app dibobol, penyerang hanya mendapat akses terbatas.

**`-XX:MaxRAMPercentage=75`** = porsi dalam persen. Java memakai 75% RAM container, otomatis menyesuaikan ukuran container, berbeda dengan `-Xmx512m` yang angkanya tetap.

Hasil praktik 1 Desember 2026:

|  | Build pertama (tanpa cache) | Build kedua (tanpa perubahan) |
| --- | --- | --- |
| Total | 842 detik | 0 detik |
| Download library | 759 detik | `CACHED` |
| Compile + build UI | 80 detik | `CACHED` |

Base image JDK 785 MB, JRE 514 MB. Di dalam container: `whoami` = `ledger`, tidak ada `javac`, `/app` hanya berisi `app.jar` (98 MB).

Versi interview: *"Image akhir hanya berisi apa yang dibutuhkan untuk menjalankan app, yaitu JRE dan app.jar. Alat untuk membangun app tetap tinggal di tahap build, jadi image lebih kecil, ringan, dan lebih aman."*

## PR #4: Rekonsiliasi

Analogi **buku tabungan**: saldo di halaman depan (`accounts.balance`) harus sama dengan jumlah mutasi di halaman belakang (`ledger_lines`). Rekonsiliasi memeriksa setiap akun.

```
Feli:   saldo depan 80,  jumlah mutasi (100 - 20) = 80   cocok
Giolie: saldo depan 50,  jumlah mutasi (20)       = 20   TIDAK COCOK → dicatat
```

- **Kapan:** otomatis setiap malam jam 2 (`ReconciliationJob`, cron `0 0 2 * * *`) atau manual lewat `POST /reconciliations`.
- **Paralel:** akun dibagi per 1000 (`chunk-size`), diperiksa 4 thread (`parallelism`) lewat `Executors.newFixedThreadPool(4)` + `invokeAll`, lalu hasilnya digabung. Hanya 4 karena setiap thread butuh 1 koneksi dari HikariCP (pool 10).
- **Hanya satu run:** advisory lock PostgreSQL seperti papan "Sedang dipakai" di pintu ruang rapat. Run kedua langsung ditolak dengan 409. Lock ada di database supaya semua server melihat papan yang sama.
- **Hanya melaporkan, tidak memperbaiki.** Perbaikan otomatis menyembunyikan bug penyebabnya, dan belum jelas sisi mana yang salah. Perbaikan dilakukan manusia lewat entry koreksi baru, supaya jejak audit tetap ada.

Versi interview: *"Selisih saldo menandakan ada bug atau perubahan data manual. Sistem hanya melaporkan dan memberi alert, karena perbaikan otomatis akan menyembunyikan penyebabnya."*

## PR #5: Transactional outbox

**Masalah (dual write):** menyimpan ke Postgres dan mengirim ke Kafka adalah 2 sistem berbeda, jadi tidak bisa dijamin sukses atau gagal bersamaan.

- Kasus A: DB tersimpan, Kafka gagal → uang pindah, pengumuman hilang.
- Kasus B: Kafka terkirim, DB rollback → pengumuman "berhasil" untuk transfer yang tidak pernah terjadi.

**Solusi = kotak surat keluar.** Ledger lines dan baris `outbox_events` ditulis dalam satu transaksi yang sama. Sebelum COMMIT, keduanya belum terlihat siapa pun; setelah COMMIT, keduanya terlihat bersamaan dengan `published_at = NULL`. Kalau menulis outbox gagal, ledger ikut dibatalkan dan tidak ada yang tersimpan; client boleh mencoba lagi dengan Idempotency-Key yang sama.

**Kurir** (`OutboxPublisher`) setiap 0,5 detik mengambil maksimal 100 event terlama, mengirim ke Kafka, menunggu tanda terima, lalu mengisi `published_at`. Kalau gagal, ia berhenti di event itu supaya urutan tetap benar, dan mencoba lagi nanti.

| Kafka mati 1 jam | Kondisi |
| --- | --- |
| Transfer user | Tetap normal, tetap 201 |
| Tabel `outbox_events` | Event menumpuk dengan `published_at = NULL` |
| Consumer (notifikasi dll.) | Terlambat, tidak hilang |
| Metrik | `ledger.outbox.publish.failures` naik, bisa jadi alert |

**At-least-once:** kalau server mati setelah kirim tapi sebelum mencentang, event dikirim lagi. Penerima mengabaikan `eventId` yang sudah pernah diproses.

Versi interview: *"Kalau Kafka mati, transfer tetap berjalan karena event hanya ditulis ke tabel outbox. Publisher terus mencoba ulang dan mengirim semua event sesuai urutan setelah Kafka hidup lagi. Terlambat, tapi tidak hilang."*

## PR #6: Redis balance cache

Analogi: Postgres = buku tabungan resmi di bank, Redis = catatan tempel di kulkas. Cepat dibaca, tapi bisa basi. Polanya **cache-aside**: baca Redis; kalau kosong, baca Postgres lalu simpan ke Redis selama 30 detik.

1. **Transfer tidak pernah membaca Redis.** Cek saldo cukup selalu ke Postgres dengan akun terkunci. Cache bisa lebih besar dari saldo asli, dan saldo bisa jadi minus.
2. **Hapus cache setelah commit.** Kalau dihapus sebelum commit, pembaca lain bisa mengisi ulang cache dengan angka lama sebelum transfer selesai.
3. **Fail open.** Error Redis dianggap cache kosong; app membaca Postgres. Redis mati → lebih lambat, tidak pernah salah atau error.
4. **TTL 30 detik** sebagai jaring pengaman: angka basi paling lama hidup 30 detik.

**Celah yang tersisa (ADR 0011):** pembaca yang mengambil angka lama tepat sebelum commit bisa menyimpannya ke Redis tepat setelah cache dihapus. Angka basi itu hidup sampai TTL habis, karena itu Redis hanya untuk tampilan.

Contoh: Feli cek saldo, 5 detik kemudian transfer 20, lalu cek lagi. Cek kedua membaca Postgres, karena cache dihapus saat transfer commit, lalu angka barunya disimpan lagi ke Redis.

Versi interview: *"Untuk ditampilkan, boleh sedikit basi. Untuk memindahkan uang, wajib angka asli dari database."*
