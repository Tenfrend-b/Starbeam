package dev.starbeam.platform.bridge;

import dev.starbeam.platform.api.StarbeamPlatformAPI;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Optional tiny loopback TCP server for {@link PlatformBridge}: accepts newline-delimited commands
 * on {@code 127.0.0.1} and replies with one JSON line per command. Intended for "bridge mods" that
 * cannot compile against the platform API, not as a public/network service.
 *
 * <p><b>Security.</b> Binds only to the loopback address; there is no authentication and no
 * encryption. Any local process that can reach the port can notify positions (causing a world
 * read/diff on the next tick) and read verdicts/status. It cannot register oracles, trigger resyncs
 * or close the host. Do not expose the port through a proxy/firewall rule; treat it like a local
 * admin socket and firewall the host if local users are untrusted.</p>
 *
 * <p><b>Threading.</b> Each connection is served by a daemon client thread; commands call the
 * thread-safe {@link StarbeamPlatformAPI}. The server never calls {@code tick()}; notifications sent
 * over the bridge are drained by the adapter's normal server-thread tick. {@link #close()} stops
 * accepting, closes the listener, interrupts clients and is idempotent.</p>
 */
public final class BridgeServer implements AutoCloseable {
    /** Maximum accepted command line length in characters; longer lines are rejected with an error. */
    public static final int MAX_LINE_CHARS = 4096;
    /** Idle timeout for a client connection, milliseconds (persistent clients reconnect). */
    public static final int CLIENT_IDLE_TIMEOUT_MILLIS = 120_000;

    private final StarbeamPlatformAPI api;
    private final PlatformBridge bridge;
    private final int requestedPort;

    private final Object lifecycle = new Object();
    private volatile boolean closed;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService clients;
    private volatile int boundPort = -1;

    private final AtomicLong connections = new AtomicLong();
    private final AtomicLong commands = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();

    /**
     * @param api  platform API to serve (usually {@code host.api()})
     * @param port TCP port on 127.0.0.1; {@code 0} picks an ephemeral port (read it with {@link #port()})
     */
    public BridgeServer(StarbeamPlatformAPI api, int port) {
        if (api == null) {
            throw new IllegalArgumentException("api");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
        this.api = api;
        this.bridge = new PlatformBridge(api);
        this.requestedPort = port;
    }

    /** Convenience: ephemeral loopback port. */
    public BridgeServer(StarbeamPlatformAPI api) {
        this(api, 0);
    }

    /**
     * Binds the loopback listener and starts accepting clients. Non-blocking; idempotent while
     * running. May be called again after {@link #close()} only if a new instance is created.
     *
     * @throws IOException if the loopback port cannot be bound
     */
    public void start() throws IOException {
        synchronized (lifecycle) {
            if (closed) {
                throw new IllegalStateException("BridgeServer is closed");
            }
            if (serverSocket != null) {
                return;
            }
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), requestedPort), 16);
            this.serverSocket = ss;
            this.boundPort = ss.getLocalPort();
            final AtomicInteger n = new AtomicInteger();
            ThreadFactory tf = r -> {
                Thread t = new Thread(r, "Starbeam-Bridge-Client-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            };
            this.clients = Executors.newCachedThreadPool(tf);
            Thread at = new Thread(() -> acceptLoop(ss, this.clients), "Starbeam-Bridge-Accept");
            at.setDaemon(true);
            this.acceptThread = at;
            at.start();
        }
    }

    /** True once {@link #start()} bound the listener and before {@link #close()}. */
    public boolean isRunning() {
        ServerSocket ss = serverSocket;
        return !closed && ss != null && !ss.isClosed();
    }

    /** Actual bound loopback port (after start), or the requested port before start. */
    public int port() {
        return boundPort >= 0 ? boundPort : requestedPort;
    }

    /** Address the listener is bound to (always loopback), or null before start. */
    public String hostAddress() {
        ServerSocket ss = serverSocket;
        return ss == null ? null : ss.getInetAddress().getHostAddress();
    }

    public StarbeamPlatformAPI api() {
        return api;
    }

    /** Total accepted TCP connections. */
    public long connections() {
        return connections.get();
    }

    /** Total command lines executed. */
    public long commands() {
        return commands.get();
    }

    /** Total error lines produced (bad commands, malformed lines, internal errors). */
    public long errors() {
        return errors.get();
    }

    public String statsLine() {
        return "bridge=" + (isRunning() ? "LISTEN" : "stopped") + " address=" + hostAddress() + ":" + port()
                + " connections=" + connections.get() + " commands=" + commands.get() + " errors=" + errors.get();
    }

    private void acceptLoop(ServerSocket ss, ExecutorService pool) {
        while (!closed) {
            Socket s;
            try {
                s = ss.accept();
            } catch (IOException e) {
                if (closed || ss.isClosed()) {
                    break;
                }
                continue;
            }
            connections.incrementAndGet();
            try {
                pool.execute(() -> handle(s));
            } catch (RejectedExecutionException e) {
                closeQuietly(s);
            }
        }
    }

    private void handle(Socket socket) {
        try (Socket sock = socket;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(
                     new OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8))) {
            sock.setSoTimeout(CLIENT_IDLE_TIMEOUT_MILLIS);
            while (true) {
                Line line;
                try {
                    line = readBoundedLine(in);
                } catch (SocketTimeoutException e) {
                    break;
                }
                if (line == null) {
                    break;
                }
                if (line.tooLong()) {
                    errors.incrementAndGet();
                    out.write("{\"ok\":false,\"error\":\"LINE_TOO_LONG\",\"message\":"
                            + PlatformBridge.str("command line exceeds " + MAX_LINE_CHARS + " characters") + "}");
                    out.write('\n');
                    out.flush();
                    continue;
                }
                String text = line.text().trim();
                if (text.isEmpty()) {
                    continue;
                }
                String response;
                try {
                    response = bridge.execute(text);
                } catch (Throwable t) {
                    response = "{\"ok\":false,\"error\":\"INTERNAL\",\"message\":"
                            + PlatformBridge.str(String.valueOf(t)) + "}";
                }
                commands.incrementAndGet();
                if (response.startsWith("{\"ok\":false")) {
                    errors.incrementAndGet();
                }
                out.write(response);
                out.write('\n');
                out.flush();
            }
        } catch (IOException ignored) {
            // client disconnected / socket closed during shutdown
        }
    }

    private record Line(String text, boolean tooLong) {
    }

    /**
     * Reads one line char-by-char with a hard length cap. On overflow the rest of the line is
     * consumed and a {@code tooLong} marker is returned (so the connection stays in sync).
     */
    private static Line readBoundedLine(BufferedReader in) throws IOException {
        StringBuilder sb = new StringBuilder(64);
        boolean tooLong = false;
        while (true) {
            int c = in.read();
            if (c < 0) {
                return sb.length() == 0 && !tooLong ? null : new Line(tooLong ? "" : sb.toString(), tooLong);
            }
            if (c == '\n') {
                return new Line(tooLong ? "" : sb.toString(), tooLong);
            }
            if (c == '\r') {
                continue;
            }
            if (tooLong) {
                continue;
            }
            if (sb.length() >= MAX_LINE_CHARS) {
                tooLong = true;
                sb.setLength(0);
                continue;
            }
            sb.append((char) c);
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    /** Stops the listener and clients. Idempotent. */
    @Override
    public void close() {
        ServerSocket ss;
        ExecutorService pool;
        Thread at;
        synchronized (lifecycle) {
            if (closed) {
                return;
            }
            closed = true;
            ss = serverSocket;
            pool = clients;
            at = acceptThread;
        }
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        if (pool != null) {
            pool.shutdownNow();
        }
        if (at != null) {
            try {
                at.join(1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
