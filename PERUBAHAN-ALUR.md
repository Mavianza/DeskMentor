# Perubahan alur DeskMentor

## Alur target

1. Di lobi pilih Coba Demo, Buat sesi, atau Gabung sesi. Port tersedia pada pengaturan lanjutan. Untuk sesi antarperangkat, jalankan server dan isi alamatnya; Pendamping memasukkan kode sesi.
2. Pengguna membagikan layar. Pendamping menandai bagian layar, menulis instruksi, lalu mengirim satu langkah. Chat biasa tetap terpisah.
3. Pengguna mengikuti instruksi dan menekan Selesai. Langkah yang sama otomatis tercatat dalam panduan.
4. Setelah sesi, Pengguna mengekspor dan membuka panduan HTML.

## Yang sudah berubah

Lobi menempatkan Coba Demo di depan, menyembunyikan port dalam pengaturan lanjutan, dan tidak lagi menjadikan Gabung sesi tombol default. Kode dan tombol salin disembunyikan pada kedua jendela demo. Mekanisme demo dan sesi lama tetap digunakan.

## Yang masih perlu dikerjakan bersama anggota

- **TCP Socket dan Data Stream:** sepakati dan implementasikan pesan langkah yang menyatukan identitas langkah, nomor gambar, koordinat tanda, dan teks instruksi. Pesan chat tetap terpisah. Tambahkan pesan konfirmasi Selesai yang merujuk identitas langkah.
- **Multithreading dan sinkronisasi:** pastikan gambar yang dirujuk tersedia dan tetap cocok dengan tanda serta instruksi saat layar berubah; tangani urutan pesan, putus sambungan, pengiriman ulang, dan konfirmasi ganda tanpa mencatat duplikat.
- **File I/O dan panduan:** tentukan penyimpanan langkah yang telah dikonfirmasi dan integrasikan dengan ekspor HTML yang ada. Tentukan perilaku saat ekspor gagal dan saat jendela ditutup sebelum ekspor.
- **UI/UX setelah kontrak siap:** sediakan input dan tombol Kirim langkah terpisah dari chat, tampilkan instruksi aktif dan tombol Selesai, serta berikan akses membuka HTML setelah ekspor berhasil. Jangan tampilkan kontrol seolah berfungsi sebelum integrasi tersedia.

Saat ini alur lama masih berlaku: tanda dan chat dikirim terpisah; Pengguna memilih Simpan langkah dan mengonfirmasi teks sebelum ekspor. Membuka HTML masih dilakukan melalui folder Panduan. Tanda terakhir dan chat terbaru dapat berasal dari konteks berbeda, sehingga Pengguna perlu memeriksa teks sebelum menyimpan.
