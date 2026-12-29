package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import com.example.contracts.Route;
import com.example.contracts.RouteRequest;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Always has an answer: without a map it estimates from the straight line. */
@Service
class Routes {

    private static final double EARTH_RADIUS_METERS = 6_371_000;
    /** Roads are longer than the straight line. */
    private static final double DETOUR = 1.3;
    private static final double METERS_PER_SECOND = 25 / 3.6;

    private final RouteProvider provider;

    Routes(RouteProvider provider) {
        this.provider = provider;
    }

    Route find(List<GeoPoint> points) {
        return path(points).withoutLine();
    }

    /** @param points the start, the stops and the destination */
    RoutePath path(List<GeoPoint> points) {
        return provider.find(points).orElseGet(() -> {
            List<Route> parts = IntStream.range(1, points.size()).mapToObj(i -> estimate(points.get(i - 1), points.get(i))).toList();
            return new RoutePath(parts.stream().mapToLong(Route::meters).sum(), parts.stream().mapToLong(Route::seconds).sum(), true, points);
        });
    }

    static List<GeoPoint> points(RouteRequest request) {
        return Stream.of(List.of(request.from()), request.via(), List.of(request.to())).flatMap(List::stream).toList();
    }

    List<Long> seconds(List<GeoPoint> from, GeoPoint to) {
        return from.isEmpty() ? List.of() : provider.seconds(from, to).orElseGet(() -> from.stream().map(point -> estimate(point, to).seconds()).toList());
    }

    /** In metres, as the crow flies. */
    static double straight(GeoPoint from, GeoPoint to) {
        double latitude = Math.toRadians(to.latitude() - from.latitude());
        double longitude = Math.toRadians(to.longitude() - from.longitude());
        double a = Math.pow(Math.sin(latitude / 2), 2)
                + Math.cos(Math.toRadians(from.latitude())) * Math.cos(Math.toRadians(to.latitude())) * Math.pow(Math.sin(longitude / 2), 2);
        return 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(a));
    }

    static Route estimate(GeoPoint from, GeoPoint to) {
        double meters = straight(from, to) * DETOUR;
        return new Route(Math.round(meters), Math.round(meters / METERS_PER_SECOND), true);
    }
}
