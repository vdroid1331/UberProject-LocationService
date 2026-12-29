package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class OsrmRoutesTest {

    private static final GeoPoint A = new GeoPoint(28.6139, 77.2090);
    private static final GeoPoint B = new GeoPoint(28.5355, 77.3910);

    private final AtomicReference<String> answer = new AtomicReference<>();
    private final AtomicReference<String> compression = new AtomicReference<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private OsrmRoutes routes;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestURI().toString());
            compression.set(exchange.getRequestHeaders().getFirst("Accept-Encoding"));
            byte[] body = answer.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=UTF-8");
            exchange.sendResponseHeaders(body.length == 0 ? 500 : 200, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        routes = new OsrmRoutes("http://localhost:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** A real answer of the public server, with everything this service does not use. */
    private static String osrm(double metersToRoad) {
        return """
                {"code":"Ok","routes":[{"legs":[{"steps":[],"weight":5158.9,"summary":"","duration":1884.3,"distance":27761}],"geometry":{"coordinates":[[77.208773,28.613927],[77.391042,28.535519]],"type":"LineString"},"weight_name":"routability",
                "weight":5158.9,"duration":1884.3,"distance":27761}],"waypoints":[{"hint":"lkuTgOmpEYgAAAAA","location":[77.208773,28.613927],"name":"Kartavya Path",
                "distance":22.3987787},{"hint":"oBswkf___38","location":[77.391042,28.535519],"name":"Dadri Road","distance":%s}]}""".formatted(metersToRoad);
    }

    @Test
    void readsTheRouteAndSendsLongitudeFirst() {
        answer.set(osrm(5));
        assertThat(routes.find(List.of(A, B))).contains(new RoutePath(27761, 1884, false, List.of(new GeoPoint(28.613927, 77.208773), new GeoPoint(28.535519, 77.391042))));
        assertThat(requests).containsExactly("/route/v1/driving/77.209000,28.613900;77.391000,28.535500?overview=simplified&geometries=geojson");
    }

    @Test
    void doesNotAskForCompression() {
        answer.set(osrm(5));
        routes.find(List.of(A, B));
        assertThat(requests).hasSize(1);
        assertThat(compression.get()).isNull();
    }

    @Test
    void aPointFarFromAnyRoadHasNoRoute() {
        answer.set(osrm(2_511_981));
        assertThat(routes.find(List.of(A, B))).isEmpty();
    }

    @Test
    void afterTwoFailuresInARowItDoesNotAskForAWhile() {
        answer.set("");
        routes.find(List.of(A, B));
        answer.set(osrm(5));
        assertThat(routes.find(List.of(A, B))).isPresent(); // one failure is not enough
        answer.set("");
        for (int i = 0; i < 4; i++) {
            assertThat(routes.find(List.of(A, B))).isEmpty();
        }
        assertThat(requests).hasSize(4);
    }

    @Test
    void asksForSeveralArrivalsAtOnce() {
        answer.set("{\"code\":\"Ok\",\"durations\":[[120.4],[300.6]],\"sources\":[],\"destinations\":[]}");
        assertThat(routes.seconds(List.of(A, B), A)).contains(List.of(120L, 301L));
        assertThat(requests).containsExactly("/table/v1/driving/77.209000,28.613900;77.391000,28.535500;77.209000,28.613900?annotations=duration&sources=0;1&destinations=2");
        answer.set("{\"code\":\"Ok\",\"durations\":[[120.4],[null]]}");
        assertThat(routes.seconds(List.of(A, B), A)).isEmpty();
    }
}
