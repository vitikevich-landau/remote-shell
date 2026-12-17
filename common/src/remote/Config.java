package remote;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Properties;
import java.util.Set;

/** Настройки одной роли. Относительные пути считаются от каталога её config.properties. */
public final class Config {
    private final Properties values = new Properties();
    private final Path directory;

    public Config(Path directory) throws IOException {
        this.directory = directory;
        try (Reader reader = Files.newBufferedReader(directory.resolve("config.properties"), StandardCharsets.UTF_8)) {
            values.load(reader);
        }
        if (values.containsKey("auth.secret") || values.containsKey("agent.port")) {
            throw new IOException("Старый формат config.properties. Создайте новый комплект через Relay --init");
        }
    }

    public Set<String> keys() {
        return values.stringPropertyNames();
    }

    public String get(String key) {
        String value = values.getProperty(key, "").strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Задайте параметр " + key + " в config.properties");
        }
        return value;
    }

    public Path file(String key) {
        return directory.resolve(get(key));
    }

    public int port() {
        int port = Integer.parseInt(get("relay.port"));
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Порт Relay должен быть в диапазоне от 1 до 65535");
        }
        return port;
    }

    /** И токен, и его SHA-256 занимают 32 байта. Секрет в сообщение об ошибке не попадает. */
    public byte[] credential(String key) {
        String hex = get(key);
        if (!hex.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("Ожидалось 64 шестнадцатеричных символа в " + key);
        }
        return HexFormat.of().parseHex(hex);
    }
}
