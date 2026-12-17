package remote.integration;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import remote.RejectingCommandHandler;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Проверяет обмен через все три роли без внешних приложений или контейнеров. */
@Timeout(30)
class SessionTest {
    @Test
    void streamsSeparateOutputsBeforeCompletionAndDeliversInputBytes() throws Exception {
        byte[] first = utf8("  начало ");
        byte[] last = utf8(" конец  \r\n");
        byte[] diagnostic = utf8("\tошибка  \n");
        byte[] keys = utf8("\u001b[AF1\r");
        var stdout = new ObservedOutput();
        var stderr = new ObservedOutput();

        try (var session = new LoopbackSession((request, input, output) -> {
            assertEquals("stream-test  ", request.command());
            // Делим двухбайтовую букву «н» между кадрами, чтобы проверить передачу исходных байтов.
            output.stdout(Arrays.copyOfRange(first, 0, 3));
            output.stdout(Arrays.copyOfRange(first, 3, first.length));
            // Обработчик ждёт весь ввод до INPUT_END. Клиент должен получить первую порцию вывода раньше.
            assertArrayEquals(keys, input.readAllBytes());
            output.stderr(diagnostic);
            output.stdout(last);
            return 7;
        })) {
            session.client.request("stream-test  ");
            var completion = session.receive(stdout, stderr);
            stdout.await("начало ", 0);
            assertArrayEquals(first, stdout.bytes());
            assertArrayEquals(new byte[0], stderr.bytes());
            assertFalse(completion.isDone(), "Output must arrive while the handler is still waiting for input");

            // Ввод тоже делим между кадрами. Обработчик проверит, что получил его целиком и в прежнем порядке.
            session.client.input(Arrays.copyOfRange(keys, 0, 1));
            session.client.input(Arrays.copyOfRange(keys, 1, keys.length));
            session.client.endInput();

            assertEquals(7, completion.get(5, TimeUnit.SECONDS));
            assertArrayEquals(utf8("  начало  конец  \r\n"), stdout.bytes());
            assertArrayEquals(diagnostic, stderr.bytes());
        }
    }

    @Test
    void productionHandlerRejectsRequestsAndKeepsTheSessionUsable() throws Exception {
        try (var session = new LoopbackSession(new RejectingCommandHandler())) {
            // Второй запрос использует то же TCP-соединение и проверяет, что отказ завершает только запрос.
            for (String request : new String[]{"status", "echo test"}) {
                var stdout = new ObservedOutput();
                var stderr = new ObservedOutput();
                session.client.request(request);
                assertEquals(2, session.receive(stdout, stderr).get(5, TimeUnit.SECONDS));
                assertArrayEquals(new byte[0], stdout.bytes());
                assertArrayEquals(utf8("Произвольные команды запрещены"), stderr.bytes());
            }
        }
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
