package remote;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Objects;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

/** TLS 1.3 для Relay. У каждого контекста свои ключи и настройки доверия. */
public final class RelayTls {
    private static final String VERSION = "TLSv1.3";

    private RelayTls() {}

    /** Загружает единственный закрытый ключ и сертификат Relay из файла PKCS12. */
    public static SSLContext server(Path keyStore, char[] password) throws IOException, GeneralSecurityException {
        if (password == null || password.length == 0) {
            throw new KeyStoreException("Задайте пароль хранилища Relay");
        }
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(keyStore)) {
            keys.load(input, password);
        }
        if (keys.size() != 1) {
            throw new KeyStoreException("Хранилище Relay должно содержать одну запись с закрытым ключом");
        }
        String alias = keys.aliases().nextElement();
        if (!keys.entryInstanceOf(alias, KeyStore.PrivateKeyEntry.class)) {
            throw new KeyStoreException("В хранилище Relay отсутствует закрытый ключ");
        }
        checkCertificate((X509Certificate) keys.getCertificate(alias));

        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password);
        SSLContext context = SSLContext.getInstance(VERSION);
        context.init(managers.getKeyManagers(), null, null);
        return context;
    }

    /** Клиент и агент доверяют только заранее полученному сертификату Relay в формате PEM или DER. */
    public static SSLContext client(Path certificate) throws IOException, GeneralSecurityException {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        Collection<? extends Certificate> certificates;
        try (InputStream input = Files.newInputStream(certificate)) {
            certificates = factory.generateCertificates(input);
        }
        if (certificates.size() != 1) {
            throw new CertificateException("В файле должен быть один сертификат Relay");
        }
        X509Certificate relay = (X509Certificate) certificates.iterator().next();
        checkCertificate(relay);

        KeyStore trusted = KeyStore.getInstance("PKCS12");
        trusted.load(null, null);
        trusted.setCertificateEntry("relay", relay);
        TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trusted);
        SSLContext context = SSLContext.getInstance(VERSION);
        context.init(null, managers.getTrustManagers(), null);
        return context;
    }

    private static void checkCertificate(X509Certificate certificate) throws CertificateException {
        certificate.checkValidity();
        if (certificate.getBasicConstraints() >= 0) {
            throw new CertificateException("Для Relay нужен конечный серверный сертификат");
        }
    }

    /** Принимает TLS-подключения на указанном адресе Relay. */
    public static SSLServerSocket listen(SSLContext context, InetSocketAddress address) throws IOException {
        Objects.requireNonNull(address);
        SSLServerSocket server = (SSLServerSocket) context.getServerSocketFactory().createServerSocket();
        try {
            server.setEnabledProtocols(new String[]{VERSION});
            server.bind(address);
            return server;
        } catch (IOException | RuntimeException failure) {
            server.close();
            throw failure;
        }
    }

    /** Устанавливает TLS и сверяет имя или IP Relay до передачи прикладных данных. */
    public static SSLSocket connect(SSLContext context, String host, int port, int timeoutMillis) throws IOException {
        if (host.isBlank() || timeoutMillis <= 0) {
            throw new IllegalArgumentException("Для TLS нужны адрес Relay и положительный тайм-аут");
        }
        Socket transport = new Socket();
        try {
            transport.connect(new InetSocketAddress(host, port), timeoutMillis);
            SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(transport, host, port, true);
            socket.setSoTimeout(timeoutMillis);
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setProtocols(new String[]{VERSION});
            // У обычного SSLSocket проверка адреса выключена. HTTPS здесь задаёт только правила
            // сверки IP или имени с сертификатом. По сокету по-прежнему идут сообщения проекта.
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            socket.startHandshake();
            // Срок действия доверенного сертификата мог истечь после запуска приложения.
            X509Certificate relay = (X509Certificate) socket.getSession().getPeerCertificates()[0];
            relay.checkValidity();
            return socket;
        } catch (CertificateException failure) {
            transport.close();
            throw new IOException("Сертификат Relay вне срока действия", failure);
        } catch (IOException | RuntimeException failure) {
            transport.close();
            throw failure;
        }
    }
}
