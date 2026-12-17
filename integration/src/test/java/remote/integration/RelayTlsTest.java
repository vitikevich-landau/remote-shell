package remote.integration;

import java.net.InetSocketAddress;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import remote.RelaySetup;
import remote.RelayTls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Проверяет подлинность Relay на настоящих TLS-соединениях внутри одной машины. */
@Timeout(20)
class RelayTlsTest {
    private static final String HOST = "127.0.0.1";
    private static final int TIMEOUT_MS = 5_000;
    @TempDir
    static Path directory;
    private static Path local;
    private static Path other;

    @BeforeAll
    @Timeout(75)
    static void issueCertificates() throws Exception {
        local = directory.resolve("local");
        other = directory.resolve("other");
        RelaySetup.create(local, HOST, List.of("lab"));
        RelaySetup.create(other, "other.invalid", List.of("lab"));
    }

    @Test
    void negotiatesTls13WithTrustedRelay() throws Exception {
        assertEquals("TLSv1.3", negotiate(local, local.resolve("agents/lab/relay.cer")));
    }

    @Test
    void rejectsUntrustedCertificateEvenWhenAddressMatches() {
        assertThrows(SSLHandshakeException.class, () -> negotiate(local, other.resolve("client/relay.cer")));
    }

    @Test
    void rejectsTrustedCertificateForAnotherAddress() {
        assertThrows(SSLHandshakeException.class, () -> negotiate(other, other.resolve("client/relay.cer")));
    }

    @Test
    void repeatedSetupPreservesKeysAndCredentials() throws Exception {
        Path store = local.resolve("relay/relay.p12");
        Path settings = local.resolve("client/config.properties");
        byte[] keyStore = Files.readAllBytes(store);
        byte[] config = Files.readAllBytes(settings);
        assertThrows(FileAlreadyExistsException.class, () -> RelaySetup.create(local, HOST, List.of("lab")));
        // При ошибке сравнения секреты из файлов не должны попасть в отчёт.
        assertTrue(Arrays.equals(keyStore, Files.readAllBytes(store)));
        assertTrue(Arrays.equals(config, Files.readAllBytes(settings)));
    }

    private static String negotiate(Path bundle, Path certificate) throws Exception {
        Properties config = new Properties();
        try (var input = Files.newInputStream(bundle.resolve("relay/config.properties"))) {
            config.load(input);
        }
        var server = RelayTls.server(bundle.resolve("relay/relay.p12"), config.getProperty("tls.password").toCharArray());
        var client = RelayTls.client(certificate);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor();
             var listener = RelayTls.listen(server, new InetSocketAddress(HOST, 0))) {
            listener.setSoTimeout(TIMEOUT_MS);
            var handshake = workers.submit(() -> {
                try (var peer = (SSLSocket) listener.accept()) {
                    peer.setSoTimeout(TIMEOUT_MS);
                    peer.startHandshake();
                    return peer.getSession().getProtocol();
                }
            });
            String protocol;
            try (var socket = RelayTls.connect(client, HOST, listener.getLocalPort(), TIMEOUT_MS)) {
                protocol = socket.getSession().getProtocol();
            }
            // Сначала обе стороны обмениваются close_notify. Теперь можно ждать завершения задачи.
            assertEquals(protocol, handshake.get(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            return protocol;
        }
    }
}
