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
