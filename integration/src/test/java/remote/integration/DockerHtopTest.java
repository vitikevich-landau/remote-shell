package remote.integration;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import remote.CommandOutput;
import remote.CommandRequest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Проверка с настоящим htop через тестовый обработчик в отдельном контейнере. */
@EnabledIfSystemProperty(named = "remoteShell.docker", matches = "true")
class DockerHtopTest {
    private static final String IMAGE = "remote-shell-htop-test:local";

    @Test
    @Timeout(180)
    void realHtopUpdatesItsScreenAndReactsToKeysThroughTheRelay() throws Exception {
        buildImage();
        var htop = new HtopContainer();
        try (var session = new LoopbackSession(htop::handle); htop) {
            var screen = new ObservedOutput();
            var stderr = new ObservedOutput();
            session.client.request("htop");
            var completion = session.receive(screen, stderr);

            // Успех требует увидеть первый экран до завершения запроса, пока программа ещё ждёт клавиши.
            int processList = screen.await("Tasks:", 0);
            assertFalse(completion.isDone(), "The first screen must arrive while htop is running");

            // Отправляем байты F1 для xterm. Текст справки подтверждает, что клавишу получил именно htop.
            session.client.input("\u001bOP".getBytes(StandardCharsets.US_ASCII));
            int helpScreen = screen.await("CPU usage bar:", processList);
            assertFalse(completion.isDone(), "Opening help must leave htop running");

            // Esc возвращает список задач, а q завершает приложение. Enter между клавишами не отправляется.
            session.client.input(new byte[]{27});
            screen.await("Tasks:", helpScreen);
            session.client.input(new byte[]{'q'});

            assertEquals(0, completion.get(12, TimeUnit.SECONDS));
            assertArrayEquals(new byte[0], stderr.bytes());
        }
    }

    private static void buildImage() throws IOException, InterruptedException {
        Path context = Path.of(System.getProperty("basedir", "."), "htop").toAbsolutePath();
        Process build = new ProcessBuilder("docker", "build", "--tag", IMAGE, context.toString())
                .inheritIO()
                .start();
        try {
            assertTrue(build.waitFor(120, TimeUnit.SECONDS), "Docker image build timed out");
            assertEquals(0, build.exitValue(), "Docker image build failed");
        } finally {
            if (build.isAlive()) {
                build.destroyForcibly();
            }
        }
    }

    /** Тестовый обработчик запускает только программу, указанную в Docker-образе. */
    private static final class HtopContainer implements AutoCloseable {
        private final String name = "remote-shell-htop-test-" + UUID.randomUUID();
        private Process process;

        int handle(CommandRequest request, InputStream input, CommandOutput output)
                throws IOException, InterruptedException {
            if (!"htop".equals(request.command())) {
                throw new IllegalArgumentException("Only the fixed htop fixture is available");
            }
            Process terminal = start();
            // Ввод и два потока вывода считываются одновременно. htop может обновлять экран, пока ждёт клавишу.
            Thread keys = Thread.startVirtualThread(() -> copyKeys(input, terminal.getOutputStream()));
            FutureTask<Void> diagnostics = new FutureTask<>(() -> {
                pump(terminal.getErrorStream(), output::stderr);
                return null;
            });
            Thread.startVirtualThread(diagnostics);
            try {
                pump(terminal.getInputStream(), output::stdout);
                if (!terminal.waitFor(8, TimeUnit.SECONDS)) {
                    throw new IOException("Docker terminal did not stop");
                }
                try {
                    diagnostics.get(5, TimeUnit.SECONDS);
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
                    throw new IOException("Could not read Docker diagnostics", e);
                }
                return terminal.exitValue();
            } finally {
                keys.interrupt();
                diagnostics.cancel(true);
            }
        }

        private synchronized Process start() throws IOException {
            // Запрос не подставляется в аргументы запуска Docker. Контейнер получает только клавиши в stdin.
            process = new ProcessBuilder("docker", "run", "--rm", "--pull", "never",
                    "--name", name, "--network", "none", "--read-only",
                    "--tmpfs", "/tmp:rw,noexec,nosuid,nodev,size=16m",
                    "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                    "--pids-limit", "32", "-i", IMAGE).start();
            return process;
        }

        private static void copyKeys(InputStream input, OutputStream terminal) {
            try (terminal) {
                byte[] keyBytes = new byte[128];
                for (int count; (count = input.read(keyBytes)) >= 0; ) {
                    terminal.write(keyBytes, 0, count);
                    terminal.flush();
                }
            } catch (IOException ignored) {
                // При завершении терминала или запроса канал ввода закрывается.
            }
        }

        private static void pump(InputStream stream, OutputChunk channel) throws IOException {
            try (stream) {
                byte[] bytes = new byte[4096];
                for (int count; (count = stream.read(bytes)) >= 0; ) {
                    channel.accept(Arrays.copyOf(bytes, count));
                }
            }
        }

        @Override
        public synchronized void close() throws IOException, InterruptedException {
            if (process != null && process.isAlive()) {
                // При штатном выходе контейнер удалит --rm. При сбое удаляем только контейнер этого теста.
                try {
                    Process remove = new ProcessBuilder("docker", "rm", "-f", name)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
                    if (!remove.waitFor(8, TimeUnit.SECONDS)) {
                        remove.destroyForcibly();
                    }
                } finally {
                    process.destroyForcibly();
                    process.waitFor(8, TimeUnit.SECONDS);
                }
            }
        }
    }

    @FunctionalInterface
    private interface OutputChunk {
        void accept(byte[] bytes) throws IOException;
    }
}
