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

### Tambahan 2 Des: advisory xact lock dan query pembanding

**Advisory lock** = kunci yang menempel ke sebuah angka (`4_242_001`), bukan ke baris tabel, karena yang dikunci adalah pekerjaan rekonsiliasinya. Disimpan di PostgreSQL, jadi berlaku untuk semua instance; `synchronized` di Java hanya berlaku di satu JVM.

| Bagian nama | Arti | Kenapa |
| --- | --- | --- |
| `try` | Coba sekali, tidak menunggu | Run kedua langsung ditolak 409, tidak mengantre |
| `advisory` | Kunci kesepakatan berupa angka | Tidak ada baris yang pas untuk dikunci |
| `xact` | Lepas otomatis saat commit atau rollback | Run yang gagal tidak meninggalkan kunci tersangkut |

Tanpa `xact` (session lock), kunci bertahan sampai koneksi ditutup atau `pg_advisory_unlock`. Kalau run gagal karena exception dan unlock terlewat, koneksi kembali ke pool HikariCP dalam keadaan hidup, jadi kuncinya tersangkut dan rekonsiliasi tidak bisa jalan lagi. `@Transactional` di `reconcile()` menentukan berapa lama kunci hidup.

**Query pembanding**: `a.balance` vs `coalesce(sum(l.amount), 0)` dengan `left join`, per chunk ID. `left join` + `coalesce` supaya akun tanpa mutasi tetap dicek (derived = 0). Satu statement = satu potret konsisten; dua query terpisah bisa membaca saldo sebelum transfer dan mutasi sesudahnya, lalu melaporkan selisih palsu.

Versi interview: *"Saya memakai pg\_try\_advisory\_xact\_lock supaya hanya satu rekonsiliasi berjalan di semua instance. Kuncinya di PostgreSQL, bukan di JVM; try langsung menolak dengan 409, dan xact lepas otomatis saat commit atau rollback, jadi kegagalan tidak meninggalkan kunci tersangkut."*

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

### Tambahan 2 Des: SKIP LOCKED dan @Transactional

Analogi **kurir dan label nama**: `FOR UPDATE` = menempel label nama di paket yang diambil; transaksi = satu shift kerja, label dicabut saat shift selesai (commit). `SKIP LOCKED` = kurir lain tidak menunggu, langsung ambil paket yang belum berlabel. Jadi 2 instance bisa poll satu tabel: A ambil event 1–100, B ambil 101–200, tanpa duplikat dan tanpa menunggu.

|  | Dengan `@Transactional` | Tanpa `@Transactional` |
| --- | --- | --- |
| Kunci dilepas | Setelah semua event dikirim dan dicentang | Langsung setelah SELECT selesai |
| 2 instance | Ambil baris berbeda | Bisa ambil baris yang sama → duplikat |
| `published_at` tersimpan | Ya, saat commit | Tidak pernah → terkirim berulang tanpa henti |

**Event gagal tidak ditandai.** `markPublished` ada setelah `try/catch`; saat `send` error, `break` keluar dari loop sebelum baris itu. Event sebelumnya tetap di-commit, event yang gagal tetap NULL dan dicoba lagi 0,5 detik kemudian. `markPublished` hanya mengubah objek di memori; `UPDATE` ke database terjadi saat commit (dirty checking).

**Partial index** `WHERE published_at IS NULL`: hanya berisi event yang belum terkirim, jadi tetap kecil walau tabel berisi jutaan event lama. Query poller dan metrik `ledger_outbox_pending` tetap cepat.

**Trade-off urutan:** dengan 2 instance, urutan global tidak dijamin. Key Kafka = ID akun, jadi urutan terjaga per akun, dan itu yang dibutuhkan consumer.

Versi interview: *"Saya memakai SELECT … FOR UPDATE SKIP LOCKED supaya beberapa instance bisa mem-poll satu tabel outbox tanpa duplikat dan tanpa saling menunggu. Kuncinya bertahan sampai commit, jadi kalau server mati, barisnya terlepas dan dicoba lagi."*

## PR #6: Redis balance cache

Analogi: Postgres = buku tabungan resmi di bank, Redis = catatan tempel di kulkas. Cepat dibaca, tapi bisa basi. Polanya **cache-aside**: baca Redis; kalau kosong, baca Postgres lalu simpan ke Redis selama 30 detik.

1. **Transfer tidak pernah membaca Redis.** Cek saldo cukup selalu ke Postgres dengan akun terkunci. Cache bisa lebih besar dari saldo asli, dan saldo bisa jadi minus.
2. **Hapus cache setelah commit.** Kalau dihapus sebelum commit, pembaca lain bisa mengisi ulang cache dengan angka lama sebelum transfer selesai.
3. **Fail open.** Error Redis dianggap cache kosong; app membaca Postgres. Redis mati → lebih lambat, tidak pernah salah atau error.
4. **TTL 30 detik** sebagai jaring pengaman: angka basi paling lama hidup 30 detik.

**Celah yang tersisa (ADR 0011):** pembaca yang mengambil angka lama tepat sebelum commit bisa menyimpannya ke Redis tepat setelah cache dihapus. Angka basi itu hidup sampai TTL habis, karena itu Redis hanya untuk tampilan.

Contoh: Feli cek saldo, 5 detik kemudian transfer 20, lalu cek lagi. Cek kedua membaca Postgres, karena cache dihapus saat transfer commit, lalu angka barunya disimpan lagi ke Redis.

Versi interview: *"Untuk ditampilkan, boleh sedikit basi. Untuk memindahkan uang, wajib angka asli dari database."*

### Tambahan 2 Des: afterCommit

Analogi **titip pesan ke resepsionis**: "buang catatan di kulkas, tapi hanya setelah buku tabungan resmi selesai diperbarui." `evictAfterCommit` tidak menghapus apa pun saat dipanggil; ia mendaftarkan callback lewat `TransactionSynchronizationManager.registerSynchronization`, dan Spring menjalankan `afterCommit()` tepat setelah COMMIT berhasil.

- **Kenapa tidak cukup hapus di baris terakhir `post()`:** commit terjadi setelah method selesai (setelah `return`), jadi baris terakhir pun masih sebelum commit. Pembaca lain bisa membaca angka lama dari Postgres dan menyimpannya lagi ke Redis.
- **Transfer gagal (rollback):** `afterCommit()` tidak dipanggil. Benar, karena saldo tidak berubah dan cache masih sesuai.
- **Tanpa transaksi** (unit test): langsung dihapus, karena tidak ada commit yang ditunggu.
- `List.copyOf(accountIds)`: simpan salinan, karena callback baru jalan nanti.

Versi interview: *"Saya menghapus cache lewat TransactionSynchronization.afterCommit. Commit terjadi setelah method selesai, jadi hapus di baris terakhir pun masih terlalu cepat. Kalau rollback, callback tidak dipanggil, dan itu benar karena data tidak berubah."*
