# Latihan

Jawab dengan kata-katamu sendiri, tulis langsung di bawah tiap pertanyaan. Centang kalau Claude sudah mereview jawabanmu.

## Pertanyaan terbuka

- [x] **M4 Q2 – Cek dulu, baru kunci.** Saldo Alice 100. Dua transfer 80 datang bersamaan. Kodenya mengecek saldo dulu, baru mengunci dan mengurangi. Apa yang salah, dan berapa saldo akhirnya?
- [x] **M4 Q3 – Urutan lock.** Transfer A: akun 5 ke akun 2. Transfer B: akun 2 ke akun 5, bersamaan. Masing-masing mengunci pengirim dulu. Apa yang terjadi, dan kenapa "kunci ID kecil dulu" memperbaikinya?
- [x] **M5 Q2 – Key yang sama bersamaan.** Dua request dengan Idempotency-Key yang sama datang bersamaan dan keduanya menjalankan `INSERT … ON CONFLICT DO NOTHING`. Kenapa uang hanya pindah sekali, dan apa yang ditunggu request kedua?
- [ ] **M7 Q1 – Tanpa @Transactional.** Apa yang terjadi kalau publishBatch() tidak memakai @Transactional?
- [ ] **M6 Q1 – xact atau bukan.** Kenapa pg\_try\_advisory\_xact\_lock, bukan pg\_try\_advisory\_lock? Apa yang terjadi kalau rekonsiliasi gagal di tengah jalan?
- [ ] **M8 Q1 – Transfer gagal.** Kenapa tidak apa-apa kalau afterCommit() tidak dipanggil saat transfer gagal (rollback)?
- [ ] **PR #3 Q1 – Urutan layer.** Kalau hanya 1 file Java berubah, langkah mana yang dijalankan ulang dan mana yang CACHED? Kenapa urutan COPY pom.xml sebelum COPY src penting?
- [ ] **M9 Q1 – Pilih jenis metrik.** (1) transfer ditolak karena saldo kurang, (2) koneksi DB yang sedang dipakai, (3) lama satu run rekonsiliasi dan run paling lambat.
- [ ] **M9 Q2 – Kafka mati 1 jam.** Dari 4 metrik bisnis, mana yang bergerak dan ke arah mana?
- [ ] **M9 Q3 – Label accountId.** Teman mengusulkan label accountId di metrik jumlah transfer. Apa jawabanmu?
- [ ] **M9 Q4 – Latency saat Kafka mati.** Kenapa latency transfer tidak naik dan semua tetap 201? Apa yang terlewat kalau hanya memantau latency dan error HTTP?
- [ ] **M9 Q5 – p99 transfer naik ke 2 detik.** Apa langkahmu di Prometheus, lalu di Jaeger, dan apa keterbatasan trace kita sekarang?
- [ ] **M10 Q1 – Loop vs arrival-rate.** Server tiba-tiba lambat. Di mode loop (10 VU), kenapa jumlah request yang masuk malah turun, dan kenapa itu buruk untuk load test?
- [ ] **M11 Q1 – Cek saldo di UI.** Teman mengusulkan UI mengambil saldo dulu dan mematikan tombol Send kalau saldo kurang, supaya user tidak pernah melihat 422. Setuju atau tidak? Kenapa?
- [ ] **M10 Q2 – Cloud Run selalu menyala.** Kenapa di Cloud Run perlu `minScale: 1` dan CPU selalu menyala, padahal biaya tetap jalan walaupun tidak ada user?

## Review jawaban (1 Des 2026)

| Soal | Jawabanmu | Nilai | Yang kurang |
| --- | --- | --- | --- |
| M4 Q2 | Lost update, 160 terkirim karena dua-duanya membaca 100 | Hampir benar | Nama tepatnya *race condition* (check-then-act). Saldo akhir 20 padahal 160 keluar, jadi 80 tercipta dari udara. |
| M4 Q3 (coba 1) | Deadlock; A kunci akun 2, B kunci akun 5 | Setengah benar | Terbalik: A kunci akun 5, B kunci akun 2. Belum menjawab kenapa urutan ID kecil memperbaikinya. |
| M4 Q3 (coba 2) | A kunci akun 2, B menunggu sampai A selesai | Benar | B menunggu di lock pertama tanpa memegang apa pun, jadi tidak ada lingkaran saling tunggu. |
| M5 Q2 (coba 1) | Request kedua dapat error same request | Belum benar | Error 409 hanya kalau isinya beda. |
| M5 Q2 (coba 2) | Menunggu request pertama selesai, menerima 0 (do nothing) | Hampir benar | "0 baris" adalah hasil di dalam database. Client menerima jawaban yang sama dengan request pertama: 201 + `Idempotent-Replayed: true`. |
| M7 Q1 (2 Des) | Batch harus diselesaikan dalam satu transaksi; tanpa itu ID milik A bisa diambil B dan terus berulang | Hampir benar | Sebutkan alasannya: kunci FOR UPDATE lepas tepat setelah SELECT (duplikat), dan published\_at tidak pernah tersimpan karena tidak ada commit (terkirim berulang tanpa henti). |
| M6 Q1 (2 Des) | Tanpa xact, kunci tertahan sampai koneksi ditutup atau unlock manual, jadi rekonsiliasi tidak pernah bisa jalan lagi | Benar | Detail: kalau proses app mati total, koneksi tertutup dan kunci ikut lepas. Bahayanya saat run gagal karena exception: unlock terlewat, koneksi kembali ke pool HikariCP masih hidup, kunci tersangkut. Versi xact lepas otomatis saat rollback. |
| M8 Q1 (2 Des) | Cache saldo di Redis masih sesuai dengan database | Benar | Sebutkan juga sebabnya: rollback membatalkan semua perubahan, jadi saldo di database tidak berubah dan cache tidak perlu dihapus. |
| PR #3 Q1 (2 Des) | pom.xml lebih jarang berubah daripada src, jadi langkah pom.xml CACHED dan hanya src yang dijalankan ulang | Benar | Lebih tepat: COPY src dan SEMUA langkah sesudahnya diulang (mvnw package, lalu COPY app.jar di tahap 2). Download library (759 detik) CACHED, jadi build ulang sekitar 80 detik, bukan 842. |
| M9 Q1 (2 Des) | (1) counter, hanya naik; (2) gauge, naik turun sesuai beban; (3) histogram, mencatat setiap run bukan rata-rata | Benar | (1) yang dilihat rate-nya, lonjakan bisa jadi alert. (3) rekonsiliasi adalah job, bukan request, dan hanya 1 run per malam: p99 dari sedikit data tidak bermakna. Pakai Timer (count, total, max) atau gauge durasi run terakhir. |
| M9 Q2 (2 Des) | ledger\_outbox\_pending (gauge) terus naik | Hampir benar | Kurang satu: rate(ledger\_outbox\_publish\_failures\_total) juga > 0, karena publisher terus mencoba dan gagal (sekitar 1x per 10 detik karena timeout send). Mismatches tetap 0 dan replays tidak berubah: uang tetap benar, hanya pengumumannya terlambat. |
| M9 Q3 (2 Des) | High cardinality: satu deret per ID akun, memori Prometheus habis; label hanya untuk nilai sedikit dan terbatas | Benar | Tambahkan alternatifnya: transfer per akun dilihat dari database (ledger\_lines), log, atau trace, bukan dari metrik. |
| M9 Q4 (2 Des) | Transfer hanya mengisi outbox, bukan ke Kafka; request selalu 201 sehingga tidak sadar Kafka mati | Benar | Lengkapnya: pengiriman ke Kafka terjadi di background oleh OutboxPublisher, terpisah dari request. Yang terlewat: event menumpuk dan consumer (notifikasi) terlambat. Hanya ledger\_outbox\_pending dan rate failures yang menangkapnya (terbukti di praktik: pending 0 → 20). |
| M9 Q5 (2 Des) | Prometheus: tahu endpoint mana yang lambat. Jaeger: tahu bagian flow mana yang lambat, tapi sekarang belum bisa melihat bagian-bagiannya | Hampir benar | Jaeger sekarang menunjukkan request MANA yang lambat (trace ID, jam, durasi), bukan bagian flow-nya: hanya 1 span. Langkah konkret: (1) Prometheus histogram\_quantile(0.99, sum by (le, uri) …) → /transfers 1,5 dtk; (2) Jaeger Operation http post /transfers + Min Duration 1s → trace 3,7 dtk; (3) butuh span JDBC (datasource-micrometer) untuk melihat 3,6 dtk habis di SELECT … FOR UPDATE. |
| M10 Q1 (2 Des) | 10 pelanggan harus menunggu pesanan selesai baru bisa memesan lagi, jadi terlihat aman-aman saja | Benar | Tambahkan kenapa buruk: pengguna asli tidak ikut menunggu, mereka terus datang. Di produksi antrian menumpuk dan latency meledak, tapi test loop tidak pernah menunjukkannya. Istilahnya coordinated omission. constant-arrival-rate menjaga laju tetap, jadi antrian dan dropped\_iterations terlihat. |
| M11 Q1 (2 Des) | Dua user di panel Transfer sama-sama melihat saldo 100, padahal hanya satu transfer yang akan berhasil; UX-nya kurang | Hampir benar | Race condition-nya tepat (check-then-act, M4 Q2). Tambahkan kesimpulannya: tidak setuju. (1) Cek di UI basi, jadi 422 tetap bisa muncul; yang menjamin benar adalah lock di backend. (2) k6, curl, Cloud Scheduler tidak lewat UI. (3) Aturan jadi dobel dan bisa beda: akun SYSTEM boleh minus, UI salah menolak top-up. UI boleh menampilkan saldo sebagai info, tapi keputusan tetap di backend. |
| M10 Q2 (3 Des) | Ada kode yang berjalan selain request, yaitu mengirim pesan ke Kafka setiap 0,5 detik, jadi server dan CPU harus selalu menyala | Benar | Tambahkan job terjadwal sebagai contoh kedua, dan trade-off-nya: biaya tetap jalan walaupun sepi. Alternatif: pindahkan poller ke Cloud Run Job supaya service bisa scale ke nol. |

## Urutan belajar berikutnya

Satu PR per sesi: baca panduan belajar di deskripsi PR, Claude jelaskan kodenya, lalu kamu jawab pertanyaannya.

1. PR #3 – App di Docker (Dockerfile multi-stage)
2. PR #4 – M6 rekonsiliasi paralel
3. PR #5 – M7 outbox + Kafka
4. PR #6 – M8 Redis cache
5. PR #7 – M9 observability
6. PR #8 – M10 k6 dan Cloud Run
7. PR #9 – M11 Ledger Explorer
