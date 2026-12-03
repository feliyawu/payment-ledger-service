# Flow

## Flow transfer

Langkah 2 sampai 7 terjadi di satu transaksi database. Kalau satu langkah gagal, semuanya dibatalkan, termasuk klaim Idempotency-Key, jadi client boleh mencoba lagi dengan key yang sama.

```mermaid
flowchart TD
    A["1. POST /transfers + Idempotency-Key"] --> B{"2. Klaim key<br/>INSERT ... ON CONFLICT DO NOTHING"}
    B -- "key sudah ada" --> R{"payload sama?"}
    R -- ya --> R1["Replay jawaban lama<br/>201 + Idempotent-Replayed: true"]
    R -- tidak --> R2["409 Conflict"]
    B -- "key baru" --> C["3. Lock akun, ID kecil dulu<br/>SELECT ... FOR UPDATE"]
    C --> D{"4. Saldo cukup?"}
    D -- tidak --> X["422, ROLLBACK semua<br/>(termasuk klaim key)"]
    D -- ya --> E["5. Tulis journal entry + 2 ledger lines<br/>+ update accounts.balance"]
    E --> F["6. Tulis outbox_events"]
    F --> G["7. Simpan jawaban di idempotency_keys"]
    G --> H["8. COMMIT, lalu hapus cache Redis"]
    H --> I["9. 201 Created"]
```

Poin penting:

- **Langkah 2:** kalau dua request dengan key yang sama datang bersamaan, unique index membuat request kedua menunggu sampai yang pertama selesai.
- **Langkah 3–4:** saldo dicek *setelah* dikunci, bukan sebelumnya. Urutan kunci selalu ID kecil dulu.
- **Langkah 5:** trigger database menolak journal entry yang totalnya bukan 0.
- **Langkah 6:** event tidak langsung dikirim ke Kafka, supaya event hanya ada kalau transfernya benar-benar tersimpan.
- **Langkah 8:** cache Redis dihapus setelah COMMIT, supaya tidak ada yang menyimpan saldo yang mungkin di-rollback.

## Flow cek saldo

Redis hanya dipakai untuk *membaca* saldo supaya cepat. Pola ini disebut cache-aside.

```mermaid
flowchart LR
    A["GET /accounts/{id}/balance"] --> B{"Ada di Redis?"}
    B -- ya --> C["Kembalikan dari Redis"]
    B -- "tidak / Redis error" --> D["Baca Postgres"]
    D --> E["Simpan ke Redis, TTL 30 detik"]
    E --> F["Kembalikan saldo"]
```

Pengecekan "saldo cukup?" saat transfer tidak pernah memakai Redis; selalu membaca Postgres yang sudah dikunci. Kalau Redis mati, app tetap jalan dan langsung membaca Postgres (fail open).

## Flow rekonsiliasi

Untuk setiap akun, rekonsiliasi membandingkan `accounts.balance` dengan `SUM(ledger_lines.amount)`. Akun yang tidak cocok hanya dicatat, tidak diperbaiki otomatis, karena mismatch berarti ada bug yang harus diselidiki.

```mermaid
flowchart TD
    A["POST /reconciliations atau job jam 2 malam"] --> B{"pg_try_advisory_xact_lock"}
    B -- "sedang dipakai" --> X["409, langsung ditolak"]
    B -- "dapat lock" --> C["Bagi akun per 1000 ID"]
    C --> D1["Thread 1"] & D2["Thread 2"] & D3["Thread 3"] & D4["Thread 4"]
    D1 & D2 & D3 & D4 --> E["Gabung hasil:<br/>balance vs SUM(ledger_lines.amount)"]
    E --> F["Simpan run + mismatch, update metrik"]
```

- **Concurrent:** advisory lock memastikan hanya satu rekonsiliasi berjalan. Yang kedua langsung ditolak, tidak menunggu.
- **Parallel:** beberapa thread (default 4) mengecek chunk akun yang berbeda di waktu yang sama.
