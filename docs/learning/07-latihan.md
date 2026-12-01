# Latihan

Jawab dengan kata-katamu sendiri, tulis langsung di bawah tiap pertanyaan. Centang kalau Claude sudah mereview jawabanmu.

## Pertanyaan terbuka

- [x] **M4 Q2 – Cek dulu, baru kunci.** Saldo Alice 100. Dua transfer 80 datang bersamaan. Kodenya mengecek saldo dulu, baru mengunci dan mengurangi. Apa yang salah, dan berapa saldo akhirnya?
- [x] **M4 Q3 – Urutan lock.** Transfer A: akun 5 ke akun 2. Transfer B: akun 2 ke akun 5, bersamaan. Masing-masing mengunci pengirim dulu. Apa yang terjadi, dan kenapa "kunci ID kecil dulu" memperbaikinya?
- [x] **M5 Q2 – Key yang sama bersamaan.** Dua request dengan Idempotency-Key yang sama datang bersamaan dan keduanya menjalankan `INSERT … ON CONFLICT DO NOTHING`. Kenapa uang hanya pindah sekali, dan apa yang ditunggu request kedua?

## Review jawaban (1 Des 2026)

| Soal | Jawabanmu | Nilai | Yang kurang |
| --- | --- | --- | --- |
| M4 Q2 | Lost update, 160 terkirim karena dua-duanya membaca 100 | Hampir benar | Nama tepatnya *race condition* (check-then-act). Saldo akhir 20 padahal 160 keluar, jadi 80 tercipta dari udara. |
| M4 Q3 (coba 1) | Deadlock; A kunci akun 2, B kunci akun 5 | Setengah benar | Terbalik: A kunci akun 5, B kunci akun 2. Belum menjawab kenapa urutan ID kecil memperbaikinya. |
| M4 Q3 (coba 2) | A kunci akun 2, B menunggu sampai A selesai | Benar | B menunggu di lock pertama tanpa memegang apa pun, jadi tidak ada lingkaran saling tunggu. |
| M5 Q2 (coba 1) | Request kedua dapat error same request | Belum benar | Error 409 hanya kalau isinya beda. |
| M5 Q2 (coba 2) | Menunggu request pertama selesai, menerima 0 (do nothing) | Hampir benar | "0 baris" adalah hasil di dalam database. Client menerima jawaban yang sama dengan request pertama: 201 + `Idempotent-Replayed: true`. |

## Urutan belajar berikutnya

Satu PR per sesi: baca panduan belajar di deskripsi PR, Claude jelaskan kodenya, lalu kamu jawab pertanyaannya.

1. PR #3 – App di Docker (Dockerfile multi-stage)
2. PR #4 – M6 rekonsiliasi paralel
3. PR #5 – M7 outbox + Kafka
4. PR #6 – M8 Redis cache
5. PR #7 – M9 observability
6. PR #8 – M10 k6 dan Cloud Run
7. PR #9 – M11 Ledger Explorer
