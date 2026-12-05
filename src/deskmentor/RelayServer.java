package deskmentor;

import deskmentor.Wire.Channel;
import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class RelayServer implements AutoCloseable {
    static final int CODE_LENGTH = 6;
    static final int MAX_CLIENTS = 16;
    private static final int HANDSHAKE_TIMEOUT_MS = 8_000;
    private static final int REJECT_TIMEOUT_MS = 1_000;
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final SecureRandom random = sessionRandom();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private final Set<PeerSender> senders = ConcurrentHashMap.newKeySet();
    private final ServerSocket listener = new ServerSocket();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Consumer<String> logger;
    // Setiap koneksi klien TCP ditangani oleh thread worker terpisah agar accept() tidak terblokir (Modul 3 & 5).
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            0, MAX_CLIENTS, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
            task -> DeskMentor.daemon("server-client", task));

    private static final class Session {
        final PeerSender owner;
        PeerSender mentor;
        Packet latest;
        int highestFrameId;
        String pendingTutorial;
        boolean ended;

        Session(PeerSender owner) {
            this.owner = owner;
        }
    }

    private static final class PeerSender implements AutoCloseable {
        private static final int MAX_QUEUE = 64;
        private final Channel channel;
        private final ArrayDeque<Packet> queue = new ArrayDeque<>();
        private boolean started;
        private boolean closed;
        private boolean closeAfterDrain;

        PeerSender(Channel channel) {
            this.channel = channel;
        }

        synchronized void start() {
            if (!started && !closed) {
                started = true;
                DeskMentor.daemon("server-send", this::drain).start();
            }
        }

        boolean enqueue(Packet packet) {
            boolean overflow = false;
            synchronized (this) {
                if (closed || closeAfterDrain) {
                    return false;
                }
                if (packet.kind() == Kind.POINTER) {
                    queue.removeIf(queued -> queued.kind() == Kind.POINTER);
                } else if (queue.size() >= MAX_QUEUE) {
                    closed = true;
                    queue.clear();
                    overflow = true;
                    notifyAll();
                }
                if (!overflow) {
                    queue.addLast(packet);
                    notifyAll();
                    return true;
                }
            }
            closeQuietly(channel);
            return false;
        }

        void closeAfterDrain(Packet finalPacket) {
            synchronized (this) {
                if (closed || closeAfterDrain) {
                    return;
                }
                if (finalPacket != null) {
                    if (queue.size() >= MAX_QUEUE) {
                        queue.removeIf(queued -> queued.kind() == Kind.POINTER);
                    }
                    queue.addLast(finalPacket);
                }
                closeAfterDrain = true;
                notifyAll();
            }
        }

        private void drain() {
            try {
                while (true) {
                    Packet next;
                    synchronized (this) {
                        while (!closed && queue.isEmpty() && !closeAfterDrain) {
                            wait();
                        }
                        if (closed || (queue.isEmpty() && closeAfterDrain)) {
                            return;
                        }
                        next = queue.pollFirst();
                    }
                    channel.send(next);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException disconnected) {
                // Socket closed or peer disconnected while draining outbound packets.
            } finally {
                close();
            }
        }

        @Override
        public void close() {
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
                queue.clear();
                notifyAll();
            }
            closeQuietly(channel);
        }
    }

    RelayServer(InetAddress address, int port) throws IOException {
        this(address, port, null);
    }

    RelayServer(InetAddress address, int port, Consumer<String> logger) throws IOException {
        this.logger = logger;
        try {
            if (address == null) {
                throw new IllegalArgumentException("Alamat bind server tidak boleh null.");
            }
            if (port < 0 || port > 65_535) {
                throw new IllegalArgumentException("Port server harus berada pada rentang 0 sampai 65535.");
            }
            // SO_REUSEADDR memungkinkan port segera dipakai kembali setelah server ditutup (Modul 5).
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(address, port));
        } catch (IOException | RuntimeException error) {
            closeQuietly(listener);
            throw error;
        }
    }

    static String normalizeCode(String raw) {
        return raw == null ? "" : raw.strip().toUpperCase(Locale.ROOT);
    }

    static boolean isValidSessionCode(String code) {
        if (code == null || code.length() != CODE_LENGTH) {
            return false;
        }
        for (int index = 0; index < code.length(); index++) {
            char ch = code.charAt(index);
            boolean letter = ch >= 'A' && ch <= 'Z';
            boolean digit = ch >= '0' && ch <= '9';
            if (!letter && !digit) {
                return false;
            }
        }
        return true;
    }

    int port() {
        return listener.getLocalPort();
    }

    int activeSessionCount() {
        return sessions.size();
    }

    int activeClientCount() {
        return clients.size();
    }

    void serve() throws IOException {
        while (!closed.get() && !listener.isClosed()) {
            Socket socket;
            try {
                socket = listener.accept();
            } catch (IOException error) {
                // Penutupan ServerSocket secara sengaja saat shutdown menghentikan accept() tanpa dianggap kegagalan.
                if (closed.get() || listener.isClosed()) {
                    return;
                }
                throw error;
            }
            clients.add(socket);
            try {
                workers.execute(() -> handle(socket));
            } catch (RejectedExecutionException fullOrClosing) {
                clients.remove(socket);
                if (!closed.get() && !listener.isClosed()) {
                    rejectServerFull(socket);
                } else {
                    closeQuietly(socket);
                }
            }
        }
    }

    private void rejectServerFull(Socket socket) {
        // Kirim paket ERROR singkat agar klien ke-(MAX_CLIENTS+1) menerima pesan jelas, bukan EOF mendadak.
        try {
            socket.setSoTimeout(REJECT_TIMEOUT_MS);
            Channel channel = new Channel(socket);
            channel.send(Packet.text(Kind.ERROR, "Server sedang penuh. Coba lagi beberapa saat."));
            socket.shutdownOutput();
            log("[SERVER] Koneksi ditolak (" + remoteAddress(socket) + "): kapasitas server penuh.");
        } catch (IOException ignored) {
            // Jika klien sudah menutup koneksi sebelum pesan terkirim, cukup tutup socket di finally.
        } finally {
            closeQuietly(socket);
        }
    }

    private void handle(Socket socket) {
        Channel channel = null;
        PeerSender self = null;
        Session session = null;
        String code = null;
        String remote = remoteAddress(socket);
        try {
            // SO_KEEPALIVE membantu OS mendeteksi koneksi yang mati mendadak tanpa memutus sesi yang hanya diam (Modul 5).
            socket.setKeepAlive(true);
            // Timeout baca diterapkan khusus selama fase handshake CREATE/JOIN agar koneksi menggantung segera diputus.
            socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            channel = new Channel(socket);
            Packet hello = channel.read();
            if (hello.kind() == Kind.CREATE) {
                self = new PeerSender(channel);
                senders.add(self);
                session = new Session(self);
                // Penguncian sesi memastikan READY masuk antrean pemilik sebelum pendamping mana pun bisa bergabung (Modul 4).
                synchronized (session) {
                    do {
                        code = newCode();
                    } while (sessions.putIfAbsent(code, session) != null);
                    self.enqueue(Packet.text(Kind.READY, code));
                }
                self.start();
                log("[SERVER] Sesi " + code + " dibuat oleh " + remote + ".");
            } else if (hello.kind() == Kind.JOIN) {
                code = normalizeCode(hello.text());
                if (!isValidSessionCode(code)) {
                    channel.send(Packet.text(Kind.ERROR,
                            "Format kode sesi tidak valid. Gunakan 6 karakter huruf atau angka."));
                    log("[SERVER] JOIN ditolak (" + remote + "): format kode tidak valid.");
                    return;
                }
                session = sessions.get(code);
                if (session == null) {
                    channel.send(Packet.text(Kind.ERROR, "Kode sesi tidak ditemukan."));
                    log("[SERVER] JOIN ditolak (" + remote + "): kode " + code + " tidak ditemukan.");
                    return;
                }
                String reject = null;
                // Pemeriksaan dan pengisian slot pendamping dilakukan atomik agar dua JOIN serentak tidak saling menimpa (Modul 4).
                synchronized (session) {
                    if (session.ended) {
                        reject = "Sesi sudah berakhir.";
                    } else if (session.mentor != null) {
                        reject = "Sesi sudah memiliki pendamping.";
                    } else {
                        self = new PeerSender(channel);
                        senders.add(self);
                        session.mentor = self;
                        self.enqueue(Packet.text(Kind.READY, code));
                        if (session.latest != null) {
                            self.enqueue(session.latest);
                        }
                        enqueue(session.owner, Packet.signal(Kind.PEER_JOINED));
                    }
                }
                if (reject != null) {
                    session = null;
                    channel.send(Packet.text(Kind.ERROR, reject));
                    log("[SERVER] JOIN ditolak (" + remote + ", kode " + code + "): " + reject);
                    return;
                }
                self.start();
                log("[SERVER] Pendamping " + remote + " bergabung ke sesi " + code + ".");
            } else {
                channel.send(Packet.text(Kind.ERROR,
                        "Handshake tidak valid. Kirim CREATE atau JOIN terlebih dahulu."));
                log("[SERVER] Handshake ditolak (" + remote + "): paket awal " + hello.kind() + ".");
                return;
            }

            // Setelah handshake READY selesai, timeout baca dikembalikan ke 0 agar sesi yang sedang diam tidak terputus.
            socket.setSoTimeout(0);
            while (!closed.get() && !socket.isClosed()) {
                Packet packet = channel.read();
                relay(session, self, packet);
            }
        } catch (IOException disconnected) {
            // Peserta lain akan menerima pembaruan status sesi pada blok cleanup di finally.
        } finally {
            clients.remove(socket);
            if (self != null) {
                senders.remove(self);
            }
            if (session != null && code != null && self != null) {
                leave(code, session, self);
            } else if (self != null) {
                self.close();
            } else {
                closeQuietly(socket);
            }
        }
    }

    private void relay(Session session, PeerSender sender, Packet packet) {
        synchronized (session) {
            if (session.ended) {
                return;
            }
            // Pastikan pengirim masih merupakan anggota aktif (pengguna atau pendamping sah) dari sesi ini.
            boolean owner = sender == session.owner;
            boolean mentor = !owner && sender == session.mentor;
            if (!owner && !mentor) {
                return;
            }
            PeerSender recipient = owner ? session.mentor : session.owner;
            switch (packet.kind()) {
                case FRAME -> {
                    if (owner && packet.frame() > session.highestFrameId) {
                        session.highestFrameId = packet.frame();
                        session.latest = packet;
                        enqueue(recipient, packet);
                    }
                }
                case STOP -> {
                    if (owner) {
                        session.latest = null;
                        enqueue(recipient, packet);
                    }
                }
                case POINTER, MARK -> {
                    if (mentor && session.latest != null && session.latest.frame() == packet.frame()) {
                        enqueue(recipient, packet);
                    }
                }
                case CHAT -> enqueue(recipient, packet);
                case NEXT_SCREEN, REVIEW -> {
                    // Permintaan layar hanya memberi tahu pengguna, tanpa mengambil gambar.
                    if (mentor) enqueue(session.owner, packet);
                }
                case TUTORIAL_HTML -> {
                    if (!mentor) return;
                    if (session.pendingTutorial != null) {
                        enqueue(sender, Packet.text(Kind.ERROR, "Masih menunggu konfirmasi tutorial."));
                    } else if (session.owner.enqueue(packet)) {
                        session.pendingTutorial = packet.text();
                    }
                }
                case TUTORIAL_RECEIVED -> {
                    // Hanya pengguna yang dapat mengonfirmasi transfer aktif di sesi ini.
                    if (owner && packet.text().equals(session.pendingTutorial)) {
                        session.pendingTutorial = null;
                        enqueue(session.mentor, packet);
                    }
                }
                default -> { }
            }
        }
    }

    private void leave(String code, Session session, PeerSender member) {
        boolean ownerLeft = false;
        boolean mentorLeft = false;
        synchronized (session) {
            if (member == session.owner) {
                ownerLeft = !session.ended;
                session.ended = true;
                sessions.remove(code, session);
                PeerSender mentor = session.mentor;
                session.mentor = null;
                session.pendingTutorial = null;
                if (mentor != null) {
                    mentor.closeAfterDrain(Packet.signal(Kind.SESSION_ENDED));
                }
            } else if (member == session.mentor) {
                session.mentor = null;
                session.pendingTutorial = null;
                mentorLeft = !session.ended;
                if (mentorLeft) {
                    enqueue(session.owner, Packet.signal(Kind.PEER_LEFT));
                }
            }
        }
        member.close();
        if (ownerLeft) {
            log("[SERVER] Sesi " + code + " berakhir (pengguna keluar).");
        } else if (mentorLeft) {
            log("[SERVER] Pendamping keluar dari sesi " + code + " (slot dibuka kembali).");
        }
    }

    private static SecureRandom sessionRandom() {
        try {
            return SecureRandom.getInstance("Windows-PRNG");
        } catch (NoSuchAlgorithmException unavailable) {
            return new SecureRandom();
        }
    }

    private String newCode() {
        StringBuilder code = new StringBuilder(6);
        for (int index = 0; index < 6; index++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    private static void enqueue(PeerSender sender, Packet packet) {
        if (sender != null) {
            sender.enqueue(packet);
        }
    }

    private void log(String message) {
        if (logger != null) {
            logger.accept(message);
        }
    }

    private static String remoteAddress(Socket socket) {
        SocketAddress address = socket.getRemoteSocketAddress();
        return address == null ? "tidak-diketahui" : address.toString();
    }

    static void closeQuietly(AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception ignored) { }
        }
    }

    @Override
    public void close() {
        // Penutupan dibuat idempoten agar pemanggilan ulang dari shutdown hook atau try-with-resources tetap aman.
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        closeQuietly(listener);
        workers.shutdownNow();
        senders.forEach(PeerSender::close);
        clients.forEach(RelayServer::closeQuietly);
        sessions.clear();
        senders.clear();
        clients.clear();
    }
}
