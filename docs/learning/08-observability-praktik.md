# Observability: praktik PR #7

Praktik 1 Des 2026 dengan `TRACING_SAMPLING_PROBABILITY=1.0 docker compose --profile observability up -d`.
Default-nya `0.0`, jadi tanpa variabel ini Jaeger tidak menerima trace.

## Transaksi yang dikirim

| Aksi | Hasil |
|---|---|
| Funding → Feli 10.000 | 201 |
| Feli → Giolie 2.000 | 201 |
| Kirim ulang dengan key yang sama | 201, replay (uang tidak pindah dua kali) |
| Feli → Giolie 999.999 | 422, saldo tidak cukup |
| 20 transfer kecil @ 10 | semuanya 201 |

Saldo akhir Feli 7.800 (10.000 − 2.000 − 200).

## Metrik (`/actuator/prometheus`, Prometheus di http://localhost:9090)

| Metrik | Nilai | Artinya |
|---|---|---|
| `ledger_idempotency_replays_total` | 1 | Request dobel terdeteksi |
| `ledger_outbox_published_total` | 22 | 22 transfer yang memindahkan uang = 22 event. Replay dan transfer gagal tidak membuat event |
| `ledger_outbox_pending` | 14 → 0 | Sesaat ada 14 event di outbox; beberapa detik kemudian semuanya terkirim |
| `ledger_outbox_publish_failures_total` | 0 | Kafka sehat |
| `ledger_reconciliation_mismatches` | 0 | Tidak ada saldo selisih (> 0 = alert) |

Latency `POST /transfers`: 23 request sukses, rata-rata sekitar 12 ms, maksimum 67 ms (request pertama).

## Tracing (Jaeger di http://localhost:16686)

Setiap trace baru berisi **1 span**: `http post /transfers` sekitar 7 ms, tanpa rincian di dalamnya.
Query database dan pengiriman ke Kafka belum dilacak. Trace transfer dan trace job
`outbox-publisher` terpisah, karena outbox mengirim event di thread lain setelahnya.

Ide fitur berikutnya: tambah `datasource-micrometer` supaya setiap query SQL muncul sebagai span.

## Latihan PR #7

1. Apa beda metrik dan trace? Beri satu contoh pertanyaan yang hanya bisa dijawab masing-masing.
2. `ledger_outbox_pending` terus naik selama 10 menit. Apa kemungkinan penyebabnya?
3. Kenapa yang dipantau p95/p99, bukan rata-rata latency?
4. Kenapa `TRACING_SAMPLING_PROBABILITY` di production biasanya tidak 1.0?
