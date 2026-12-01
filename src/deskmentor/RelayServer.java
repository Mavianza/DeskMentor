package deskmentor;

import deskmentor.Wire.Channel;
import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class RelayServer implements AutoCloseable {
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final SecureRandom random = sessionRandom();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private final Set<PeerSender> senders = ConcurrentHashMap.newKeySet();
    private final ServerSocket listener = new ServerSocket();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            0, 16, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
            task -> DeskMentor.daemon("server-client", task));

    private static final class Session {
        final PeerSender owner;
        PeerSender mentor;
        Packet latest;
        int highestFrameId;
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
        try {
            listener.bind(new InetSocketAddress(address, port));
        } catch (IOException error) {
            listener.close();
            throw error;
        }
    }

    int port() {
        return listener.getLocalPort();
    }

    void serve() throws IOException {
        while (!listener.isClosed()) {
            Socket socket = listener.accept();
            clients.add(socket);
            try {
                workers.execute(() -> handle(socket));
            } catch (RejectedExecutionException fullOrClosing) {
                clients.remove(socket);
                closeQuietly(socket);
            }
        }
    }

    private void handle(Socket socket) {
        Channel channel = null;
        PeerSender self = null;
        Session session = null;
        String code = null;
        try {
            socket.setSoTimeout(8_000);
            channel = new Channel(socket);
            Packet hello = channel.read();
            if (hello.kind() == Kind.CREATE) {
                self = new PeerSender(channel);
                senders.add(self);
                session = new Session(self);
                synchronized (session) {
                    do {
                        code = newCode();
                    } while (sessions.putIfAbsent(code, session) != null);
                    self.enqueue(Packet.text(Kind.READY, code));
                }
                self.start();
            } else if (hello.kind() == Kind.JOIN) {
                code = hello.text();
                session = sessions.get(code);
                if (session == null) {
                    channel.send(Packet.text(Kind.ERROR, "Kode sesi tidak ditemukan."));
                    return;
                }
                String reject = null;
                synchronized (session) {
                    if (session.ended || session.mentor != null) {
                        reject = "Sesi sudah ditutup atau sudah memiliki pendamping.";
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
                    return;
                }
                self.start();
            } else {
                return;
            }

            socket.setSoTimeout(0);
            while (!socket.isClosed()) {
                Packet packet = channel.read();
                relay(session, self, packet);
            }
        } catch (IOException disconnected) {
            // The other participant receives a status update in the cleanup below.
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
            boolean owner = sender == session.owner;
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
                    if (!owner && sender == session.mentor && session.latest != null
                            && session.latest.frame() == packet.frame()) {
                        enqueue(recipient, packet);
                    }
                }
                case CHAT -> enqueue(recipient, packet);
                // Anggota 1 & 2: tambahkan routing pesan Instruksi dan Hasil di sini setelah Wire.Kind disepakati.
                default -> { }
            }
        }
    }

    private void leave(String code, Session session, PeerSender member) {
        synchronized (session) {
            if (member == session.owner) {
                session.ended = true;
                sessions.remove(code, session);
                PeerSender mentor = session.mentor;
                session.mentor = null;
                if (mentor != null) {
                    mentor.closeAfterDrain(Packet.signal(Kind.SESSION_ENDED));
                }
            } else if (member == session.mentor) {
                session.mentor = null;
                if (!session.ended) {
                    enqueue(session.owner, Packet.signal(Kind.PEER_LEFT));
                }
            }
        }
        member.close();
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

    static void closeQuietly(AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception ignored) { }
        }
    }

    @Override
    public void close() {
        closeQuietly(listener);
        workers.shutdownNow();
        senders.forEach(PeerSender::close);
        clients.forEach(RelayServer::closeQuietly);
    }
}
