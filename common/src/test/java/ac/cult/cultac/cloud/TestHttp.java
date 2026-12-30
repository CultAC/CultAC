package ac.cult.cultac.cloud;

import java.net.http.HttpClient;

/** The one HTTP client of the cloud tests: a client keeps its threads and sockets until it is garbage collected. */
public final class TestHttp {
    public static final HttpClient CLIENT = HttpClient.newHttpClient();

    private TestHttp() {}
}
