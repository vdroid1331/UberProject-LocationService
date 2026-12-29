package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;

import java.util.List;
import java.util.Optional;

/** Finds the way by car. Another map service only needs another implementation. */
interface RouteProvider {

    /** Empty when there is no road between them, or the service does not answer. */
    Optional<RoutePath> find(List<GeoPoint> points);

    /** Seconds from each place to the same destination, in the same order. Empty as above. */
    Optional<List<Long>> seconds(List<GeoPoint> from, GeoPoint to);
}
