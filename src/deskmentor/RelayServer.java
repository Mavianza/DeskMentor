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
    private final ServerSocket listener = new ServerSocket();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            0, 16, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
            task -> DeskMentor.daemon("server-client", task));

    private static final class Session {
        final Channel owner;
        Channel mentor;
        Packet latest;
        boolean ended;

        Session(Channel owner) {
            this.owner = owner;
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
        Session session = null;
        String code = null;
        try {
            socket.setSoTimeout(8_000);
            channel = new Channel(socket);
            Packet hello = channel.read();
            if (hello.kind() == Kind.CREATE) {
                session = new Session(channel);
                do {
                    code = newCode();
                } while (sessions.putIfAbsent(code, session) != null);
                channel.send(Packet.text(Kind.READY, code));
            } else if (hello.kind() == Kind.JOIN) {
                code = hello.text();
                session = sessions.get(code);
                if (session == null) {
                    channel.send(Packet.text(Kind.ERROR, "Kode sesi tidak ditemukan."));
                    return;
                }
                synchronized (session) {
                    if (session.ended || session.mentor != null) {
                        channel.send(Packet.text(Kind.ERROR, "Sesi sudah ditutup atau sudah memiliki pendamping."));
                        return;
                    }
                    channel.send(Packet.text(Kind.READY, code));
                    session.mentor = channel;
                    if (session.latest != null) {
                        channel.send(session.latest);
                    }
                    deliver(session.owner, Packet.signal(Kind.PEER_JOINED));
                }
            } else {
                return;
            }

            socket.setSoTimeout(0);
            while (!socket.isClosed()) {
                Packet packet = channel.read();
                relay(session, channel, packet);
            }
        } catch (IOException disconnected) {
            // The other participant receives a status update in the cleanup below.
        } finally {
            closeQuietly(socket);
            clients.remove(socket);
            if (session != null && code != null) {
                leave(code, session, channel);
            }
        }
    }

    private void relay(Session session, Channel sender, Packet packet) {
        synchronized (session) {
            if (session.ended) {
                return;
            }
            boolean owner = sender == session.owner;
            Channel recipient = owner ? session.mentor : session.owner;
            switch (packet.kind()) {
                case FRAME -> {
                    if (owner) {
                        session.latest = packet;
                        deliver(recipient, packet);
                    }
                }
                case STOP -> {
                    if (owner) {
                        session.latest = null;
                        deliver(recipient, packet);
                    }
                }
                case POINTER, MARK -> {
                    if (!owner && sender == session.mentor && session.latest != null
                            && session.latest.frame() == packet.frame()) {
                        deliver(recipient, packet);
                    }
                }
                case CHAT -> deliver(recipient, packet);
                default -> { }
            }
        }
    }

    private void leave(String code, Session session, Channel member) {
        synchronized (session) {
            if (member == session.owner) {
                session.ended = true;
                sessions.remove(code, session);
                deliver(session.mentor, Packet.signal(Kind.SESSION_ENDED));
                closeQuietly(session.mentor);
            } else if (member == session.mentor) {
                session.mentor = null;
                if (!session.ended) {
                    deliver(session.owner, Packet.signal(Kind.PEER_LEFT));
                }
            }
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

    private static void deliver(Channel channel, Packet packet) {
        if (channel == null) {
            return;
        }
        try {
            channel.send(packet);
        } catch (IOException disconnected) {
            closeQuietly(channel);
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
        clients.forEach(RelayServer::closeQuietly);
    }
}
