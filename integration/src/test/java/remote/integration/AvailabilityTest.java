package remote.integration;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import remote.Agent;
import remote.Config;
import remote.RelayServer;
import remote.RelaySetup;
import remote.RelayTls;

import static org.junit.jupiter.api.Assertions.*;
import static remote.AvailabilityProtocol.*;

/** Все участники открывают исходящие TLS-соединения к одному локальному порту Relay. */
@Timeout(30)
class AvailabilityTest {
    @TempDir
    Path directory;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private SSLServerSocket listener;
    private Future<?> server;
    private Config client;
    private Config office;
    private Config laptop;

    @BeforeEach
    void startRelay() throws Exception {
        Path lab = directory.resolve("lab");
        RelaySetup.create(lab, "127.0.0.1", List.of("office", "laptop"));
        Config config = new Config(lab.resolve("relay"));
        var tls = RelayTls.server(config.file("tls.keystore"), config.get("tls.password").toCharArray());
        listener = RelayTls.listen(tls, new InetSocketAddress("127.0.0.1", 0));
        client = peer(lab.resolve("client"));
        office = peer(lab.resolve("agents/office"));
        laptop = peer(lab.resolve("agents/laptop"));
        var relay = new RelayServer(config);
        server = workers.submit(() -> {
            relay.run(listener);
            return null;
        });
    }

    private Config peer(Path folder) throws IOException {
        Path file = folder.resolve("config.properties");
        Files.writeString(file, Files.readString(file).replace("relay.port=9000", "relay.port=" + listener.getLocalPort()));
        return new Config(folder);
    }

    @AfterEach
    void stopRelay() throws Exception {
        try {
            if (listener != null) {
                listener.close();
            }
            if (server != null) {
                server.get(5, TimeUnit.SECONDS);
            }
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void multipleAgentsStayAvailableAcrossClientSessions() throws Exception {
        try (var first = startAgent(office)) {
            try (var user = connect(client, CLIENT)) {
                assertEquals(Map.of("office", true, "laptop", false), statuses(user));
                assertEquals(DENIED, check(user, ""));
                assertEquals(DENIED, check(user, "office"));
                assertEquals(UNAVAILABLE, check(user, "laptop"));
            }

            try (var second = startAgent(laptop); var user = connect(client, CLIENT)) {
                assertEquals(Map.of("office", true, "laptop", true), statuses(user));
                assertEquals(AMBIGUOUS, check(user, ""));
                assertEquals(DENIED, check(user, "office"));
                assertEquals(DENIED, check(user, "laptop"));
                assertEquals(UNAVAILABLE, check(user, "unknown"));
            }
        }
    }

    @Test
    void twoClientsCanCheckOneAgentWithoutSharingResponses() throws Exception {
        try (var agent = startAgent(office);
             var first = connect(client, CLIENT);
             var second = connect(client, CLIENT)) {
            Future<Integer> checkFirst = workers.submit(() -> check(first, "office"));
            assertEquals(DENIED, check(second, ""));
            assertEquals(DENIED, checkFirst.get(5, TimeUnit.SECONDS));
            assertTrue(statuses(first).get("office"));
        }
    }

    @Test
    void credentialsCannotBeReusedAcrossRolesOrIds() throws Exception {
        assertThrows(IOException.class, () -> connect(office, CLIENT));
        Path file = directory.resolve("lab/agents/office/config.properties");
        Files.writeString(file, Files.readString(file).replace("agent.id=office", "agent.id=laptop"));
        Config impostor = new Config(file.getParent());
        assertThrows(IOException.class, () -> connect(impostor, AGENT));
        try (var first = startAgent(office); var user = connect(client, CLIENT)) {
            assertThrows(IOException.class, () -> connect(office, AGENT));
            assertEquals(DENIED, check(user, "office"));
        }
    }

    @Test
    void lostAgentCannotLeakItsSessionOrChangeTheTarget() throws Exception {
        try (var user = connect(client, CLIENT); var backup = startAgent(laptop)) {
            try (var broken = connect(office, AGENT)) {
                assertTrue(statuses(user).get("office"));
                broken.shutdownOutput();
                assertEquals(UNAVAILABLE, check(user, "office"));
            }
            assertFalse(statuses(user).get("office"));
            try (var replacement = startAgent(office)) {
                assertEquals(DENIED, check(user, "office"));
                assertEquals(DENIED, check(user, "laptop"));
            }
        }
    }

    private SSLSocket startAgent(Config config) throws Exception {
        SSLSocket socket = connect(config, AGENT);
        workers.submit(() -> {
            try (socket) {
                Agent.run(socket);
            }
            return null;
        });
        return socket;
    }

    private static int check(SSLSocket user, String id) throws IOException {
        var out = new DataOutputStream(user.getOutputStream());
        out.writeByte(CHECK);
        out.writeUTF(id);
        out.flush();
        return user.getInputStream().read();
    }

    private static Map<String, Boolean> statuses(SSLSocket user) throws IOException {
        user.getOutputStream().write(LIST);
        var in = new DataInputStream(user.getInputStream());
        int count = in.readUnsignedByte();
        Map<String, Boolean> states = new TreeMap<>();
        for (int i = 0; i < count; i++) {
            states.put(in.readUTF(), in.readBoolean());
        }
        return states;
    }
}
