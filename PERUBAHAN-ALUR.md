# Acuan alur DeskMentor — Opsi 2

Acuan ini menggantikan alur capture berkala dan pencatatan di Pengguna. Pembagian materi empat anggota dan Java Swing tetap digunakan. Chat tidak otomatis menjadi teks panduan.

## Alur target

1. Pengguna membuat sesi, membagikan kode, dan Pendamping bergabung. Pengguna memilih area dan mengirim satu screenshot atas persetujuannya.
2. Pendamping melihat screenshot statis, menggunakan penunjuk dan memberi tanda. Screenshot bertanda otomatis dicatat sebagai draf tutorial di Pendamping.
3. Pendamping menekan **Next Screen**. Pengguna menerima notifikasi: **Silakan kirim tangkapan layar selanjutnya**. Pengguna mengirim screenshot berikutnya dan proses berulang.
4. Saat selesai, Pendamping meninjau draf. Pengguna melihat status: **Pendamping sedang mereview dokumen tutorial, mohon tunggu**.
5. Pendamping mengirim tutorial final. Pengguna mengunduh dan membuka HTML.

Tidak ada capture berkala dalam target. Tidak ada pengambilan teks dari chat, tombol Selesai/Belum berhasil, revisi instruksi aktif, atau pesan Instruksi/Hasil. Hindari mengembangkan mode pendampingan kedua.

## Status implementasi dan kebutuhan integrasi

- **Tersedia pada branch ini:** sesi dan `FRAME`, `MARK`, `POINTER`, chat; pencatatan lokal di Pendamping saat memberi tanda pada frame yang ditampilkan; penyalinan gambar setiap langkah; ekspor HTML lokal dan pembukaannya di Pendamping. Ekspor lokal dapat dipakai untuk meninjau draf, tetapi bukan pengiriman tutorial kepada Pengguna. Dialog keluar dan status ekspor tetap melindungi draf Pendamping.
- Jendela sesi normal Pengguna dan Pendamping terbuka maksimal pada area kerja Windows; lobi dan dialog tetap normal, dan tata letak demo dua jendela tetap menggunakan pengaturan semula.
- **Belum terintegrasi:** kode sesi yang ada masih menjalankan capture berkala 900 ms. Ini perilaku lama sementara, bukan alur target atau mode baru; anggota 1–3 perlu menggantinya dengan pengiriman satu screenshot per permintaan. `Next Screen`, notifikasi, status review, pengiriman HTML final, serta unduh dan buka pada Pengguna belum tersedia. Jangan menyatakan alur final sudah berfungsi sebelum integrasi.
- `MARK` yang dikirim dari Pendamping disimpan berdasarkan gambar yang ditampilkan di Pendamping; gambar langkah adalah salinan sehingga tidak berubah ketika frame berikutnya tampil. Saat kode lama masih mengirim frame berkala, server dapat menolak tanda untuk frame lama; pencatatan lokal tidak membuktikan tanda telah tiba pada Pengguna. Anggota 1–3 perlu memastikan konsistensi frame, tanda, urutan langkah, dan perilaku koneksi.
- Draf berada di memori Pendamping sampai diekspor. Ekspor yang gagal mempertahankan langkah dan status belum diekspor. Jangan ambil teks chat untuk tutorial.
- Branch anggota 3 `feature/sync-multithreading` yang terakhir tersedia secara lokal pada `04d5ed5` memiliki `StepSync` dan perubahan sinkronisasi berdasarkan rancangan instruksi lama. Branch tersebut belum digabung; anggota 3 perlu meninjau dan menyesuaikannya terhadap Opsi 2 tanpa menghapus pekerjaan yang masih relevan. Status remote terbaru perlu diverifikasi bila akses tersedia.

## Pembagian tugas empat anggota

### 1. TCP Socket dan pengelolaan sesi

- **Tugas:** koneksi, kode sesi, pengelolaan pasangan dan penerusan komunikasi alur baru.
- **File:** `RelayServer.java`, bagian koneksi `ClientLink.java`, `DeskMentor.java`.
- **Ketergantungan:** sepakati format pesan dengan anggota 2 dan urutan/putus koneksi dengan anggota 3; sediakan jalur tutorial final bagi anggota 4.
- **Batas:** tidak mengambil alih ekspor dan isi panduan.
- **Berhasil jika:** dua peran terhubung dan pesan serta tutorial final dapat diteruskan sesuai peran dengan kondisi putus yang jelas.

### 2. Stream I/O, Data Stream, dan komunikasi pesan

- **Tugas:** definisikan dan implementasikan pesan minimal yang diperlukan untuk Next Screen, status review, dan pengiriman HTML final; pertahankan frame, tanda, penunjuk, dan chat.
- **File:** `Wire.java`, bagian komunikasi `ClientLink.java` dan `RelayServer.java`.
- **Ketergantungan:** sepakati format, batas ukuran dan perilaku gagal dengan anggota 1, 3 dan 4. HTML dibuat oleh anggota 4; tidak menggunakan chat sebagai kanal tutorial.
- **Batas:** tidak mengubah isi atau penulisan panduan.
- **Berhasil jika:** permintaan, status dan tutorial final sampai utuh ke peran yang tepat, dan chat serta penunjuk tetap berfungsi.

### 3. Multithreading dan sinkronisasi

- **Tugas:** ganti capture berkala dengan pengiriman satu screenshot atas tindakan Pengguna; jaga urutan frame, tanda, permintaan layar berikutnya dan pembaruan Swing.
- **File:** `SessionWindow.java`, `ClientLink.java`, `RelayServer.java`, `PicturePanel.java`, serta `Capture.java` bila dibutuhkan; tinjau `StepSync.java` di branch anggota 3.
- **Ketergantungan:** koordinasikan event dan identitas frame dengan anggota 1–2, serta callback pencatatan dengan anggota 4.
- **Batas:** jangan mengambil alih pembuatan dan penyimpanan HTML; jangan mengubah penskalaan screenshot tanpa bukti masalah.
- **Berhasil jika:** gambar tidak berubah sampai Pengguna mengirim berikutnya, tanda sesuai gambar, dan UI tetap responsif.

### 4. Saya — File I/O dan tutorial

- **Tugas:** simpan draf bertanda di Pendamping, pertahankan salinan tiap screenshot, sediakan ekspor untuk peninjauan, dan integrasikan penyimpanan/akses HTML final di Pengguna setelah jalur transfer tersedia.
- **File:** `Guide.java`, bagian pencatatan, ekspor dan buka di `SessionWindow.java`, serta `tests/deskmentor/GuideTest.java`.
- **Ketergantungan:** memerlukan event review dan HTML final dari anggota 1–3; sepakati titik serah dan penanganan kegagalan. Tidak menyalin chat otomatis.
- **Batas:** tidak mengimplementasikan socket, protokol atau sinkronisasi anggota lain. Ekspor lokal Pendamping belum berarti tutorial sudah dikirim.
- **Berhasil jika:** draf memuat screenshot dan tanda yang benar setelah screenshot berikutnya, ekspor dapat dibuka, kegagalan tidak membuang draf, dan setelah integrasi Pengguna dapat mengunduh serta membuka HTML final.

## File bersama dan urutan integrasi

`SessionWindow.java` digunakan anggota 3–4; `ClientLink.java` dan `RelayServer.java` digunakan anggota 1–3; `Wire.java` dikoordinasikan anggota 2; `Capture.java` dan `PicturePanel.java` dikoordinasikan anggota 3; `Guide.java` dikoordinasikan anggota 4. Sepakati area edit dan jangan menimpa branch anggota lain.

1. Anggota 1–3 dan 4 menyepakati pesan, batas ukuran, urutan dan titik integrasi untuk screenshot berikutnya, review dan HTML final.
2. Anggota 1–3 mengintegrasikan pengiriman screenshot satu kali, notifikasi, status dan transfer; anggota 4 menghubungkan draf, ekspor, penyimpanan dan pembukaan tutorial pada titik yang disepakati.
3. Uji sesi nyata dua perangkat: beberapa screenshot dan tanda, Next Screen, chat/penunjuk, review, transfer final, unduh dan buka HTML, serta kegagalan penyimpanan dan koneksi.
