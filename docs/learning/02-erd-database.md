# ERD & Database

Database punya 7 tabel. Panah menunjuk ke sisi "banyak" (N): satu akun punya banyak ledger line, dan satu journal entry punya minimal 2 ledger line.

```mermaid
erDiagram
    accounts ||--o{ ledger_lines : "punya banyak"
    journal_entries ||--|{ ledger_lines : "minimal 2"
    reconciliation_runs ||--o{ reconciliation_mismatches : "menemukan"
    accounts ||--o{ reconciliation_mismatches : "tidak cocok"
    accounts {
        bigint id PK
        varchar name
        varchar type "CUSTOMER atau SYSTEM"
        char currency
        bigint balance "saldo cache (V4)"
        timestamptz created_at
    }
    journal_entries {
        bigint id PK
        varchar description
        timestamptz created_at
    }
    ledger_lines {
        bigint id PK
        bigint journal_entry_id FK
        bigint account_id FK
        bigint amount "+ masuk, - keluar"
        timestamptz created_at
    }
    idempotency_keys {
        varchar idempotency_key PK
        char request_hash "SHA-256"
        int response_status
        text response_body
        varchar response_location
        timestamptz created_at
    }
    reconciliation_runs {
        bigint id PK
        timestamptz started_at
        timestamptz finished_at
        int accounts_checked
        int mismatch_count
    }
    reconciliation_mismatches {
        bigint id PK
        bigint run_id FK
        bigint account_id FK
        bigint cached_balance
        bigint derived_balance
    }
    outbox_events {
        bigint id PK
        uuid event_id UK
        varchar event_type
        varchar aggregate_id "Kafka key"
        text payload
        timestamptz created_at
        timestamptz published_at "NULL = belum terkirim"
    }
```

## Penjelasan tiap tabel

Uang hanya ada di 3 tabel pertama. Empat tabel lainnya menjaga keamanan dan keandalan. Semua tabel dibuat lewat migrasi Flyway V2–V7.

| Tabel | Isinya | Kolom penting | Migrasi |
| --- | --- | --- | --- |
| `accounts` | Rekening | `type` (CUSTOMER tidak boleh minus, SYSTEM boleh), `balance` (saldo cache) | V2, V4 |
| `journal_entries` | Satu transaksi, misalnya "Alice kirim 2.500 ke Bob" | `description` | V3 |
| `ledger_lines` | Baris uang masuk (+) atau keluar (−) per akun | `journal_entry_id`, `account_id`, `amount` | V3 |
| `idempotency_keys` | Ingatan server: key mana sudah dipakai, untuk request apa, jawabannya apa | `request_hash`, `response_body` | V5 |
| `reconciliation_runs` | Satu kali audit saldo | `accounts_checked`, `mismatch_count` | V6 |
| `reconciliation_mismatches` | Akun yang saldonya tidak cocok di audit itu | `cached_balance`, `derived_balance` | V6 |
| `outbox_events` | Kotak surat keluar untuk Kafka | `event_id`, `payload`, `published_at` (NULL = belum terkirim) | V7 |

`idempotency_keys` dan `outbox_events` sengaja tidak punya foreign key. Keduanya hanya menyimpan teks (hash, JSON), bukan relasi ke tabel uang.

## Contoh isi tabel

Funding (SYSTEM) kirim 10.000 ke Alice, lalu Alice kirim 2.500 ke Bob. Ini data asli dari tes 30 Nov 2026.

**`ledger_lines`**

| id | journal\_entry\_id | Akun | amount |
| --- | --- | --- | --- |
| 1 | 1 | Funding | −10.000 |
| 2 | 1 | Alice | +10.000 |
| 3 | 2 | Alice | −2.500 |
| 4 | 2 | Bob | +2.500 |

**`accounts`**

| Akun | balance | Dihitung dari ledger line |
| --- | --- | --- |
| Funding | −10.000 | −10.000 (boleh minus, akun SYSTEM) |
| Alice | 7.500 | +10.000 − 2.500 |
| Bob | 2.500 | +2.500 |

Setiap journal entry totalnya 0: uang hanya pindah, tidak muncul dan tidak hilang.
