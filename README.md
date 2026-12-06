# DeskMentor

DeskMentor adalah aplikasi Java Swing untuk pendampingan penggunaan komputer. Pengguna membagikan tangkapan layar yang dipilih, sementara Pendamping dapat memberi tanda, menggerakkan penunjuk, dan berkomunikasi melalui chat. Tangkapan bertanda disusun menjadi panduan HTML bergambar yang dapat ditinjau dan dikirim kepada Pengguna.

## Persyaratan

- Windows dengan Java 17 atau lebih baru; pastikan perintah `java` tersedia.
- Untuk sesi dua laptop, kedua perangkat harus terhubung ke jaringan lokal dan dapat menjangkau server pada port yang digunakan (bawaan **5050**).
- JDK 17 atau lebih baru diperlukan jika membangun ulang dari kode sumber.

## Demo satu laptop

Jalankan `Demo-DeskMentor.bat`. Server lokal serta jendela Pengguna dan Pendamping akan terbuka dengan contoh pengaturan suara. Pendamping dapat memberi tanda dan menekan **Next Screen**; Pengguna dapat memilih **Ganti perangkat contoh** lalu **Ambil screenshot** untuk mengirim contoh berikutnya. Setelah itu, lanjutkan ke review dan pengiriman panduan seperti pada sesi nyata.

Untuk menjalankan demo dari PowerShell di root repository:

```powershell
java -jar .\DeskMentor.jar --demo
```

## Sesi melalui LAN

1. Jalankan `Jalankan-Server.bat` pada laptop server dan catat alamat IPv4 LAN yang ditampilkan. Biarkan server berjalan selama sesi.
2. Jalankan `Jalankan-DeskMentor.bat` pada kedua laptop. Masukkan alamat IPv4 server pada masing-masing lobi; gunakan port **5050** kecuali server dijalankan pada port lain.
3. Pengguna memilih **Buat sesi** dan membagikan kode. Pendamping memasukkan kode tersebut lalu memilih **Gabung sesi**.

Untuk uji lokal satu laptop, gunakan alamat server `127.0.0.1` pada kedua klien. Petunjuk tambahan dan cara membangun JAR tersedia di [BACA-DULU.txt](BACA-DULU.txt).

## Alur pendampingan

1. Pengguna mengambil screenshot seluruh monitor tempat jendela berada, memeriksa pratinjau, dan menyetujui pengiriman. Jendela Pengguna disembunyikan sementara saat tangkapan diambil. Screenshot tetap statis sampai Pengguna mengirim gambar berikutnya.
2. Pendamping menggunakan penunjuk dan mengeklik gambar untuk memberi tanda. Screenshot bertanda otomatis dicatat sebagai draf tutorial. Chat tetap terpisah dan tidak otomatis dimasukkan ke panduan.
3. Pendamping memilih **Next Screen**. Setelah menerima permintaan, Pengguna mengambil dan mengirim screenshot berikutnya. Ulangi sesuai kebutuhan.
4. Pendamping memilih **Review tutorial** untuk memeriksa draf HTML yang terbuka. Selama belum mengirim tutorial final, Pendamping masih bisa meminta **Next Screen** dan Pengguna masih bisa mengirim screenshot tambahan. Sesi tutorial berakhir setelah Pendamping memilih **Kirim tutorial final**.
5. Pengguna menerima tutorial, memilih **Simpan tutorial**, menentukan lokasi, lalu memilih **Buka panduan**. Konfirmasi penerimaan menunjukkan data tiba di aplikasi, bukan bahwa file sudah tersimpan.

Draf tersimpan dalam memori Pendamping selama jendelanya terbuka dan dapat diekspor sebagai HTML. Jika pengiriman belum terkonfirmasi, sambungkan kembali sebelum mencoba mengirim ulang.

## Kontribusi dan materi Pemrograman Internet

| Anggota | Kontribusi dan materi |
| --- | --- |
| [Mavianza](https://github.com/Mavianza) | **TCP Socket dan pengelolaan sesi:** koneksi, kode sesi, routing pesan, dan penanganan koneksi. |
| [DevitaAmalia](https://github.com/DevitaAmalia) | **Stream I/O dan Data Stream:** format serta validasi pengiriman gambar, chat, penunjuk, dan tutorial; juga kontribusi antarmuka. |
| [AmantaPradipa](https://github.com/AmantaPradipa) | **Multithreading dan sinkronisasi:** screenshot manual, Next Screen, serta kesesuaian frame dan tanda. |
| [Mingoming](https://github.com/Mingoming) | **File I/O dan panduan:** pencatatan draf, review, penyimpanan, dan pembukaan tutorial HTML. |

Kode sumber tersedia di `src/deskmentor`. Rincian alur dan integrasi ada di [PERUBAHAN-ALUR.md](PERUBAHAN-ALUR.md). Verifikasi manual pada dua laptop dan gerakan penunjuk tanpa klik pada sesi non-demo masih tertunda.
