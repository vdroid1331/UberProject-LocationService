package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import com.example.contracts.Route;

import java.util.List;

/** A route with the line to draw on a map. {@code estimated} means that no map was used and the line is straight. */
record RoutePath(long meters, long seconds, boolean estimated, List<GeoPoint> points) {

    Route withoutLine() {
        return new Route(meters, seconds, estimated);
    }
}
