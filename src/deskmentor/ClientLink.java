package deskmentor;

import deskmentor.Wire.Channel;
import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class ClientLink implements AutoCloseable {
    private final Channel channel;
    final String code;
    final boolean owner;
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(24),
            task -> DeskMentor.daemon("client-send", task));

    private ClientLink(Channel channel, String code, boolean owner) {
        this.channel = channel;
        this.code = code;
        this.owner = owner;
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
                while (!sender.isShutdown()) {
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
        if (sender.isShutdown()) {
            return;
        }
        try {
            sender.execute(() -> {
                try {
                    channel.send(packet);
                } catch (IOException error) {
                    close();
                }
            });
        } catch (RejectedExecutionException queueFullOrClosed) {
            close();
        }
    }

    @Override
    public void close() {
        RelayServer.closeQuietly(channel);
        sender.shutdownNow();
    }
}
