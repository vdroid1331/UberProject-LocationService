package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import com.example.contracts.Route;

import java.util.Optional;

/** Finds the way by car. Another map service only needs another implementation. */
interface RouteProvider {

    /** Empty when there is no road between the two, or the service does not answer. */
    Optional<Route> find(GeoPoint from, GeoPoint to);
}
