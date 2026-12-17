package remote;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;

/** Сообщения проверки связи и отказа. Значение байта зависит от роли и этапа обмена. */
public final class AvailabilityProtocol {
    public static final String VERSION = "availability/1";
    public static final int AGENT = 1;
    public static final int CLIENT = 2;
    public static final int PING = 1;
    public static final int LIST = 2;
    public static final int CHECK = 3;
    public static final int DENIED = 4;
    public static final int UNAVAILABLE = 5;
    public static final int AMBIGUOUS = 6;
    public static final int MAX_AGENTS = 64;
    public static final int TIMEOUT_MS = 10_000;

    private AvailabilityProtocol() {}

    public static boolean validId(String id) {
        return id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,47}");
    }

    /** Только после проверки сертификата и адреса Relay предъявляем токен роли. */
    public static SSLSocket connect(Config config, int role) throws IOException, GeneralSecurityException {
        String id = role == AGENT ? config.get("agent.id") : "";
        if (role == AGENT && !validId(id)) {
            throw new IllegalArgumentException("Некорректный agent.id");
        }
        SSLContext trust = RelayTls.client(config.file("tls.certificate"));
        SSLSocket socket;
        try {
            socket = RelayTls.connect(trust, config.get("relay.host"), config.port(), TIMEOUT_MS);
        } catch (SSLHandshakeException failure) {
            throw new IOException("Сбой TLS. Сверьте адрес Relay и отпечаток relay.cer. " + failure.getMessage(), failure);
        }
        try {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            byte[] token = config.credential("auth.token");
            try {
                out.writeUTF(VERSION);
                out.writeByte(role);
                if (role == AGENT) {
                    out.writeUTF(id);
                }
                out.write(token);
                out.flush();
            } finally {
                Arrays.fill(token, (byte) 0);
            }
            if (!new DataInputStream(socket.getInputStream()).readBoolean()) {
                throw new IOException("Relay отклонил подключение. Проверьте роль, токен и занятость ID агента");
            }
            return socket;
        } catch (IOException | RuntimeException failure) {
            socket.close();
            throw failure;
        }
    }
}
