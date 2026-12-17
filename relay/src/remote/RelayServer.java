package remote;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import static remote.AvailabilityProtocol.*;

/** Принимает клиентов и агентов на одном TLS-порту. Каждый агент живёт независимо от клиента. */
public final class RelayServer {
    private static final Pattern AGENT_KEY = Pattern.compile("agent\\.(.+)\\.sha256");
    private final Map<String, byte[]> agents = new TreeMap<>();
    private final Map<String, AgentLink> online = new ConcurrentHashMap<>();
    private final byte[] clientHash;

    public RelayServer(Config config) {
        clientHash = config.credential("client.token.sha256");
        Set<ByteBuffer> credentials = new HashSet<>();
        credentials.add(ByteBuffer.wrap(clientHash));
        for (String key : config.keys()) {
            var match = AGENT_KEY.matcher(key);
            if (match.matches()) {
                String id = match.group(1);
                byte[] hash = config.credential(key);
                if (!validId(id) || !credentials.add(ByteBuffer.wrap(hash))) {
                    throw new IllegalArgumentException("Проверьте ID и уникальность токенов агентов");
                }
                agents.put(id, hash);
            }
        }
        if (agents.isEmpty() || agents.size() > MAX_AGENTS) {
            throw new IllegalArgumentException("Задайте от 1 до " + MAX_AGENTS + " агентов");
        }
    }

    public static void main(String[] args) {
        try {
            if (args.length >= 4 && args[0].equals("--init")) {
                Path target = Path.of(args[1]);
                RelaySetup.create(target, args[2], Arrays.asList(args).subList(3, args.length));
                System.out.println("Конфигурации и сертификат созданы в " + target.toAbsolutePath());
                return;
            }
            if (args.length != 0) {
                throw new IllegalArgumentException("Параметры запуска [--init <каталог> <адрес Relay> <ID> ...]");
            }
            Config config = new Config(Path.of("."));
            RelayServer relay = new RelayServer(config);
            SSLContext tls = RelayTls.server(config.file("tls.keystore"), config.get("tls.password").toCharArray());
            InetSocketAddress bind = new InetSocketAddress(config.get("relay.bind"), config.port());
            try (SSLServerSocket listener = RelayTls.listen(tls, bind)) {
                System.out.println("Relay запущен, TLS 1.3, адрес " + listener.getLocalSocketAddress());
                relay.run(listener);
            }
        } catch (Exception failure) {
            System.err.println("Ошибка Relay: " + failure.getMessage());
            System.exit(1);
        }
    }

    /** Ограничиваем число открытых сокетов, включая незавершённые рукопожатия TLS. */
    public void run(SSLServerSocket listener) throws IOException {
        Semaphore slots = new Semaphore(128);
        try (var sessions = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                while (!listener.isClosed()) {
                    SSLSocket socket = (SSLSocket) listener.accept();
                    if (!slots.tryAcquire()) {
                        socket.close();
                        continue;
                    }
                    sessions.execute(() -> {
                        try (socket) {
                            serve(socket);
                        } catch (IOException | GeneralSecurityException failure) {
                            System.err.println("Соединение завершено (" + failure.getClass().getSimpleName() + ")");
                        } finally {
                            slots.release();
                        }
                    });
                }
            } catch (SocketException failure) {
                if (!listener.isClosed()) {
                    throw failure;
                }
            } finally {
                sessions.shutdownNow();
            }
        }
    }

    private void serve(SSLSocket socket) throws IOException, GeneralSecurityException {
        socket.setSoTimeout(TIMEOUT_MS);
        socket.startHandshake();
        DataInputStream in = new DataInputStream(socket.getInputStream());
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        if (!VERSION.equals(in.readUTF())) {
            out.writeBoolean(false);
            return;
        }
        int role = in.readUnsignedByte();
        String id = role == AGENT ? in.readUTF() : "";
        byte[] expected = switch (role) {
            case CLIENT -> clientHash;
            case AGENT -> agents.get(id);
            default -> null;
        };
        byte[] token = new byte[32];
        byte[] digest;
        try {
            in.readFully(token);
            digest = MessageDigest.getInstance("SHA-256").digest(token);
        } finally {
            Arrays.fill(token, (byte) 0);
        }
        if (expected == null || !MessageDigest.isEqual(expected, digest)) {
            out.writeBoolean(false);
            return;
        }
        if (role == AGENT) {
            new AgentLink(id, in, out).register();
        } else {
            out.writeBoolean(true);
            socket.setSoTimeout(300_000);
            serveClient(in, out);
        }
    }

    private void serveClient(DataInputStream in, DataOutputStream out) throws IOException {
        int action;
        while ((action = in.read()) != -1) {
            switch (action) {
                case LIST -> {
                    out.writeByte(agents.size());
                    for (String id : agents.keySet()) {
                        out.writeUTF(id);
                        out.writeBoolean(online.containsKey(id));
                    }
                }
                case CHECK -> out.writeByte(check(in.readUTF()));
                default -> throw new IOException("Недопустимый тип запроса");
            }
            out.flush();
        }
    }

    /** При неоднозначном выборе клиент указывает ID явно. Отключение не меняет адресата на ходу. */
    private int check(String id) {
        AgentLink link;
        if (id.isEmpty()) {
            var connected = online.values().toArray(AgentLink[]::new);
            if (connected.length > 1) {
                return AMBIGUOUS;
            }
            link = connected.length == 1 ? connected[0] : null;
        } else {
            link = online.get(id);
        }
        return link != null && link.exchange(CHECK, DENIED) ? DENIED : UNAVAILABLE;
    }

    /** Каждая пара запрос-ответ занимает соединение целиком, в том числе при проверке связи. */
    private final class AgentLink {
        private final String id;
        private final DataInputStream in;
        private final DataOutputStream out;
        private final ReentrantLock lock = new ReentrantLock();

        private AgentLink(String id, DataInputStream in, DataOutputStream out) {
            this.id = id;
            this.in = in;
            this.out = out;
        }

        private void register() throws IOException {
            try {
                lock.lock();
                try {
                    if (online.putIfAbsent(id, this) != null) {
                        out.writeBoolean(false);
                        return;
                    }
                    out.writeBoolean(true);
                    out.flush();
                } finally {
                    lock.unlock();
                }
                System.out.println("Агент на связи: " + id);
                while (online.get(id) == this) {
                    Thread.sleep(TIMEOUT_MS);
                    exchange(PING, PING);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } finally {
                // Позднее закрытие старого соединения не снимает новую регистрацию.
                online.remove(id, this);
            }
        }

        private boolean exchange(int request, int expectedReply) {
            try {
                // Клиенту нужен запас времени на сам ответ даже при одновременных проверках.
                if (!lock.tryLock(TIMEOUT_MS / 2, TimeUnit.MILLISECONDS)) {
                    return false;
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return false;
            }
            try {
                if (online.get(id) != this) {
                    return false;
                }
                out.writeByte(request);
                out.flush();
                if (in.read() != expectedReply) {
                    throw new IOException("Агент не подтвердил проверку");
                }
                return true;
            } catch (IOException disconnected) {
                // Убираем недоступного агента до того, как следующий клиент займёт соединение.
                online.remove(id, this);
                return false;
            } finally {
                lock.unlock();
            }
        }
    }
}
