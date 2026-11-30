# Acuan implementasi alur DeskMentor

Dokumen ini menjadi acuan empat anggota berdasarkan kode pada checkpoint `cd2c782a59d50cb8e8dc486bf3cce3914b8e169d`. Bagian **target** merupakan rancangan yang belum tersedia, kecuali dinyatakan sudah ada. Pertahankan Java Swing dan struktur proyek; tidak diperlukan dependency, database, atau arsitektur baru.

## Before–After

| Bagian | Saat ini (tersedia di kode) | Target (belum diimplementasikan) |
| --- | --- | --- |
| Sesi | Pengguna membuat sesi dan menyalin kode; Pendamping bergabung. Lobi memiliki demo dan port lanjutan. | Pertahankan alur tersebut; Pengguna memilih dan memulai berbagi area layar atas persetujuannya. |
| Berbagi | Pengguna memilih area, dapat menghentikan dan memulai kembali; Pendamping melihat gambar, penunjuk, dan tanda. | Pertahankan kendali Pengguna dan perilaku berhenti/melanjutkan; instruksi harus merujuk gambar yang tepat ketika layar berubah. |
| Instruksi | Tanda dan chat dikirim terpisah. Chat Pendamping terakhir menjadi usulan teks saat Pengguna menekan **Simpan langkah**. | Pendamping mengirim satu instruksi aktif, dengan atau tanpa tanda. Chat biasa tetap terpisah. |
| Hasil | Pengguna menyimpan melalui dialog; tanda terakhir dan chat terakhir dapat berasal dari konteks berbeda. | **Selesai** mencatat langkah sekali dan memberi konfirmasi kepada Pendamping; **Belum berhasil** meminta perbaikan tanpa mencatat langkah gagal. |
| Putus koneksi | Saat Pendamping keluar, slot dapat diisi lagi selama sesi Pengguna masih hidup; server mengirim gambar terakhir jika tersedia. Putusnya koneksi Pengguna ke server mengakhiri sesi pada kode saat ini. Langkah manual tetap di memori selama jendela Pengguna terbuka. | Pertahankan langkah terkonfirmasi selama jendela Pengguna terbuka. Pemulihan otomatis sesi setelah koneksi Pengguna/server putus belum tersedia. |
| Panduan | Pengguna mengekspor HTML bergambar dan bertanda setelah menyimpan langkah; lokasi ditampilkan dan berkas dibuka sendiri. Ekspor tetap tersedia setelah sesi berakhir selama jendela terbuka. | Dukung gambar tanpa tanda, tawarkan ekspor untuk langkah yang belum diekspor saat akhir sesi, dan sediakan akses membuka HTML yang berhasil diekspor. |

## Alur final — target

1. Jalankan server. Pengguna membuat sesi dan membagikan kode; Pendamping bergabung. Pengguna memilih area dan memulai berbagi atas persetujuannya sendiri. Demo satu laptop tetap tersedia.
2. Pendamping memilih gambar yang sedang dilihat, boleh memberi tanda, menulis instruksi, lalu mengirimnya. Chat tetap menjadi percakapan biasa dan tidak otomatis menjadi instruksi.
3. Hanya satu instruksi aktif. Pengguna melihat teks dan gambar yang dirujuk beserta tanda jika ada, lalu memilih **Selesai** atau **Belum berhasil**. Selama belum ada hasil, instruksi baru tidak menggantikan instruksi aktif.
4. **Selesai** mencatat gambar, tanda opsional, dan teks dari instruksi yang sama sekali saja; setelah pencatatan berhasil, hasil **Selesai** dikirim kepada Pendamping sebagai konfirmasi. Setelah itu instruksi berikutnya dapat dikirim. **Belum berhasil** mengirim hasil tanpa mencatat langkah; Pendamping memperbaiki instruksi aktif dan mengirim revisi untuk dicoba kembali.
5. Pengguna dapat menghentikan dan melanjutkan berbagi. Jika Pendamping terputus, pertahankan sesi yang masih hidup dan kemungkinan bergabung kembali dengan kode sesuai mekanisme yang tersedia. Langkah terkonfirmasi tetap ada di memori jendela Pengguna ketika koneksi terputus; menutup jendela mengakhiri jaminan ini. Instruksi aktif tidak otomatis selesai saat koneksi atau berbagi terhenti.
6. Saat sesi diakhiri atau jendela Pengguna akan ditutup, jika ada langkah yang belum berhasil diekspor, tawarkan ekspor. Biarkan Pengguna membatalkan penutupan atau memilih menutup tanpa ekspor. Jika ekspor gagal, langkah tetap tersedia selama jendela terbuka dan dapat dicoba lagi. Setelah ekspor berhasil, sediakan akses membuka HTML.

## Kontrak komunikasi minimum — perlu disepakati sebelum implementasi

Nama berikut menjelaskan makna, bukan nama `enum` atau format byte yang sudah ada. Anggota 1–3 menyepakati representasi dan batasnya bersama anggota 4. `Wire.Kind` saat ini hanya memiliki `CREATE`, `JOIN`, `READY`, `ERROR`, `PEER_JOINED`, `PEER_LEFT`, `SESSION_ENDED`, `FRAME`, `POINTER`, `MARK`, `CHAT`, dan `STOP`; pesan di bawah belum ada.

| Pesan | Arah | Isi dan aturan minimum |
| --- | --- | --- |
| Instruksi | Pendamping → Pengguna | Identitas langkah unik dalam sesi, nomor revisi, teks tidak kosong, identitas gambar yang dirujuk, dan tanda opsional berupa koordinat pada gambar tersebut. Salinan tetap gambar yang cocok harus tersedia untuk langkah itu; jika tidak tersedia, jangan tampilkan atau catat pasangan yang salah. |
| Hasil | Pengguna → Pendamping | Identitas langkah dan revisi yang sama, serta hasil **Selesai** atau **Belum berhasil**. Kirim **Selesai** hanya setelah langkah berhasil tercatat; jika pencatatan gagal, tampilkan kegagalan dan jangan kirim status berhasil. **Belum berhasil** tidak mencatat langkah. Hasil untuk instruksi lama atau revisi yang tidak aktif diabaikan. |

**Aturan keadaan:** satu langkah aktif per sesi. **Belum berhasil** mempertahankan langkah tersebut untuk diperbaiki; revisi baru memakai identitas langkah yang sama dan nomor revisi meningkat. **Selesai** hanya berlaku pada revisi aktif. Pengulangan tindakan atau pesan untuk langkah yang sama tidak boleh membuat entri kedua; hasil **Selesai** boleh dikirim ulang jika langkah sudah tercatat. Identitas langkah, revisi, gambar tetap, dan status perlu konsisten saat gambar live berubah. Jangan mengganti instruksi aktif diam-diam saat Pendamping bergabung kembali: pertahankan bila keadaan dapat dipastikan; jika tidak, beri tahu kedua pihak dan minta Pendamping mengirim ulang setelah keadaan jelas. Saat Pengguna atau server terputus, sesi saat ini berakhir sesuai perilaku kode; langkah yang sudah tercatat tetap bisa diekspor dari jendela Pengguna yang masih terbuka.

Saat ekspor berjalan, tandai sebagai sudah diekspor hanya langkah dalam daftar yang berhasil ditulis. Langkah yang dikonfirmasi sesudah daftar ekspor diambil tetap belum diekspor. Gagal atau batal ekspor tidak menghapus langkah maupun status belum diekspor.

## Tugas empat anggota

### 1. TCP Socket dan pengelolaan sesi

- **Tanggung jawab:** pertahankan pembuatan kode, gabung, status pasangan, penutupan sesi, serta slot Pendamping yang dapat dipakai kembali selama sesi Pengguna masih hidup. Arahkan pesan instruksi dan hasil ke pasangan yang tepat.
- **File terkait:** `RelayServer.java`, bagian koneksi di `ClientLink.java` dan `DeskMentor.java`.
- **Ketergantungan:** sepakati jenis dan arah pesan dengan anggota 2 serta aturan keadaan dan putus koneksi dengan anggota 3; sampaikan status koneksi kepada integrasi anggota 4.
- **Batas:** tidak mengambil alih format stream, pencatatan atau ekspor, atau menjanjikan pemulihan otomatis ketika sesi Pengguna/server sudah berakhir.
- **Berhasil jika:** kode valid menghubungkan dua peran, Pendamping dapat bergabung kembali ketika slot kosong dan sesi masih hidup, serta sesi ditutup dengan status jelas tanpa menghapus langkah lokal Pengguna.

### 2. Stream I/O, Data Stream, dan komunikasi pesan

- **Tanggung jawab:** tetapkan bersama tim dan terapkan pembacaan/penulisan dua jenis pesan baru, Instruksi dan Hasil, beserta identitas, revisi, gambar yang dirujuk, dan tanda opsional; pertahankan chat serta pesan lama.
- **File terkait:** `Wire.java`, bagian kirim/terima `ClientLink.java`, serta titik penerusan di `RelayServer.java`.
- **Ketergantungan:** arah dan masa hidup sesi dari anggota 1; urutan, batas antrean, dan koordinasi dengan anggota 3; data langkah yang diperlukan anggota 4.
- **Batas:** tidak mengubah cara HTML ditulis atau menentukan UI secara sepihak. Perubahan protokol harus dipakai konsisten oleh server dan kedua klien; ordinal jenis pesan saat ini merupakan bagian format yang ada.
- **Berhasil jika:** pesan dan chat tiba pada peran yang tepat dengan data utuh, tanda opsional terwakili, dan pesan tidak valid tidak menjadi langkah yang salah.

### 3. Multithreading dan sinkronisasi

- **Tanggung jawab:** koordinasikan satu instruksi aktif, revisi, hasil, dan pencatatan sekali; jaga kecocokan snapshot gambar serta pembaruan Swing di event dispatch thread. Tangani perubahan layar, putus pasangan, dan pesan berulang sesuai kontrak.
- **File terkait:** `RelayServer.java`, `ClientLink.java`, `SessionWindow.java`, serta interaksi gambar di `PicturePanel.java` dan `Capture.java` bila diperlukan.
- **Ketergantungan:** aturan sesi anggota 1, pesan anggota 2, dan titik pencatatan/ekspor anggota 4. Sepakati siapa menyimpan snapshot dan status aktif sebelum mengubah file bersama.
- **Batas:** tidak mengganti protokol atau format panduan secara sepihak dan tidak menambah sistem sinkronisasi yang lebih besar dari kebutuhan.
- **Berhasil jika:** hanya satu instruksi aktif, revisi lama tidak tercatat, hasil berulang tidak menggandakan langkah, dan gambar/tanda/teks tetap cocok saat layar berubah atau pasangan terputus.

### 4. Saya — File I/O dan integrasi panduan

- **Tanggung jawab:** catat instruksi aktif yang valid otomatis sekali saat Pengguna memilih **Selesai**, lalu kirim hasil **Selesai** hanya setelah pencatatan berhasil; simpan langkah terkonfirmasi selama jendela Pengguna terbuka; dukung tanda opsional; kelola status belum diekspor, tawaran ekspor saat akhir sesi, kegagalan, dan akses membuka HTML. Integrasikan kontrol kedua peran dengan kontrak yang disepakati.
- **File terkait:** `Guide.java`, bagian langkah, tombol, penutupan dan ekspor di `SessionWindow.java`; `PicturePanel.java` jika tampilan tanda opsional memerlukannya.
- **Ketergantungan:** identitas dan hasil dari anggota 2, jaminan snapshot dan pencatatan sekali dari anggota 3, serta status sesi dari anggota 1.
- **Batas:** tidak mengambil alih implementasi socket, Data Stream, atau sinkronisasi anggota lain. Jangan menganggap seluruh chat sebagai instruksi dan jangan mencatat hasil **Belum berhasil**.
- **Berhasil jika:** instruksi dengan atau tanpa tanda yang selesai muncul sekali dalam HTML dengan gambar dan teks yang sesuai; langkah tetap bisa diekspor setelah putus selama jendela terbuka; langkah baru atau ekspor gagal tetap berstatus belum diekspor; HTML hasil ekspor dapat dibuka.

## File bersama dan urutan integrasi

| File | Koordinasi |
| --- | --- |
| `RelayServer.java` | Anggota 1 mengoordinasikan sesi; anggota 2 dan 3 menyepakati penerusan pesan dan sinkronisasi sebelum mengedit. |
| `ClientLink.java` | Anggota 1–3 menyepakati bagian koneksi, kirim/terima, dan antrean; hindari perubahan bersamaan pada bagian yang sama. |
| `Wire.java` | Anggota 2 mengoordinasikan format; semua anggota menyetujui kontrak sebelum perubahan. |
| `SessionWindow.java` | Anggota 3 dan 4 membagi titik perubahan untuk status, UI, snapshot, dan ekspor; anggota 1–2 menyepakati antarmuka pemanggilannya. |
| `PicturePanel.java`, `Capture.java` | Anggota 3 dan 4 mengoordinasikan perubahan terkait gambar/tanda; pertahankan pemilihan area dan kontrol berbagi yang ada. |
| `Guide.java` | Anggota 4 mengoordinasikan pencatatan dan ekspor, termasuk tanda opsional. |

1. Bersama-sama sepakati kontrak di atas, terutama identitas/revisi, kepemilikan snapshot, pencatatan sebelum pengiriman hasil **Selesai**, serta batas putus koneksi. Tentukan pembagian edit file bersama sebelum mulai.
2. Anggota 1 dan 2 menyiapkan sesi dan komunikasi yang disepakati; anggota 3 menyelaraskan urutan dan keadaan dengan keduanya.
3. Anggota 4 mengintegrasikan kontrol dan pencatatan/ekspor setelah data dan titik sinkronisasi tersedia. Gabungkan perubahan secara bertahap agar file bersama dapat ditinjau.
4. Periksa bersama: instruksi tanpa dan dengan tanda; **Belum berhasil** lalu revisi; pencatatan sebelum hasil **Selesai** diterima Pendamping; pencatatan gagal; hasil berulang; perubahan gambar; Pendamping bergabung kembali; berhenti dan lanjut berbagi; putus koneksi dengan langkah tersimpan; ekspor gagal, ekspor ulang, dan membuka HTML. Pastikan chat biasa serta demo lama tetap berjalan.
