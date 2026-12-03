# Tools

Setiap tool di project ini dan perannya, dijelaskan dengan analogi sederhana.

## Build & runtime

| Tool | Analogi | Fungsinya di project ini |
| --- | --- | --- |
| **Maven** (`pom.xml`) | Pengelola proyek, mirip npm di JavaScript | Download library, compile, jalankan test, bungkus jadi `app.jar`. Satu perintah: `./mvnw verify` |
| **mvnw** (Maven Wrapper) | Pembungkus Maven | Semua orang memakai versi Maven yang sama tanpa install Maven sendiri |
| **npm** | Pengelola proyek JavaScript | Build UI React. Maven memanggil npm lewat `frontend-maven-plugin` |
| **Tomcat** | Kantor CS; setiap thread = satu petugas CS | Web server di port 8080. Satu thread menangani satu request; pool default 200 thread |
| **HikariCP** | Antrean taksi bandara | Pool koneksi database (default 10). Thread meminjam koneksi lalu mengembalikannya |

Perbandingan npm dan Maven:

| Tugas | npm | Maven |
| --- | --- | --- |
| Daftar library | `package.json` | `pom.xml` |
| Lokasi library | `node_modules/` | `~/.m2/` |
| Jalankan test | `npm test` | `./mvnw test` |
| Hasil build | `npm run build` | `./mvnw package` → `.jar` |

**Kalau 300 request masuk bersamaan:** 200 request langsung ditangani thread Tomcat. Sisanya menunggu di antrean Tomcat (`accept-count`, default 100); kalau antrean penuh, request ditolak. Di HikariCP, hanya 10 thread yang mendapat koneksi; yang lain menunggu sampai 30 detik (`connectionTimeout`), lalu error. Karena itu transaksi database harus singkat.

## Kafka

Kafka adalah **papan pengumuman**. Ledger hanya mengirim satu event, `TransferCompletedEvent`, setelah transfer sukses.

- Ledger tidak tahu dan tidak peduli siapa yang mendengar (consumer): notifikasi, fraud check, analitik, akuntansi.
- Ledger tidak menunggu consumer. Feli sudah mendapat 201 sebelum event dikirim.
- Kalau satu consumer mati, transfer tetap sukses. Pesannya tersimpan di Kafka dan diproses setelah consumer hidup lagi.
- Service baru cukup ikut mendengarkan; kode ledger tidak perlu diubah.
- Di project ini belum ada consumer; hanya sisi pengirim yang dibuat.

Versi interview: *"Lewat Kafka, ledger tidak bergantung pada service lain. Service yang mati tidak menggagalkan transfer, dan service baru bisa ditambah tanpa mengubah ledger."*

## Redis

Redis adalah **database di RAM**: sangat cepat (di bawah 1 ms), tapi untuk data sementara. Kegunaan paling umumnya cache, tapi bukan satu-satunya.

| Kegunaan | Contoh |
| --- | --- |
| Cache (paling umum) | Saldo di project ini, halaman produk |
| Session login | Token berlaku 1 jam (TTL bawaan) |
| Rate limiting | Maksimal 5 percobaan login per menit (`INCR`) |
| Distributed lock | Hanya 1 server menjalankan job |
| Leaderboard | Peringkat skor (sorted set) |

Data yang tidak boleh hilang (saldo resmi) tetap di Postgres. Lock dan idempotency key di project ini juga memakai Postgres, karena harus berada dalam transaksi yang sama dengan ledger.

**Perlu atau tidak di project ini?** Untuk skala ini belum perlu: membaca `accounts.balance` per ID sudah sekitar 1 ms. Redis ditambahkan untuk menunjukkan pola cache yang aman. Redis baru benar-benar dibutuhkan kalau jutaan user terus me-refresh saldo, atau query-nya mahal.

Versi interview: *"Saya akan mengukur dulu apakah database jadi bottleneck sebelum menambah cache, karena cache menambah kompleksitas dan risiko data basi."*

## Observability

Analogi: app adalah mobil, dan tools ini dashboard-nya.

| Tool | Analogi | Fungsinya |
| --- | --- | --- |
| **Actuator** | Lampu indikator | `/actuator/health` (sehat atau tidak) dan `/actuator/prometheus` (semua metrik) |
| **Micrometer** | Sensor mobil | Menghitung jumlah request, latency, replay idempotency, event outbox |
| **Prometheus** | Perekam perjalanan | Mengambil metrik setiap beberapa detik dan menyimpannya sebagai grafik |
| **OpenTelemetry** | GPS tracker | Mencatat perjalanan satu request dan lamanya. Di project ini baru 1 span per request (HTTP atau job terjadwal); query DB dan Kafka belum dilacak |
| **Jaeger** | Peta rute GPS | UI untuk melihat trace di http://localhost:16686. Praktik 1 Des 2026: `POST /transfers` 7 ms, tanpa rincian di dalamnya |

Metrik menjawab *berapa banyak dan seberapa cepat secara umum*. Tracing menjawab *kenapa request yang satu ini lambat*.

**Latency** = lama satu request menunggu jawaban. Contoh: klik Transfer pukul 10:00:00.000, jawaban datang 10:00:00.045, berarti latency 45 ms.

- **p50** 20 ms: separuh request selesai di bawah 20 ms.
- **p95** 80 ms: 95% request selesai di bawah 80 ms.
- **p99** 300 ms: 1% request paling lambat butuh lebih dari 300 ms.

Rata-rata bisa menipu, jadi yang dipantau p95/p99. Load test k6 gagal kalau p95 transfer terlalu lambat.

### Tiga jenis metrik (2 Des)

| Jenis | Analogi | Arah | Pertanyaan yang dijawab | Contoh di project |
| --- | --- | --- | --- | --- |
| Counter | Odometer | Hanya naik (0 lagi saat restart) | Berapa per detik? Pakai `rate(...[5m])` | `ledger_outbox_publish_failures_total`, `ledger_idempotency_replays_total` |
| Gauge | Jarum bensin | Naik dan turun | Berapa sekarang? | `ledger_outbox_pending`, `ledger_reconciliation_mismatches` |
| Histogram | Ember-ember waktu | Kumpulan counter per ember | p95/p99 berapa? | `http_server_requests_seconds_bucket` |

**Rata-rata menipu:** 99 transfer 10 ms + 1 transfer 5.000 ms = rata-rata 60 ms, padahal 1 dari 100 user menunggu 5 detik.

**Histogram = ember.** Setiap ember (`le="0.1"` = selesai ≤ 100 ms) adalah counter. Prometheus menghitung p99 dengan `histogram_quantile(0.99, ...)`. p99 tidak bisa digabung (p99 instance A dan B tidak boleh dirata-rata), tapi ember bisa dijumlah antar instance dan antar waktu. Diaktifkan oleh `percentiles-histogram: http.server.requests: true` di `application.yml`.

**Job yang jarang jalan** (rekonsiliasi 1x per malam): p99 dari sedikit data tidak bermakna. Cukup Timer (jumlah, total waktu, max) atau gauge "durasi run terakhir".

Versi interview: *"Counter untuk hal yang terus bertambah, dan saya lihat rate-nya. Gauge untuk keadaan sekarang, seperti event outbox yang belum terkirim. Untuk latency saya pakai histogram, karena rata-rata menyembunyikan request lambat, dan ember histogram bisa dijumlah antar instance sebelum p99 dihitung."*

### Metrik bisnis dan alert (2 Des)

Metrik teknis (CPU, memori, latency) tetap hijau saat Kafka mati, karena transfer hanya menulis ke outbox. Ledger gagal diam-diam, jadi kita butuh metrik bisnis. Prinsipnya: setiap metrik = satu alert dengan tindakan yang jelas.

| Metrik | Jenis | Alert kalau | Artinya |
| --- | --- | --- | --- |
| `ledger_reconciliation_mismatches` | Gauge | `> 0` | Angka uang salah, paling kritis |
| `ledger_outbox_pending` | Gauge | Terus naik 10 menit | Kafka mati atau publisher macet |
| `ledger_outbox_publish_failures_total` | Counter | `rate > 0` beberapa menit | Kafka menolak pesan |
| `ledger_idempotency_replays_total{endpoint}` | Counter | `rate` melonjak | Client timeout lalu retry |

**Kafka mati 1 jam:** pending naik, rate failures > 0; mismatches tetap 0 dan replays tidak berubah. Uang tetap benar, pengumuman terlambat.

**Nama:** Micrometer mengubah `ledger.outbox.publish.failures` menjadi `ledger_outbox_publish_failures_total` (titik jadi garis bawah, counter dapat `_total`).

**High cardinality:** setiap kombinasi label = satu deret data. `endpoint` (sekitar 5 nilai) aman; `accountId` (jutaan) menghabiskan memori Prometheus. Data per akun dilihat di database, log, atau trace.

**Kelemahan yang jujur:** `mismatches` disimpan di memori app (0 lagi setelah restart, hanya ada di instance yang menjalankan run) dan `outbox_pending` dilaporkan sama oleh setiap instance, jadi alert memakai `max(...)`, bukan `sum(...)`. Aturan alert belum ada di repo (ADR 0012).

**Tes:** `ObservabilityIT` mengirim request 2x dengan key sama, lalu mengecek `/actuator/prometheus` berisi bucket histogram, `ledger_outbox_pending`, dan replay dengan label `endpoint`. `@AutoConfigureObservability` wajib karena Spring Boot mematikan exporter metrik saat tes.

Versi interview: *"Metrik teknis tidak menangkap kegagalan diam-diam seperti Kafka mati, jadi saya menambahkan metrik bisnis yang masing-masing punya alert. Yang paling kritis adalah mismatch rekonsiliasi, karena itu berarti angka uang salah. Label saya batasi pada nilai yang sedikit, karena ID akun sebagai label menyebabkan high cardinality."*

### Praktik Prometheus (2 Des)

Stack dijalankan dengan `docker compose --profile observability up` (app di port 18080 karena 8080 dipakai proyek lain). Traffic: 200 transfer sukses, 20 ditolak (422), 30 replay, 100 baca saldo, 1 rekonsiliasi.

| Query PromQL | Hasil | Artinya |
| --- | --- | --- |
| `histogram_quantile(0.50, sum by (le) (rate(http_server_requests_seconds_bucket{uri="/transfers"}[5m])))` | 33 ms | Separuh transfer selesai di bawah 33 ms |
| Rata-rata (`_sum` / `_count`) | 83 ms | Ditarik ke atas oleh beberapa request lambat |
| `histogram_quantile(0.99, ...)` | 1.546 ms | 1% transfer paling lambat lebih dari 1,5 detik |
| `http_server_requests_seconds_max` | 2.092 ms | Request pertama: JVM dan koneksi baru pemanasan |
| `ledger_idempotency_replays_total` | 30 | Tepat 30 replay, label `endpoint="POST /transfers"` |
| `ledger_outbox_published_total` | 231 | 1 top-up + 200 + 30 transfer asli; replay tidak membuat event baru |

Pelajaran: rata-rata 83 ms terlihat aman, padahal p99 1,5 detik. Rata-rata tidak cocok dengan p50 maupun p99.

**Eksperimen Kafka mati:** Kafka dihentikan, 20 transfer dikirim, semua tetap 201.

| Metrik | Kafka mati (1 menit) | Kafka hidup lagi |
| --- | --- | --- |
| `ledger_outbox_pending` | 0 → 20 | 20 → 0 dalam sekitar 10 detik |
| `rate(ledger_outbox_publish_failures_total[1m]) * 60` | sekitar 6 per menit (1 per 10 detik, sesuai timeout send) | berhenti naik |
| `ledger_reconciliation_mismatches` | 0 | 0 |
| `ledger_outbox_published_total` | tetap 231 | 251 (20 event terkirim, tidak ada yang hilang) |

Terbukti: uang tetap benar, pengumuman hanya terlambat.

### Tracing dengan Jaeger (2 Des)

Analogi: Prometheus seperti laporan bulanan toko ("rata-rata antrian kasir 2 menit, yang terlama 4 menit"). Jaeger seperti rekaman CCTV satu pelanggan: kapan masuk, berapa lama di tiap rak, kapan bayar.

- **Trace** = satu request utuh, punya trace ID. **Span** = satu langkah di dalamnya (HTTP, query DB, kirim Kafka). Trace digambar sebagai waterfall: panjang garis = lama langkah.
- **Yang ada di app kita sekarang:** hanya span HTTP server dan span `@Scheduled` (outbox-publisher.publish-batch). Jadi trace transfer hanya **1 span**: Jaeger tahu transfer ini 3,7 detik, tapi tidak tahu kenapa.
- **Supaya terlihat bagian dalamnya:** span JDBC butuh `datasource-micrometer`; span Kafka butuh `spring.kafka.template.observation-enabled=true`.
- **Sampling:** `TRACING_SAMPLING_PROBABILITY` default 0.0 (mati), 1.0 untuk demo, 1–10% di production supaya biaya penyimpanan wajar.
- **Noise:** poller outbox membuat trace setiap 0,5 detik. Di Jaeger filter Operation `http post /transfers`.
- **Celah outbox:** trace transfer berhenti di INSERT outbox. Pengiriman ke Kafka adalah trace lain. Untuk menyambungkannya, simpan `traceparent` di baris outbox (pekerjaan lanjutan).
- **Trace ID di log:** bisa dicari dari log ke Jaeger, tapi transfer sukses tidak menulis log, jadi praktiknya dicari lewat Jaeger.

**Praktik (2 Des):** 3 transfer dibuat lambat dengan menahan `SELECT ... FOR UPDATE` di psql (pg\_sleep 2/3/4 detik). Hasil: 1,7 / 2,6 / 3,7 detik. Prometheus p99 per uri: /transfers 1.561 ms, balance 5 ms. Jaeger (Operation http post /transfers, Min Duration 1s) menemukan ketiga trace, masing-masing 1 span.

Langkah investigasi: (1) Prometheus `histogram_quantile(0.99, sum by (le, uri) (rate(http_server_requests_seconds_bucket[5m])))` → endpoint mana yang lambat; (2) Jaeger: filter operation + Min Duration → request mana yang lambat (trace ID, jam); (3) buka trace → langkah mana yang lambat (hanya kalau span DB/Kafka ada).

**Versi interview:** "Metrics tell me *that* something is slow and *where* (which endpoint); traces tell me *which* request and *which step*. In this project the transfer trace has only the HTTP span, so I'd add JDBC instrumentation to see lock waits, and propagate traceparent through the outbox to connect the Kafka publish."

### Load test dengan k6 (2 Des)

Analogi: concurrency test = 100 pembeli menyerbu 1 kasir sekali. Load test = toko buka 30 menit dengan pembeli datang terus, lalu di akhir hari laci uang dicocokkan dengan catatan.

- **3 skenario bersamaan** (`load/transfers.js`): `spread` 50/dtk antar 50 akun; `hotAccount` 20/dtk semua dari 1 akun (antre di 1 kunci baris); `replays` 5/dtk key sama 2x.
- **`constant-arrival-rate`** = pintu toko: request datang dengan laju tetap walau server lambat. Mode loop (VU menunggu jawaban dulu) ikut melambat saat server lambat, jadi antrian tersembunyi (coordinated omission). Tidak ada VU kosong → `dropped_iterations`.
- **Thresholds** = syarat lulus: p95 spread < 300 ms, p95 hotAccount < 1 dtk, `unexpected_responses` = 0. 422 dianggap jawaban bisnis yang sah.
- **`setup()`** buat akun + isi saldo; **`teardown()`** jalankan rekonsiliasi dan gagalkan test kalau ada mismatch → membuktikan benar di bawah beban, bukan hanya cepat.
- **Tidak di CI:** hasil bergantung mesin, runner CI berisik.
- **Akun panas:** semua transfer antre di `SELECT ... FOR UPDATE` akun yang sama. Solusi umum: sharding ke sub-akun.

**Praktik (2 Des, 30 dtk per skenario, via Docker grafana/k6):** checks 100% (2390), unexpected 0, p95 spread 157 ms, p95 hotAccount 207 ms, rekonsiliasi 0 mismatch, dropped\_iterations 13.

**Versi interview:** "I load-test with an open model (constant arrival rate) so slowdowns show up as queueing instead of being hidden, and the run ends with a reconciliation, so it proves correctness under load, not just latency."

### Ledger Explorer UI (2 Des)

Analogi: layar ATM hanya mengumpulkan input, mengirim ke bank, dan menampilkan jawaban. Yang memutuskan saldo cukup atau tidak adalah sistem inti bank.

- **Tanpa logika bisnis:** `ui/src/api.js` mengirim isi form apa adanya (minor units, tanpa konversi) dan menampilkan jawaban API apa adanya, termasuk problem details. Server mati → status 0 "Network error".
- **Idempotency-Key terlihat:** panel Transfer menyimpan key yang sama sampai tombol New key diklik (demo replay dan 409). Create Account membuat key baru setiap submit.
- **Satu jar:** `frontend-maven-plugin` mengunduh Node sendiri, `npm ci`, `npm run build` → Vite menulis ke `target/classes/static` → Spring Boot menyajikan di `/`. Satu origin, tidak perlu CORS. Dev: `npm run dev` + proxy ke :8080.
- **Alternatif:** frontend terpisah (static hosting + CDN), cocok untuk produk dengan jadwal rilis sendiri; berlebihan untuk demo.
- **Test:** hanya cek halaman tersaji (`LedgerExplorerUiIT`), karena tidak ada logika di UI.
- **Kenapa UI tidak boleh cek saldo:** cek di UI basi (race), bisa dilewati (k6, curl, Scheduler), dan aturan jadi dobel (akun SYSTEM boleh minus).

**Praktik (2 Des):** di http://localhost:18080/ dengan Alice 60, Budi 61, Bank 59: 201 → kirim ulang 201 + Replayed (saldo tetap 7000) → ubah amount 409 → 999999 422 → Bank 50000 201 (SYSTEM boleh minus) → rekonsiliasi 0 mismatch. Semua sesuai.

**Versi interview:** "The UI never enforces business rules: client-side checks are stale and bypassable, and they duplicate rules that differ per account type. The backend is the single source of truth; the UI renders its answer."

### Cloud Run (3 Des)

Analogi: Cloud Run adalah food court yang disewakan Google. Kita membawa kotak bekal (image Docker); Google menyediakan meja, listrik, dan membuka meja tambahan saat ramai. Konfigurasinya ada di `deploy/cloudrun/service.yaml` dan ADR 0013. Tidak di-deploy karena Cloud SQL, Memorystore, dan VPC connector berbayar terus selama menyala.

| Di Mac (Compose) | Di Google Cloud | Kenapa layanan terkelola |
| --- | --- | --- |
| Container `app` | Cloud Run | Autoscaling, HTTPS, deploy bertahap |
| Container `postgres` | Cloud SQL | Backup, recovery, failover diurus Google |
| Container `redis` | Memorystore | Redis terkelola |
| Container `kafka` | Managed Kafka | Kafka sulit dioperasikan sendiri |
| File `.env` | Secret Manager | Password tidak ada di file atau image |
| Cron di app | Cloud Scheduler | Satu pemicu untuk semua instance |

- **`minScale: 1` + `cpu-throttling: false`:** Cloud Run hanya memberi CPU saat ada request. Poller outbox (0,5 detik) dan job terjadwal berjalan di luar request, jadi perlu 1 instance dengan CPU selalu menyala. Biaya tetap jalan; alternatifnya poller dipindah ke Cloud Run Job.
- **`LEDGER_RECONCILIATION_CRON="-"`:** dengan sampai 5 instance, cron di setiap instance boros (advisory lock menolak 4 di antaranya). Cloud Scheduler mengirim satu `POST /reconciliations` dengan Idempotency-Key berupa tanggal.
- **Cloud SQL Proxy sidecar:** container pendamping, seperti sopir pribadi. App tetap ke `localhost:5432` seperti di laptop; proxy mengurus enkripsi dan izin. `container-dependencies` memastikan proxy siap duluan.
- **Probe:** startup (`/actuator/health/readiness`, sampai 2 menit karena Flyway) dan liveness (`/actuator/health/liveness`, macet → restart).
- **Stateless:** instance bisa dibuat dan dimatikan kapan saja. Saldo, idempotency key, lock, dan event semuanya di Postgres, jadi app aman berjalan di banyak instance. Kelemahan: metrik mismatches ada di memori app.

Versi interview: *"Cloud Run secara default hanya memberi CPU saat ada request. App ini punya poller outbox di latar belakang, jadi saya set minimal 1 instance dengan CPU selalu menyala. Biayanya tetap jalan walaupun sepi; kalau mau hemat, poller dipindah ke Cloud Run Job supaya service bisa scale ke nol."*
