# Panduan Integrasi Bagian 1 — TCP Socket & Pengelolaan Sesi

Dokumen ini disusun oleh **Muhammad Alfath Mavianza (Bagian 1 — TCP Socket & Pengelolaan Sesi)** untuk membantu **Oming** saat mengintegrasikan seluruh branch anggota kelompok DeskMentor.

---

## 1. Informasi Branch

- **Branch asal (basis):** `origin/feature/sync-multithreading` (commit `04d5ed5`, milik Amanta).
- **Branch pekerjaan Alfath:** `feature/tcp-session-hardening`.
- **Alasan berbasis branch Amanta:** Branch `feature/sync-multithreading` sudah merombak arsitektur pengiriman di `RelayServer.java` (`PeerSender`) dan `ClientLink.java` (`ArrayDeque` + coalescing `POINTER`) yang menyelesaikan bug I/O di bawah kunci sesi dan overflow burst pointer. Seluruh riwayat commit dan implementasi Amanta tetap dipertahankan utuh.
- **File yang sengaja TIDAK disentuh pada branch ini:** `Wire.java`, `Guide.java`, `SessionWindow.java`, `PicturePanel.java`, `StepSync.java`, `Capture.java`, `SyncMultithreadingTest.java`, `PERUBAHAN-ALUR.md`, dan `DeskMentor.jar`.

---

## 2. File dan Metode yang Berubah

### `src/deskmentor/RelayServer.java`
- **Konstanta & field baru:** `CODE_LENGTH = 6`, `MAX_CLIENTS = 16`, `HANDSHAKE_TIMEOUT_MS = 8_000`, `REJECT_TIMEOUT_MS = 1_000`, `closed` (`AtomicBoolean`), `logger` (`Consumer<String>`).
- **`RelayServer(InetAddress, int)` & `RelayServer(InetAddress, int, Consumer<String>)`:** Validasi alamat/port (`0..65535`), `listener.setReuseAddress(true)` sebelum `bind()`, dan penutupan `listener` pada `IOException | RuntimeException`.
- **`normalizeCode(String)` & `isValidSessionCode(String)`:** Normalisasi spasi/huruf besar dan validasi kode 6 karakter alfanumerik yang dipakai bersama oleh server, klien, dan lobi.
- **`activeSessionCount()` & `activeClientCount()`:** Getter inspeksi untuk verifikasi tidak ada kebocoran sesi/socket di test.
- **`serve()` & `rejectServerFull(Socket)`:** Berhenti normal tanpa `SocketException` saat shutdown sengaja; mengirim `Kind.ERROR` (`"Server sedang penuh. Coba lagi beberapa saat."`) + `shutdownOutput()` saat klien ke-17 ditolak.
- **`handle(Socket)`:** Mengaktifkan `setKeepAlive(true)`, memvalidasi & menormalisasi kode `JOIN`, memisahkan pesan error `"Sesi sudah berakhir."` vs `"Sesi sudah memiliki pendamping."`, dan membalas `Kind.ERROR` eksplisit untuk paket awal bukan `CREATE`/`JOIN`.
- **`relay(Session, PeerSender, Packet)`:** Menambahkan guard anggota aktif (`boolean owner = sender == session.owner; boolean mentor = !owner && sender == session.mentor; if (!owner && !mentor) return;`) sebelum meneruskan `CHAT` atau paket lainnya.
- **`leave(...)` & `close()`:** Pencatatan log opsional siklus sesi, penutupan idempoten via `closed.compareAndSet(false, true)`, dan pembersihan koleksi `sessions`, `senders`, `clients`.

### `src/deskmentor/ClientLink.java`
- **Konstanta & field baru:** `CONNECT_TIMEOUT_MS = 5_000`, `HANDSHAKE_TIMEOUT_MS = 8_000`, `receiving` (`AtomicBoolean`).
- **`connect(String, int, String)`:** Validasi `host`, `port` (`1..65535`), dan `code` (`null`, spasi kosong, format salah) *sebelum* membuat `Socket`; menangkap `IOException | RuntimeException` untuk mencegah socket leak; mengaktifkan `setKeepAlive(true)`; memverifikasi balasan `Kind.READY` (format kode & kecocokan kode saat `JOIN`).
- **`describeError(Throwable)`:** Helper statis pemetaan pengecualian jaringan (`BindException`, `ConnectException`, `UnknownHostException`, `SocketTimeoutException`, `EOFException`, `SocketException`, `IllegalArgumentException`) ke pesan bahasa Indonesia yang informatif.
- **`receive(Consumer<Packet>, Runnable)`:** Validasi callback non-null dan guard `AtomicBoolean` agar `receive()` tidak dipanggil dua kali pada satu `DataInputStream`.

### `src/deskmentor/DeskMentor.java`
- **`runServer(String[])` & `localIpv4Addresses()`:** Validasi alamat bind & port, menampilkan daftar alamat IPv4 LAN saat bind `0.0.0.0`, mendaftarkan `Runtime.addShutdownHook` untuk penutupan bersih saat `Ctrl+C`, dan meneruskan `System.out::println` sebagai logger `RelayServer`.
- **`openLobby()` (listener tombol Gabung), `join(...)`, `showDemoError(...)`:** Memakai `RelayServer.normalizeCode`/`isValidSessionCode` dan `ClientLink.describeError(error)`. Desain GUI tidak diubah.
- **`parsePort(String)`:** Diubah menjadi package-private (`static int parsePort`) dengan validasi defensif `1..65535` dan pesan error konsisten.

### `tests/deskmentor/TcpSessionTest.java` *(File Baru)*
- Suite pengujian otomatis 15 skenario mencakup matriks **TCP01–TCP09** serta 6 uji hardening (validasi input & zero socket leak, pesan error koneksi, guard double-`receive` & graceful close, saturasi 16 klien, regresi burst 200 pointer, dan logging siklus sesi).

---

## 3. Perubahan yang Wajib Dipertahankan Saat Integrasi

1. **Seluruh `RelayServer.java` dari `feature/tcp-session-hardening`:** Sudah mencakup `PeerSender` + `highestFrameId` (Amanta) **sekaligus** seluruh hardening TCP/sesi (Alfath).
2. **Seluruh `ClientLink.java` dari `feature/tcp-session-hardening`:** Sudah mencakup `ArrayDeque` + coalescing `POINTER` (Amanta) **sekaligus** validasi anti-leak, guard `receive()`, dan `describeError()` (Alfath).
3. **Bagian server & utilitas pada `DeskMentor.java`:** `runServer()`, `localIpv4Addresses()`, `parsePort()`, dan `daemon()` wajib dipertahankan agar CLI server (`Jalankan-Server.bat`) memiliki info IPv4 LAN, shutdown hook, dan pesan error jelas.
4. **File pengujian `tests/deskmentor/TcpSessionTest.java`:** Pertahankan sebagai uji regresi lapisan TCP/sesi setiap kali ada perubahan integrasi.

---

## 4. Potensi Konflik & Cara Menyelesaikannya

| Branch Anggota Lain | File Berpotensi Konflik | Penyebab Konflik | Cara Menyelesaikan Konflik |
|---|---|---|---|
| **`feature/sync-multithreading`** *(Amanta)* | Tidak ada konflik kode (branch Alfath sudah menjadi *fast-forward* di atas `04d5ed5`). | Jika Amanta membuat commit baru (mis. menyesuaikan `StepSync` ke Opsi 2), perubahan Amanta kemungkinan menyentuh `StepSync.java`, `SessionWindow.java`, atau `PicturePanel.java`. | Gabungkan `feature/tcp-session-hardening` terlebih dahulu atau rebase di atasnya; file `RelayServer.java` dan `ClientLink.java` cukup ambil versi branch ini. |
| **`features/stream`** *(Devita)* | `RelayServer.java`, `ClientLink.java`, `DeskMentor.java` | (1) `features/stream` mengubah blok `import` menjadi wildcard (`*`) di 8 file termasuk `RelayServer.java` dan `DeskMentor.java` tanpa perubahan logika. (2) Di `ClientLink.java`, `features/stream` memakai workaround `if (packet.kind() != Kind.POINTER) close();` pada `ThreadPoolExecutor` lama yang terbukti masih gagal memutus sesi saat `CHAT` menyusul burst 200 `POINTER`. | **Untuk `RelayServer.java`, `ClientLink.java`, dan `DeskMentor.java`: pilih versi `feature/tcp-session-hardening` (tolak diff dari `features/stream`).** Dari `features/stream`, ambil **hanya** perubahan perilaku nyata di `Wire.java` (`STREAM_BUFFER = 64 KB`), `Capture.java` (`JPEG_QUALITY = 0.70f`), dan `PicturePanel.java` (`POINTER_EPSILON = 0.002f`). |
| **`ui/gui`** *(Devita)* | `DeskMentor.java` | `ui/gui` menghapus `openLobby`, `join`, `openDemo`, `showDemoWindows`, `showDemoError` dari `DeskMentor.java` dan memindahkannya ke `UiLobby.java` (serta menduplikasi `SessionWindow` → `UiSession`). | Jika tim memutuskan memakai `UiLobby.java`: **(1)** pertahankan `runServer()`, `localIpv4Addresses()`, `parsePort()`, dan `daemon()` dari `DeskMentor.java` branch ini; **(2)** di `UiLobby.java`, ganti validasi kode ke `RelayServer.normalizeCode`/`isValidSessionCode`, ganti `catch (IOException)` ke `catch (IOException \| IllegalArgumentException)` dengan `ClientLink.describeError(error)`, dan arahkan `UiLobby` ke satu kelas sesi aktif (jangan membiarkan `SessionWindow` Opsi 2 terlewati oleh `UiSession`). |
| **`feature/guide-workflow`** *(Oming)* | **Tidak ada konflik langsung** (`0` file tumpang tindih). | Oming hanya mengubah `PERUBAHAN-ALUR.md`, `Guide.java`, `SessionWindow.java`, dan `GuideTest.java`. | Merge `feature/tcp-session-hardening` dengan `feature/guide-workflow` tidak akan menimbulkan konflik pada file Bagian 1. Konflik pada `SessionWindow.java` hanya terjadi antara `feature/guide-workflow` (Oming), `feature/sync-multithreading` (Amanta), dan `ui/gui` (Devita). |
| **Biner `DeskMentor.jar`** | `DeskMentor.jar` | `DeskMentor.jar` sudah termodifikasi di commit dasar `04d5ed5` (Amanta) dan berbeda dari `main`. | Jangan melakukan merge biner pada `DeskMentor.jar`. Setelah **semua** kode sumber terintegrasi dan lulus tes, bangun ulang `DeskMentor.jar` satu kali dengan `javac --release 17` + `jar --create` sesuai `BACA-DULU.txt`. |

---

## 5. Bagian yang Perlu Disesuaikan untuk Alur Opsi 2 *(Tahap Integrasi Berikutnya)*

Branch ini sengaja belum mengimplementasikan paket alur Opsi 2 sambil menunggu kesepakatan kontrak `Wire.Kind` dari tim (terutama Devita & Oming). Titik penyesuaian yang sudah disiapkan:

1. **Perutean paket baru di `RelayServer.relay()`** (lihat komentar pada baris `// Anggota 1 & 2: tambahkan perutean paket alur terbaru di sini setelah Wire.Kind disepakati.`):
   - **`Next Screen`** (Pendamping → Pengguna): hanya izinkan jika `mentor` aktif; server murni meneruskan notifikasi tanpa memicu capture otomatis.
   - **Status `Review`** (Pendamping → Pengguna): hanya izinkan jika `mentor` aktif; bila Pendamping putus saat review, sinyal `PEER_LEFT` yang sudah ada harus dipakai UI Pengguna untuk membersihkan status tunggu.
   - **Transfer `Tutorial Final HTML`** (Pendamping → Pengguna): hanya izinkan jika `mentor` aktif; **jangan** menumpangkannya pada `CHAT` (`MAX_TEXT = 600`) atau `FRAME` (`MAX_IMAGE_BYTES = 1,6 MB`).
   - **Konfirmasi Penerimaan / ACK** *(opsional)* (Pengguna → Pendamping): hanya izinkan jika `owner` aktif.
2. **Batas ukuran & kapasitas antrean (`PeerSender.MAX_QUEUE = 64` & `ClientLink.MAX_OUTBOUND = 64`):**
   - Jika transfer HTML final memakai skema *chunking*, pastikan jumlah potongan yang diantrekan tidak melebihi batas 64 paket sekaligus (atau koordinasikan ukuran paket / mekanisme jeda dengan Devita & Amanta) agar antrean tidak overflow dan memutus sesi di tengah transfer.
3. **Kebijakan privasi `session.latest` saat Pendamping rejoin (`RelayServer.java`, baris 301–303):**
   - Saat ini frame terakhir masih dikirim ulang otomatis ke Pendamping yang rejoin bila Pengguna belum mengirim `STOP` (kebijakan sementara).
   - Jika untuk Opsi 2 tim memutuskan Pengguna harus memberi persetujuan ulang setelah Pendamping terputus, cukup tambahkan `session.latest = null;` di cabang `else if (member == session.mentor)` pada `RelayServer.leave()` (serta sesuaikan asersi pada `TcpSessionTest` & `SyncMultithreadingTest`).

---

## 6. Pengujian Wajib Setelah Integrasi

Setelah seluruh branch digabungkan (sebelum membangun ulang `DeskMentor.jar`), jalankan pemeriksaan berikut menggunakan JDK 17+:

```powershell
# 1. Kompilasi penuh dengan target Java 17 (tanpa error)
New-Item -ItemType Directory -Path build-verify -Force | Out-Null
$sources = @(Get-ChildItem .\src\deskmentor -Filter *.java | ForEach-Object { $_.FullName })
$sources += @(Get-ChildItem .\tests\deskmentor -Filter *.java | ForEach-Object { $_.FullName })
javac --release 17 -encoding UTF-8 -d build-verify $sources

# 2. Jalankan seluruh suite pengujian otomatis
java -cp build-verify deskmentor.TcpSessionTest
java -cp build-verify deskmentor.SyncMultithreadingTest
java -cp build-verify deskmentor.GuideTest
```

Daftar verifikasi tambahan pasca-integrasi:
- **TCP01–TCP09 & Hardening (`TcpSessionTest`):** Seluruh 15 skenario harus tetap **PASS**.
- **TCP10 *(setelah paket Opsi 2 ditambahkan)*:** Simulasikan koneksi putus di tengah pengiriman HTML final → pastikan tidak ada status sukses palsu di Pendamping, berkas parsial tidak dibuka di Pengguna, dan draf Pendamping tetap tersimpan.
- **Uji Demo 1 Laptop (`--demo`):** Pastikan dua jendela demo tetap terbuka dan berfungsi.
- **Uji Jaringan 2 Laptop (LAN):** Jalankan `--server 0.0.0.0 5050` di Laptop A, hubungkan Laptop B lewat IPv4 LAN yang ditampilkan konsol, uji buat sesi, gabung, penolakan klien ke-3, pendamping rejoin, dan akhir sesi.
