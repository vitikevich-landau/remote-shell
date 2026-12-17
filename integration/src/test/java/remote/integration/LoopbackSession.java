package remote.integration;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import remote.AgentSession;
import remote.ClientSession;
import remote.CommandHandler;

/** Локальная пара сокетов для изучения потоков. После создания пары порт закрывается. */
final class LoopbackSession implements AutoCloseable {
    private final FutureTask<Void> handlerTask;
    final ClientSession client;

    LoopbackSession(CommandHandler handler) throws IOException {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (ServerSocket listener = new ServerSocket(0, 1, loopback)) {
            Socket peer = new Socket(loopback, listener.getLocalPort());
            try {
                client = new ClientSession(peer);
                Socket accepted = listener.accept();
                handlerTask = new FutureTask<>(() -> {
                    new AgentSession(handler).run(accepted);
                    return null;
                });
                Thread.startVirtualThread(handlerTask);
            } catch (IOException failure) {
                peer.close();
                throw failure;
            }
        }
    }

    Future<Integer> receive(OutputStream stdout, OutputStream stderr) {
        var result = new FutureTask<>(() -> client.receive(stdout, stderr));
        Thread.startVirtualThread(result);
        return result;
    }

    @Override
    public void close() throws Exception {
        client.close();
        handlerTask.get(5, TimeUnit.SECONDS);
    }
}
