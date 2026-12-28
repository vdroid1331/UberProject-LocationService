package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhotonPlacesTest {

    /** Shortened from a real answer. The last one has no name and no street. */
    private static final String ANSWER = """
            {"type":"FeatureCollection","features":[
            {"type":"Feature","properties":{"osm_type":"N","osm_id":561299050,"type":"district","name":"Connaught Place","city":"New Delhi","county":"New Delhi",
            "state":"Delhi","country":"India","postcode":"110001","countrycode":"IN"},"geometry":{"type":"Point","coordinates":[77.2193804,28.6317695]}},
            {"type":"Feature","properties":{"osm_id":1,"housenumber":"12","street":"Hanuman Lane","city":"New Delhi","extent":[77.2,28.6,77.3,28.5],
            "extra":{"admin_level":"8"}},"geometry":{"type":"Point","coordinates":[77.2141861,28.6298553]}},
            {"type":"Feature","properties":{"osm_id":2,"country":"India"},"geometry":{"type":"Point","coordinates":[77.2,28.6]}}]}""";

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private PhotonPlaces places;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestURI().toString());
            byte[] body = ANSWER.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        places = new PhotonPlaces("http://localhost:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void readsPlacesAndEscapesTheText() {
        assertThat(places.search("a&lat=0 b", new GeoPoint(28.6, 77.2))).containsExactly(
                new Place("Connaught Place", "New Delhi, Delhi", new GeoPoint(28.6317695, 77.2193804)),
                new Place("12 Hanuman Lane", "New Delhi", new GeoPoint(28.6298553, 77.2141861)));
        assertThat(requests.getFirst()).startsWith("/api/?q=a%26lat%3D0%20b&").endsWith("&lat=28.6&lon=77.2");
    }

    @Test
    void saysSoWhenItDoesNotAnswer() {
        server.stop(0);
        assertThatThrownBy(() -> places.search("delhi", null)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("503");
    }
}
