package remote;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/** Выпускает сертификат Relay и отдельные учётные данные для проверки доступности агентов. */
public final class RelaySetup {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();
    private final Deque<Path> created = new ArrayDeque<>();

    private RelaySetup() {}

    /** Создаёт новый каталог. При сбое удаляет только файлы и папки этого запуска. */
    public static void create(Path directory, String host, List<String> agentIds)
            throws IOException, GeneralSecurityException, InterruptedException {
        String san = subjectAltName(host);
        if (agentIds.isEmpty() || agentIds.size() > AvailabilityProtocol.MAX_AGENTS) {
            throw new IllegalArgumentException("Число агентов от 1 до " + AvailabilityProtocol.MAX_AGENTS);
        }
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String id : agentIds) {
            // Имена папок должны однозначно переноситься между Linux и Windows.
            if (!AvailabilityProtocol.validId(id) || id.endsWith(".") || !names.add(id)
                    || id.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?")) {
                throw new IllegalArgumentException("Недопустимый или повторный идентификатор агента");
            }
        }

        RelaySetup setup = new RelaySetup();
        try {
            setup.folder(directory);
            Path relay = setup.folder(directory.resolve("relay"));
            String password = HEX.formatHex(randomBytes());
            byte[] certificate = setup.generateCertificate(relay.resolve("relay.p12"), san, password);
            StringBuilder config = new StringBuilder("relay.bind=127.0.0.1\nrelay.port=9000\ntls.keystore=relay.p12\n");
            config.append("tls.password=").append(password).append('\n');
            String clientHash = setup.writePeer(directory.resolve("client"), host, certificate, null);
            config.append("client.token.sha256=").append(clientHash).append('\n');
            Path agents = setup.folder(directory.resolve("agents"));
            for (String id : agentIds) {
                String hash = setup.writePeer(agents.resolve(id), host, certificate, id);
                config.append("agent.").append(id).append(".sha256=").append(hash).append('\n');
            }
            setup.write(relay.resolve("config.properties"), config.toString().getBytes(StandardCharsets.US_ASCII));
        } catch (IOException | GeneralSecurityException | InterruptedException | RuntimeException failure) {
            for (Path path : setup.created) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }

    private static String subjectAltName(String host) throws IOException {
        if (host.matches("[0-9.]+") && !host.equals("0.0.0.0") && host.split("\\.", -1).length == 4) {
            for (String part : host.split("\\.", -1)) {
                if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) {
                    throw new IllegalArgumentException("Некорректный IPv4-адрес Relay");
                }
            }
            return "IP:" + host;
        } else if (host.contains(":") && host.matches("[0-9a-fA-F:]+")) {
            InetAddress address = InetAddress.getByName(host);
            if (address instanceof Inet6Address && !address.isAnyLocalAddress()) {
                return "IP:" + host;
            }
        } else if (host.length() <= 253 && host.matches(".*[A-Za-z].*")) {
            for (String label : host.split("\\.", -1)) {
                if (!label.matches("[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?")) {
                    throw new IllegalArgumentException("Некорректное DNS-имя Relay");
                }
            }
            return "DNS:" + host;
        }
        throw new IllegalArgumentException("Укажите один IP-адрес или DNS-имя Relay");
    }

    private byte[] generateCertificate(Path store, String san, String password)
            throws IOException, InterruptedException, GeneralSecurityException {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        Path tool = Path.of(System.getProperty("java.home"), "bin", executable);
        ProcessBuilder command = new ProcessBuilder(tool.toString(), "-genkeypair", "-alias", "relay",
                "-keystore", store.toAbsolutePath().toString(), "-storetype", "PKCS12", "-storepass:env", "RELAY_STORE_PASSWORD",
                "-keyalg", "EC", "-groupname", "secp384r1", "-validity", "1825", "-dname", "CN=Relay",
                "-ext", "SAN=" + san, "-ext", "EKU=serverAuth", "-noprompt");
        command.environment().put("RELAY_STORE_PASSWORD", password);
        created.push(store);
        Process process = command.inheritIO().start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("keytool не выпустил сертификат Relay");
            }
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor();
            }
        }
        restrictFile(store);
        KeyStore keys = KeyStore.getInstance(store.toFile(), password.toCharArray());
        return keys.getCertificate("relay").getEncoded();
    }

    private String writePeer(Path directory, String host, byte[] certificate, String agentId)
            throws IOException, GeneralSecurityException {
        folder(directory);
        write(directory.resolve("relay.cer"), certificate);
        byte[] token = randomBytes();
        String config = "relay.host=" + host + "\nrelay.port=9000\ntls.certificate=relay.cer\n"
                + "auth.token=" + HEX.formatHex(token) + "\n";
        if (agentId != null) {
            config += "agent.id=" + agentId + "\n";
        }
        write(directory.resolve("config.properties"), config.getBytes(StandardCharsets.US_ASCII));
        return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(token));
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private Path folder(Path directory) throws IOException {
        if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectory(directory);
        }
        created.push(directory);
        return directory;
    }

    private void write(Path path, byte[] data) throws IOException {
        Files.createFile(path);
        created.push(path);
        restrictFile(path);
        Files.write(path, data, StandardOpenOption.WRITE);
    }

    private static void restrictFile(Path path) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        }
    }
}
