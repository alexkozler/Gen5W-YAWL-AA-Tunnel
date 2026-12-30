import com.genymobile.gnirehtet.relay.Log;
import com.genymobile.gnirehtet.relay.RelaySession;
import com.genymobile.gnirehtet.relay.SocketBinder;
import com.yawl.aatunnel.Protocol;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The phone's relay as the app runs it, without Android around it. It answers the cars that call. A car's test asks for
 * more on port 7000: "call" makes the phone call that car, "stop" ends its link as when mobile data goes.
 */
public final class Phone {
    private static final Map<String, RelaySession> LINKS = new ConcurrentHashMap<>();
    private static final SocketBinder ANY = new SocketBinder() {
        @Override public void bind(Socket socket) { }
        @Override public void bind(DatagramSocket socket) { }
    };

    public static void main(String[] args) throws Exception {
        Log.setDiagnosticSink(line -> System.out.println("relay: " + line));
        ServerSocketChannel cars = ServerSocketChannel.open().bind(new InetSocketAddress(Protocol.PORT));
        ServerSocketChannel wishes = ServerSocketChannel.open().bind(new InetSocketAddress(7000));
        ServerSocketChannel androidAuto = ServerSocketChannel.open().bind(new InetSocketAddress(5277));
        thread(() -> { while (true) carry(cars.accept()); });
        System.out.println("ready");
        while (true) {
            try (SocketChannel wish = wishes.accept()) {
                String car = wish.socket().getInetAddress().getHostAddress();
                String what = new DataInputStream(wish.socket().getInputStream()).readLine();
                if (what.equals("call")) thread(() -> carry(SocketChannel.open(new InetSocketAddress(car, Protocol.PORT))));
                if (what.equals("stop")) LINKS.get(car).stop("mobile data lost");
            }
        }
    }

    private interface Work { void run() throws Exception; }

    private static void thread(Work work) {
        Thread t = new Thread(() -> {
            try { work.run(); } catch (Exception e) { System.out.println("phone: " + e); }
        });
        t.setDaemon(true);
        t.start();
    }

    private static void carry(SocketChannel channel) {
        thread(() -> {
            try (SocketChannel car = channel) {
                ByteBuffer hello = ByteBuffer.allocate(Protocol.HELLO_LENGTH);
                while (hello.hasRemaining()) if (car.read(hello) < 0) throw new IOException("the car did not want us");
                if (!Protocol.isHello(hello.array())) throw new IOException("no hello");
                car.write(ByteBuffer.wrap(Protocol.hello()));
                RelaySession session = new RelaySession(car, ANY);
                LINKS.put(car.socket().getInetAddress().getHostAddress(), session);
                System.out.println("link up");
                System.out.println("link ended: " + session.run());
            }
        });
    }
}
