package deskmentor;

import deskmentor.Wire.*;
import java.io.*;
import java.net.*;
import java.util.Arrays;
import static deskmentor.Wire.Kind.*;

public final class TcpWorkflowTest {
    private static final InetAddress HOST = InetAddress.getLoopbackAddress();

    private static class Peer implements AutoCloseable {
        final Socket socket;
        final Channel channel;
        final String code;

        Peer(int port, String joinCode) throws IOException {
            socket = new Socket(HOST, port);
            socket.setSoTimeout(5000);
            channel = new Channel(socket);
            channel.send(joinCode == null ? Packet.signal(CREATE) : Packet.text(JOIN, joinCode));
            code = expect(READY).text();
        }

        Packet expect(Kind kind) throws IOException {
            Packet packet = channel.read();
            if (packet.kind() != kind) throw new AssertionError(kind + " != " + packet.kind());
            return packet;
        }

        public void close() throws IOException { channel.close(); }
    }

    public static void main(String[] args) throws Exception {
        try (RelayServer server = new RelayServer(HOST, 0)) {
            Thread worker = new Thread(() -> {
                try { server.serve(); } catch (IOException e) { throw new UncheckedIOException(e); }
            });
            worker.start();
            int port = server.port();
            try (Peer user = new Peer(port, null); Peer other = new Peer(port, null);
                 Peer second = new Peer(port, other.code)) {
                other.expect(PEER_JOINED);
                try (Peer mentor = new Peer(port, user.code)) {
                    user.expect(PEER_JOINED);
                    mentor.channel.send(Packet.signal(NEXT_SCREEN));
                    mentor.channel.send(Packet.signal(REVIEW));
                    user.expect(NEXT_SCREEN);
                    user.expect(REVIEW);
                    byte[] html = ("<html>uji ✓" + "x".repeat(1_700_000) + "</html>")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    Packet transfer = Packet.tutorial(html);
                    user.channel.send(Packet.signal(NEXT_SCREEN));
                    user.channel.send(Packet.signal(REVIEW));
                    user.channel.send(transfer);
                    user.channel.send(Packet.text(CHAT, "uji peran"));
                    mentor.expect(CHAT);
                    mentor.channel.send(transfer);
                    Packet received = user.expect(TUTORIAL_HTML);
                    if (!Arrays.equals(received.htmlBytes(), html)) throw new AssertionError("Data berubah");
                    mentor.channel.send(transfer);
                    mentor.expect(ERROR);
                    user.channel.send(Packet.tutorial(new byte[]{1}).receipt());
                    user.channel.send(received.receipt());
                    if (!mentor.expect(TUTORIAL_RECEIVED).text().equals(transfer.text()))
                        throw new AssertionError("ID salah");
                    user.channel.send(received.receipt());
                    user.channel.send(Packet.text(CHAT, "akhir"));
                    mentor.expect(CHAT);
                    second.channel.send(Packet.text(CHAT, "isolasi"));
                    other.expect(CHAT);
                    mentor.channel.send(Packet.tutorial(new byte[Wire.MAX_HTML_BYTES]));
                    user.expect(TUTORIAL_HTML);
                }
                user.expect(PEER_LEFT);
                // TCP10: putus sesudah header dan satu byte. Paket parsial tidak boleh diteruskan.
                for (int length : new int[]{100, 0, -1, Wire.MAX_HTML_BYTES + 1}) {
                    try (Peer broken = new Peer(port, user.code)) {
                        user.expect(PEER_JOINED);
                        DataOutputStream out = new DataOutputStream(broken.socket.getOutputStream());
                        out.writeByte(TUTORIAL_HTML.ordinal());
                        out.writeUTF(java.util.UUID.randomUUID().toString());
                        out.writeInt(length);
                        if (length == 100) out.writeByte(1);
                        out.flush();
                        broken.socket.shutdownOutput();
                        user.expect(PEER_LEFT);
                    }
                }
                try (Peer retry = new Peer(port, user.code)) {
                    user.expect(PEER_JOINED);
                    retry.channel.send(Packet.tutorial(new byte[]{1,2,3}));
                    user.channel.send(user.expect(TUTORIAL_HTML).receipt());
                    retry.expect(TUTORIAL_RECEIVED);
                }
            }
        }
        System.out.println("TcpWorkflowTest passed (TCP10, roles, isolation, limits, ACK, rejoin)");
    }
}
