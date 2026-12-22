package ac.cult.cultac.cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ac.cult.cultac.cloud.labels.LabelClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class CloudHttpTest {
    @Test
    void anAnswerThatStopsAfterItsHeadersTimesOut() throws Exception {
        CountDownLatch over = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(threads);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 100);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            try {
                over.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            String base = "http://" + server.getAddress().getHostString() + ":"
                    + server.getAddress().getPort();
            var reply = CloudHttp.send(
                    HttpClient.newHttpClient(),
                    Runnable::run,
                    CloudHttp.request(base, "/", "key").GET(),
                    4096,
                    Duration.ofMillis(500));
            ExecutionException error = assertThrows(ExecutionException.class, () -> reply.get(20, TimeUnit.SECONDS));
            assertEquals("timed out", LabelClient.unanswered(error));
        } finally {
            over.countDown();
            server.stop(0);
            threads.shutdownNow();
        }
    }
}
