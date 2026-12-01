package deskmentor;

import deskmentor.Wire.Channel;
import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.function.Consumer;

final class ClientLink implements AutoCloseable {
    private static final int MAX_OUTBOUND = 64;
    private final Channel channel;
    final String code;
    final boolean owner;
    private final Object sendLock = new Object();
    private final ArrayDeque<Packet> outbound = new ArrayDeque<>();
    private boolean closed;

    private ClientLink(Channel channel, String code, boolean owner) {
        this.channel = channel;
        this.code = code;
        this.owner = owner;
        DeskMentor.daemon("client-send", this::drainOutbound).start();
    }

    static ClientLink connect(String host, int port, String code) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 5_000);
            socket.setSoTimeout(8_000);
            Channel channel = new Channel(socket);
            boolean owner = code.isEmpty();
            channel.send(owner ? Packet.signal(Kind.CREATE) : Packet.text(Kind.JOIN, code));
            Packet reply = channel.read();
            if (reply.kind() != Kind.READY) {
                throw new IOException(reply.kind() == Kind.ERROR ? reply.text() : "Respons server tidak valid.");
            }
            socket.setSoTimeout(0);
            return new ClientLink(channel, reply.text(), owner);
        } catch (IOException error) {
            RelayServer.closeQuietly(socket);
            throw error;
        }
    }

    void receive(Consumer<Packet> onPacket, Runnable onEnd) {
        DeskMentor.daemon("client-read", () -> {
            try {
                while (!isClosed()) {
                    onPacket.accept(channel.read());
                }
            } catch (IOException disconnected) {
                // A deliberate local close and a lost connection both end the reader.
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
