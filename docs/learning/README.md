# Catatan belajar

Catatan belajar pribadi untuk project ini, dalam Bahasa Indonesia. Versi aslinya ada di Claude Docs
"Payment Ledger Service"; file di sini adalah salinan per 1 Des 2026 supaya bisa dibaca dari laptop lain.

| File | Isi |
|---|---|
| [01-ringkasan.md](01-ringkasan.md) | Tujuan project, tech stack, milestone M1–M11, aturan domain |
| [02-erd-database.md](02-erd-database.md) | ERD 7 tabel dan contoh isi |
| [03-flow.md](03-flow.md) | Flow transfer, cek saldo, rekonsiliasi |
| [04-konsep-java.md](04-konsep-java.md) | Parallel, concurrent, distributed di project ini |
| [05-tools.md](05-tools.md) | Maven, Tomcat, HikariCP, Kafka, Redis, observability, latency |
| [06-docker-rekonsiliasi-outbox-redis.md](06-docker-rekonsiliasi-outbox-redis.md) | Pelajaran PR #3–#6 |
| [07-latihan.md](07-latihan.md) | Pertanyaan latihan dan review jawaban |
| [08-observability-praktik.md](08-observability-praktik.md) | Hasil praktik PR #7 (belum dibaca) |

## Ringkasan 1 Des 2026

Sudah dipelajari: review latihan M4/M5, idempotency key, tools dan fungsinya, PR #3 Docker (praktik),
PR #4 rekonsiliasi, PR #5 outbox, PR #6 Redis cache.

Berikutnya: baca bagian Observability di `05-tools.md` dan `08-observability-praktik.md`,
jawab latihan PR #7, lalu PR #8 (k6 dan Cloud Run) dan PR #9 (Ledger Explorer).
