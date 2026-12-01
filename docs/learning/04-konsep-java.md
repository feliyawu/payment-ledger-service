# Konsep Java

Project ini menyentuh ketiga topik kursus: **parallel = kecepatan, concurrent = kebenaran data, distributed = tetap jalan walau ada mesin yang gagal.** Konsepnya sama dengan di kursus, tapi kebanyakan dijalankan oleh PostgreSQL dan Kafka, bukan oleh tool bawaan Java.

| Topik | Pertanyaan utama | Contoh di ledger |
| --- | --- | --- |
| Parallel | Bagaimana memakai banyak core supaya satu pekerjaan selesai lebih cepat? | Rekonsiliasi men-scan chunk akun di beberapa thread |
| Concurrent | Bagaimana tetap benar saat banyak proses menyentuh data yang sama? | Transfer, row lock, urutan lock, idempotency |
| Distributed | Bagaimana beberapa mesin bekerja sama walau jaringan bisa gagal? | Outbox + Kafka, Redis cache, retry client |

## Apa itu ledger line

Ledger line adalah satu baris di buku catatan keuangan: **akun mana, dan berapa uang masuk (+) atau keluar (−).** Angka lama tidak pernah diubah; setiap perpindahan uang menambah baris baru.

- Satu transfer = 1 journal entry berisi 2 ledger line: pengirim −amount, penerima +amount.
- Total satu journal entry selalu 0, artinya uang hanya pindah. Inilah yang disebut double-entry.
- Saldo = jumlah semua ledger line akun itu. Kolom `accounts.balance` hanya salinan cepat dari angka ini.
- Kalau ada kesalahan, buat transaksi pembalik. Jangan ubah baris lama.

Contoh lengkap ada di tab ERD & Database.

## Parallel: rekonsiliasi (M6)

Rekonsiliasi membagi akun per rentang ID, lalu 4 thread mengecek rentang yang berbeda di waktu yang sama. Seperti 4 orang menghitung tumpukan dokumen yang berbeda, lalu hasilnya digabung. Kodenya ada di `ReconciliationService.scanInParallel`.

```java
for (long from = range.minId(); from <= range.maxId(); from += chunkSize) {
    chunks.add(() -> scanChunk(chunkFrom, chunkTo));        // 1. pecah jadi task
}
try (ExecutorService pool = Executors.newFixedThreadPool(parallelism)) {   // 2. N thread
    for (Future<ChunkResult> future : pool.invokeAll(chunks)) {            // 3. jalankan, tunggu semua
        results.add(future.get());                                          // 4. kumpulkan hasil
    }
}
```

| Konsep kursus | Di kode ini |
| --- | --- |
| Task parallelism dengan Future | Setiap chunk adalah `Callable`; `invokeAll` = pola async…finish |
| Data parallelism | Pekerjaan sama, potongan data berbeda (rentang ID) |
| Map-reduce | Tiap chunk cari mismatch (map), lalu digabung dan diurutkan (reduce) |
| Tanpa shared mutable state | Tiap chunk mengembalikan hasilnya sendiri, jadi tidak perlu lock |
| Hukum Amdahl | Bottleneck di database, jadi `parallelism` kecil (default 4) |

Tomcat juga paralel: setiap HTTP request diproses di thread sendiri. Itu sebabnya 100 transfer bisa datang di detik yang sama.

## Concurrent: transfer dan idempotency (M4, M5)

Saldo Alice 100, dan dua transfer masing-masing 80 datang bersamaan. Kalau keduanya membaca "100, cukup!" lalu sama-sama mengurangi, uang keluar 160. Solusinya kunci (lock), seperti kunci toilet: hanya satu yang boleh masuk, dan yang kedua menunggu lalu melihat saldo tinggal 20.

| Konsep kursus | Di project ini | Tempat |
| --- | --- | --- |
| Race condition / lost update | Dua transfer membaca saldo yang sama, satu update hilang | – |
| Critical section / lock | `SELECT … FOR UPDATE` mengunci baris akun | `AccountRepository` |
| Check-then-act di dalam lock | Lock dulu, baru cek saldo cukup | `LedgerService.post` |
| Cegah deadlock dengan urutan lock | Selalu kunci ID terkecil dulu (`TreeSet`) | `LedgerService.post` |
| Atomicity | `@Transactional`: semua commit atau semua rollback | `LedgerService.post` |
| `tryLock()` | `pg_try_advisory_xact_lock`: rekonsiliasi kedua langsung 409 | `ReconciliationService` |
| Mutual exclusion per key | Unique index + `ON CONFLICT DO NOTHING` | `IdempotencyRecordRepository` |
| Atomic variable | `AtomicInteger lastMismatchCount` dibaca thread metrik | `ReconciliationService` |
| Aritmatika aman | `Math.addExact` menolak overflow | `LedgerService.post` |

**Kenapa tidak pakai `synchronized`?** Lock Java hanya melindungi thread di dalam satu JVM. Di production bisa ada 3 instance app, dan `synchronized` di instance A tidak menghalangi instance B. Database adalah satu-satunya tempat yang dipakai bersama, jadi lock harus ada di sana.

## Distributed: outbox, Kafka, Redis, retry (M5, M7, M8)

App berbicara dengan Postgres, Kafka, dan Redis, yang masing-masing adalah mesin berbeda, dan pesan bisa hilang di jalan. Setiap baris di bawah adalah satu masalah sistem terdistribusi beserta solusinya di project ini.

| Masalah | Solusi di project | Konsep |
| --- | --- | --- |
| Response hilang, client klik lagi, uang pindah 2 kali? | `Idempotency-Key`: request kedua dapat jawaban lama | Retry aman |
| Tidak bisa commit ke Postgres **dan** Kafka sekaligus (dual write) | Event ditulis ke `outbox_events` di transaksi yang sama, lalu dikirim poller | Transactional outbox |
| Banyak instance polling outbox bersamaan | `FOR UPDATE SKIP LOCKED` | Pembagian kerja tanpa bentrok |
| Kafka terima pesan tapi DB gagal mencatat "terkirim" | Pesan dikirim ulang; consumer buang duplikat pakai `eventId` | At-least-once delivery |
| Event satu akun harus berurutan | Key Kafka = account ID, jadi satu partisi | Ordering per key |
| Salinan saldo di Redis bisa basi | Hapus cache setelah COMMIT; cek uang tidak pernah baca cache | Konsistensi cache |
| Redis mati | Langsung baca dari Postgres (fail open) | Partial failure |
| Request lewat banyak service | OpenTelemetry tracing | Observability terdistribusi |

Kursus fokus pada tool Java di memori (ForkJoin, `synchronized`, actor, MPI, Spark). Backend dengan banyak instance memakai ide yang sama, tapi menjalankannya di database dan message broker.
