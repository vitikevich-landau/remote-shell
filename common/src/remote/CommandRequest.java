package remote;

/**
 * Текст, полученный в событии REQUEST. Факт чтения кадра не даёт разрешения
 * выполнить строку. Рабочий обработчик агента отклоняет все такие запросы.
 */
public record CommandRequest(String command) {}
