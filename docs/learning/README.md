# Catatan belajar

Catatan belajar pribadi untuk project ini, dalam Bahasa Indonesia. Versi aslinya ada di Claude Docs
"Payment Ledger Service"; file di sini adalah salinan per 3 Des 2026 supaya bisa dibaca dari laptop lain.

| File | Isi |
|---|---|
| [01-ringkasan.md](01-ringkasan.md) | Tujuan project, tech stack, milestone M1–M11, aturan domain |
| [02-erd-database.md](02-erd-database.md) | ERD 7 tabel dan contoh isi |
| [03-flow.md](03-flow.md) | Flow transfer, cek saldo, rekonsiliasi |
| [04-konsep-java.md](04-konsep-java.md) | Parallel, concurrent, distributed di project ini |
| [05-tools.md](05-tools.md) | Maven, Tomcat, HikariCP, Kafka, Redis, observability, metrik, Jaeger, k6, Ledger Explorer, Cloud Run |
| [06-docker-rekonsiliasi-outbox-redis.md](06-docker-rekonsiliasi-outbox-redis.md) | Pelajaran PR #3–#6 + tambahan advisory lock, SKIP LOCKED, afterCommit |
| [07-latihan.md](07-latihan.md) | Pertanyaan latihan dan review jawaban |
| [08-observability-praktik.md](08-observability-praktik.md) | Hasil praktik PR #7 (1 Des) |

## Progres belajar

- **1 Des:** review latihan M4/M5, idempotency key, tools dan fungsinya, PR #3 Docker (praktik),
  PR #4 rekonsiliasi, PR #5 outbox, PR #6 Redis cache, PR #7 praktik observability.
- **2 Des:** jenis metrik, metrik bisnis dan alert, Prometheus (+ eksperimen Kafka mati), Jaeger,
  k6, Ledger Explorer; latihan M6–M11 dijawab dan direview.
- **3 Des:** Cloud Run (bagian kedua M10). Semua milestone M1–M11 sudah dipelajari.

Opsional berikutnya: ulang 4 jawaban "Hampir benar" (M7 Q1, M9 Q2, M9 Q5, M11 Q1), atau belajar sambil
membangun fitur (span JDBC, trace lewat outbox, Kafka consumer, transfer dengan biaya admin).
