package remote;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

/**
 * Читает файл config.properties из рабочего каталога процесса.
 * Классы JDK умеют читать этот формат. Настройки можно менять без сборки JAR.
 * В начале каждой программы вызывают {@link #load()}, после чего читают нужные ключи.
 */
public final class Config {
    
    // Имя файла конфигурации (должен лежать в рабочей директории при запуске)
    private static final String CONFIG_FILE = "config.properties";
    
    // У каждого запущенного процесса своё хранилище настроек.
    private static final Properties props = new Properties();
    
    // Приватный конструктор — класс нельзя инстанцировать
    private Config() {}
    
    /**
     * Загружает конфигурацию из файла.
     * Вызывать ОДИН РАЗ в начале main() каждой программы.
     * 
     * @throws RuntimeException если файл не найден или не читается
     */
    public static void load() {
        load(true);
    }

    /** Загружает конфигурацию с возможностью отключить сообщение о загрузке. */
    public static void load(boolean reportLoaded) {
        // Относительный путь считается от каталога, из которого запущена Java.
        Path path = Paths.get(CONFIG_FILE);
        
        // Проверяем, существует ли файл
        if (!Files.exists(path)) {
            throw new RuntimeException(
                "Не найден файл конфигурации: " + CONFIG_FILE + "\n" +
                "Создайте его в рабочей директории (рядом с .class файлами)."
            );
        }
        
        try (InputStream in = new FileInputStream(path.toFile())) {
            props.load(in);
            if (reportLoaded) {
                // Клиент может отключить эту строку для чистого вывода команды в stdout.
                System.out.println("[Config] Загружен: " + path.toAbsolutePath());
            }
        } catch (IOException e) {
            throw new RuntimeException("Ошибка чтения конфига: " + e.getMessage(), e);
        }
    }
    
    /**
     * Получить строковое значение по ключу.
     * 
     * @param key ключ из .properties файла
     * @return значение
     * @throws RuntimeException если ключ не найден
     */
    public static String get(String key) {
        String value = props.getProperty(key);
        if (value == null) {
            throw new RuntimeException("В конфиге отсутствует ключ: " + key);
        }
        return value.trim();
    }
    
    /**
     * Получить целое число по ключу.
     */
    public static int getInt(String key) {
        return Integer.parseInt(get(key));
    }
    
    /**
     * Получить целое число, либо вернуть значение по умолчанию, если ключа нет.
     */
    public static int getInt(String key, int defaultValue) {
        String value = props.getProperty(key);
        if (value == null) return defaultValue;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            // Перегрузка со значением по умолчанию сообщает о неверном числе и продолжает работу.
            System.err.println("[Config] Некорректное число для ключа " + key + ", использую " + defaultValue);
            return defaultValue;
        }
    }
}
