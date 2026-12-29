package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Uses an OSRM server. The default is the public demo server, which is fine for development only:
 * it allows one request per second and gives no guarantees. Set {@code OSRM_URL} to your own, or to nothing to use no map.
 */
@Component
class OsrmRoutes implements RouteProvider {

    private static final Logger log = LoggerFactory.getLogger(OsrmRoutes.class);
    /** OSRM always moves a point to the nearest road, however far away that is. */
    private static final double MAX_METERS_TO_ROAD = 1000;
    private static final Duration PAUSE = Duration.ofSeconds(30);

    private final String url;
    private final RestClient http;
    private final AtomicInteger failures = new AtomicInteger();
    private volatile Instant pausedUntil = Instant.MIN;

    OsrmRoutes(@Value("${routes.osrm-url}") String url) {
        this.url = url;
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        requests.setReadTimeout(Duration.ofSeconds(3));
        requests.enableCompression(false); // the demo server compresses in a way that Java cannot read
        this.http = RestClient.builder().requestFactory(requests).defaultHeader("User-Agent", "ride-hailing-demo").build();
    }

    private record Answer(String code, List<Leg> routes, List<Waypoint> waypoints) {
    }

    private record Leg(double distance, double duration, Line geometry) {
    }

    /** Longitude first. */
    private record Line(List<List<Double>> coordinates) {
    }

    private record Waypoint(double distance) {
    }

    /** Seconds from each source to each destination. */
    private record Table(String code, List<List<Double>> durations) {
    }

    @Override
    public Optional<RoutePath> find(List<GeoPoint> points) {
        return ask("/route/v1/driving/" + text(points) + "?overview=simplified&geometries=geojson", Answer.class)
                .filter(answer -> "Ok".equals(answer.code()) && answer.waypoints().stream().noneMatch(point -> point.distance() > MAX_METERS_TO_ROAD))
                .map(answer -> answer.routes().getFirst())
                .map(route -> new RoutePath(Math.round(route.distance()), Math.round(route.duration()), false,
                        route.geometry().coordinates().stream().map(point -> new GeoPoint(point.get(1), point.get(0))).toList()));
    }

    @Override
    public Optional<List<Long>> seconds(List<GeoPoint> from, GeoPoint to) {
        String sources = IntStream.range(0, from.size()).mapToObj(String::valueOf).collect(Collectors.joining(";"));
        return ask("/table/v1/driving/" + text(Stream.concat(from.stream(), Stream.of(to)).toList()) + "?annotations=duration&sources=" + sources + "&destinations=" + from.size(), Table.class)
                .filter(table -> "Ok".equals(table.code()) && table.durations().size() == from.size() && table.durations().stream().allMatch(row -> row.getFirst() != null))
                .map(table -> table.durations().stream().map(row -> Math.round(row.getFirst())).toList());
    }

    private <T> Optional<T> ask(String path, Class<T> type) {
        if (url.isBlank() || Instant.now().isBefore(pausedUntil)) {
            return Optional.empty();
        }
        try {
            T answer = http.get().uri(URI.create(url + path)).retrieve().body(type);
            failures.set(0);
            return Optional.ofNullable(answer);
        } catch (HttpClientErrorException.BadRequest ex) {
            return Optional.empty(); // no route
        } catch (RestClientException ex) {
            log.warn("No answer from the route server, so this route is estimated: {}", NestedExceptionUtils.getMostSpecificCause(ex).toString());
            if (failures.incrementAndGet() >= 2) { // one slow connection is not an outage
                pausedUntil = Instant.now().plus(PAUSE); // so that rides do not wait for a server that is down
                failures.set(0);
            }
            return Optional.empty();
        }
    }

    /** Longitude first. */
    private static String text(List<GeoPoint> points) {
        return points.stream().map(point -> text(point.longitude()) + "," + text(point.latitude())).collect(Collectors.joining(";"));
    }

    private static String text(double degrees) {
        return String.format(Locale.ROOT, "%.6f", degrees);
    }
}
