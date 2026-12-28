package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import com.example.contracts.Route;
import org.springframework.stereotype.Service;

import java.util.List;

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

    Route find(GeoPoint from, GeoPoint to) {
        return path(from, to).withoutLine();
    }

    RoutePath path(GeoPoint from, GeoPoint to) {
        return provider.find(from, to).orElseGet(() -> {
            Route route = estimate(from, to);
            return new RoutePath(route.meters(), route.seconds(), true, List.of(from, to));
        });
    }

    static Route estimate(GeoPoint from, GeoPoint to) {
        double latitude = Math.toRadians(to.latitude() - from.latitude());
        double longitude = Math.toRadians(to.longitude() - from.longitude());
        double a = Math.pow(Math.sin(latitude / 2), 2)
                + Math.cos(Math.toRadians(from.latitude())) * Math.cos(Math.toRadians(to.latitude())) * Math.pow(Math.sin(longitude / 2), 2);
        double meters = 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(a)) * DETOUR;
        return new Route(Math.round(meters), Math.round(meters / METERS_PER_SECOND), true);
    }
}
