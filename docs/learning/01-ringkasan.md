# Payment Ledger Service

Dec 1, 2026 · @Feli

## Ringkasan proyek

Payment Ledger Service adalah API buku besar (ledger) double-entry: setiap perpindahan uang dicatat sebagai baris yang tidak bisa diubah, dan saldo dihitung dari baris-baris itu. Semua 11 milestone sudah selesai dan masuk `main`; Docker Compose dan k6 lulus tes di Mac pada 30 Nov 2026.

Tujuannya ada dua:

- **Uang selalu benar:** double-entry, idempotency, dan konkurensi yang aman.
- **Kebiasaan production:** test, migrasi database, CI, observability, dan keputusan desain yang terdokumentasi (ADR 0001–0014).

| Lapisan | Teknologi |
| --- | --- |
| Bahasa dan framework | Java 21, Spring Boot 3, Maven |
| Database | PostgreSQL 16, migrasi Flyway (V1–V7) |
| Messaging dan cache | Kafka (outbox), Redis (cache saldo) |
| Observability | Micrometer + Prometheus, OpenTelemetry |
| Test | JUnit 5, Mockito, Testcontainers, k6 |
| Jalan lokal | Docker Compose lewat OrbStack |
| UI demo | React + Vite (Ledger Explorer) |

Tab lain di doc ini: **ERD & Database** (tabel dan contoh isi), **Flow** (alur transfer, cek saldo, rekonsiliasi), **Konsep Java** (parallel, concurrent, distributed), dan **Latihan** (pertanyaan untuk dijawab).

## Milestone dan PR

Semua milestone selesai. Kolom **Sudah dipelajari** adalah progres belajarmu: M1–M5 sudah dibahas, sedangkan M6–M11 dibuat Claude dan belum dipelajari.

| # | Milestone | Isi utama | PR | ADR | Sudah dipelajari |
| --- | --- | --- | --- | --- | --- |
| M1 | Kerangka proyek | Maven, Docker Compose, Flyway, CI, Testcontainers | – | – | Ya |
| M2 | Akun | Buat dan ambil akun, error RFC 7807 | – | 0001, 0002 | Ya |
| M3 | Ledger double-entry | Journal entry, ledger line hanya-tambah, trigger total 0 | – | 0003, 0004 | Ya |
| M4 | Transfer | Lock pesimis urut ID naik, saldo tidak boleh minus | #1 (refactor) | 0005, 0006, 0007 | Sebagian (Q2, Q3 belum) |
| M5 | Idempotency key | Replay request sama, 409 kalau isi beda | [#2](https://github.com/feliyawu/payment-ledger-service/pull/2) | 0008 | Sebagian (Q2 belum) |
| – | App di Docker | Dockerfile multi-stage, service `app` di Compose | [#3](https://github.com/feliyawu/payment-ledger-service/pull/3) | – | Belum |
| M6 | Rekonsiliasi paralel | Cek saldo cache vs ledger, advisory lock, thread pool | [#4](https://github.com/feliyawu/payment-ledger-service/pull/4) | 0009 | Belum |
| M7 | Outbox + Kafka | Event di tabel outbox, poller `SKIP LOCKED`, at-least-once | [#5](https://github.com/feliyawu/payment-ledger-service/pull/5) | 0010 | Belum |
| M8 | Redis cache | Cache-aside, hapus setelah commit, fail open | [#6](https://github.com/feliyawu/payment-ledger-service/pull/6) | 0011 | Belum |
| M9 | Observability | Metrik Prometheus, tracing OpenTelemetry | [#7](https://github.com/feliyawu/payment-ledger-service/pull/7) | 0012 | Belum |
| M10 | Load test + Cloud Run | Skenario k6, konfigurasi Cloud Run (belum di-deploy) | [#8](https://github.com/feliyawu/payment-ledger-service/pull/8) | 0013 | Belum |
| M11 | Ledger Explorer | UI demo React di `http://localhost:8080/` | [#9](https://github.com/feliyawu/payment-ledger-service/pull/9) | 0014 | Belum |

Setiap PR #3–#9 punya panduan belajar dan pertanyaan latihan di deskripsinya.

## Aturan domain

Tujuh aturan ini dijaga oleh kode Java **dan** oleh database, supaya bug di satu tempat tetap tertangkap di tempat lain.

| Aturan | Kenapa | Dijaga oleh |
| --- | --- | --- |
| Uang disimpan sebagai `BIGINT` satuan terkecil (sen) | `float`/`double` membuat pembulatan salah | Tipe kolom, ADR 0001 |
| Setiap transfer = 1 journal entry, minimal 2 ledger line, total 0 | Uang hanya pindah, tidak muncul atau hilang | Trigger DB yang dicek saat COMMIT |
| Ledger line hanya boleh ditambah | Riwayat bisa diaudit; koreksi lewat transaksi pembalik | Trigger DB menolak UPDATE/DELETE |
| Saldo cache di-update di transaksi yang sama | Cache tidak pernah beda dengan ledger | `LedgerService`, dicek rekonsiliasi |
| Akun CUSTOMER tidak boleh minus | Tidak boleh belanja melebihi saldo | Cek setelah lock + CHECK constraint |
| Setiap endpoint tulis wajib `Idempotency-Key` | Retry dari client tidak memindahkan uang dua kali | `IdempotencyService`, tabel `idempotency_keys` |
| Lock akun selalu urut ID naik | Mencegah deadlock | `LedgerService.lockInAscendingIdOrder` |
