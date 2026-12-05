package deskmentor;

import deskmentor.Wire.Channel;
import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import java.io.EOFException;
import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class ClientLink implements AutoCloseable {
    static final int CONNECT_TIMEOUT_MS = 5_000;
    static final int HANDSHAKE_TIMEOUT_MS = 8_000;
    private static final int MAX_OUTBOUND = 64;
    private final Channel channel;
    final String code;
    final boolean owner;
    private final Object sendLock = new Object();
    private final ArrayDeque<Packet> outbound = new ArrayDeque<>();
    private final AtomicBoolean receiving = new AtomicBoolean();
    private boolean closed;

    private ClientLink(Channel channel, String code, boolean owner) {
        this.channel = channel;
        this.code = code;
        this.owner = owner;
        DeskMentor.daemon("client-send", this::drainOutbound).start();
    }

    static ClientLink connect(String host, int port, String code) throws IOException {
        // Validasi parameter dilakukan sebelum membuka Socket agar tidak terjadi kebocoran resource TCP (Modul 1 & 5).
        if (host == null || host.strip().isEmpty()) {
            throw new IllegalArgumentException("Alamat server tidak boleh kosong.");
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("Port harus berupa angka dari 1 sampai 65535.");
        }
        if (code == null) {
            throw new IllegalArgumentException("Kode sesi tidak boleh null.");
        }
        String normalizedHost = host.strip();
        boolean owner = code.isEmpty();
        String normalizedCode = owner ? "" : RelayServer.normalizeCode(code);
        if (!owner && !RelayServer.isValidSessionCode(normalizedCode)) {
            throw new IllegalArgumentException("Format kode sesi tidak valid. Gunakan 6 karakter huruf atau angka.");
        }

        Socket socket = new Socket();
        try {
            // Tahap 1: buka koneksi TCP dengan batas waktu agar lobi tidak membeku bila server tidak aktif.
            socket.connect(new InetSocketAddress(normalizedHost, port), CONNECT_TIMEOUT_MS);
            socket.setKeepAlive(true);
            // Tahap 2: batas waktu baca khusus handshake agar klien tidak menunggu selamanya pada server non-DeskMentor.
            socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            Channel channel = new Channel(socket);
            channel.send(owner ? Packet.signal(Kind.CREATE) : Packet.text(Kind.JOIN, normalizedCode));
            Packet reply = channel.read();
            if (reply.kind() == Kind.ERROR) {
                String reason = reply.text();
                throw new IOException(reason == null || reason.isBlank()
                        ? "Permintaan ditolak oleh server." : reason);
            }
            if (reply.kind() != Kind.READY) {
                throw new IOException("Respons handshake server tidak valid.");
            }
            String sessionCode = RelayServer.normalizeCode(reply.text());
            if (!RelayServer.isValidSessionCode(sessionCode)) {
                throw new IOException("Kode sesi dari server tidak valid.");
            }
            if (!owner && !sessionCode.equals(normalizedCode)) {
                throw new IOException("Kode sesi dari server tidak cocok.");
            }
            // Tahap 3: sesi aktif menggunakan timeout baca 0 karena koneksi bisa diam lama saat pengguna mengikuti arahan.
            socket.setSoTimeout(0);
            return new ClientLink(channel, sessionCode, owner);
        } catch (IOException | RuntimeException error) {
            RelayServer.closeQuietly(socket);
            throw error;
        }
    }

    static String describeError(Throwable error) {
        if (error == null) {
            return "Gagal terhubung ke server.";
        }
        if (error instanceof IllegalArgumentException) {
            String message = error.getMessage();
            return message == null || message.isBlank() ? "Parameter koneksi tidak valid." : message;
        }
        if (error instanceof BindException) {
            return "Alamat atau port sudah digunakan program lain. Gunakan port lain atau tutup server sebelumnya.";
        }
        if (error instanceof ConnectException) {
            return "Server tidak dapat dijangkau. Pastikan server aktif serta alamat dan port benar.";
        }
        if (error instanceof UnknownHostException) {
            return "Alamat server tidak dikenali. Periksa penulisan IP atau nama host.";
        }
        if (error instanceof SocketTimeoutException) {
            String raw = error.getMessage();
            if (raw != null && raw.toLowerCase(Locale.ROOT).contains("connect")) {
                return "Waktu tunggu koneksi ke server habis. Periksa jaringan, alamat server, atau firewall.";
            }
            return "Server tidak merespons handshake tepat waktu. Pastikan tujuan adalah server DeskMentor.";
        }
        if (error instanceof EOFException) {
            return "Koneksi ditutup server sebelum handshake selesai.";
        }
        if (error instanceof SocketException) {
            return "Koneksi jaringan terputus atau ditolak.";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? "Gagal terhubung ke server." : message;
    }

    void receive(Consumer<Packet> onPacket, Runnable onEnd) {
        Objects.requireNonNull(onPacket, "onPacket");
        Objects.requireNonNull(onEnd, "onEnd");
        // Pastikan hanya ada satu thread pembaca pada satu DataInputStream agar batas frame biner tidak rusak (Modul 1 & 3).
        if (!receiving.compareAndSet(false, true)) {
            throw new IllegalStateException("Pembaca paket sudah dijalankan.");
        }
        DeskMentor.daemon("client-read", () -> {
            try {
                while (!isClosed()) {
                    onPacket.accept(channel.read());
                }
            } catch (IOException disconnected) {
                // Penutupan lokal maupun putusnya jaringan sama-sama mengakhiri loop pembacaan.
            } finally {
                close();
                onEnd.run();
            }
        }).start();
    }

    void send(Packet packet) {
        if (packet == null) {
            return;
        }
        boolean overflow = false;
        synchronized (sendLock) {
            if (closed) {
                return;
            }
            if (packet.kind() == Kind.POINTER) {
                outbound.removeIf(queued -> queued.kind() == Kind.POINTER);
            } else if (outbound.size() >= MAX_OUTBOUND) {
                closed = true;
                outbound.clear();
                overflow = true;
                sendLock.notifyAll();
            }
            if (!overflow) {
                outbound.addLast(packet);
                sendLock.notifyAll();
            }
        }
        if (overflow) {
            RelayServer.closeQuietly(channel);
        }
    }

    private void drainOutbound() {
        try {
            while (true) {
                Packet next;
                synchronized (sendLock) {
                    while (!closed && outbound.isEmpty()) {
                        sendLock.wait();
                    }
                    if (closed) {
                        return;
                    }
                    next = outbound.pollFirst();
                }
                channel.send(next);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException error) {
            // Connection closed or failed; cleanup runs in finally.
        } finally {
            close();
        }
    }

    private boolean isClosed() {
        synchronized (sendLock) {
            return closed;
        }
    }

    @Override
    public void close() {
        synchronized (sendLock) {
            if (closed) {
                return;
            }
            closed = true;
            outbound.clear();
            sendLock.notifyAll();
        }
        RelayServer.closeQuietly(channel);
    }
}
