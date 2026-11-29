# DeskMentor

Demo Tugas Besar Pemrograman Internet. DeskMentor membantu pengguna mengikuti petunjuk pada tampilan bersama. Pendamping dapat menggerakkan penunjuk, menandai tombol, dan mengirim pesan. Pengguna dapat menyimpan langkah yang berhasil sebagai panduan HTML.

## Demo satu laptop

1. Gunakan Windows dengan Java 17 atau lebih baru.
2. Buka `Demo-DeskMentor.bat` untuk menjalankan jendela Pengguna dan Pendamping.
3. Pada jendela Pendamping, arahkan penunjuk ke **Headset USB**, klik untuk menaruh lingkaran, lalu kirim instruksi.
4. Pada jendela Pengguna, klik **Ganti perangkat contoh** dan amati pembaruan di kedua jendela. Klik **Simpan langkah** lalu **Ekspor panduan**. Buka hasilnya di folder `Panduan`.

Kode sumber Java ada di `src/deskmentor`. Proyek memakai TCP socket, I/O stream, dan multithreading untuk berbagi tampilan, penunjuk, dan chat.

Demo memakai simulasi pengaturan suara. Pada pengujian sebelumnya di lingkungan pengembangan, mode tangkapan layar asli menghasilkan gambar hitam. Petunjuk menjalankan server, mencoba berbagi area layar, dan membangun ulang JAR ada di [BACA-DULU.txt](BACA-DULU.txt).
