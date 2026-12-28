package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;

import java.util.List;

/** Turns text into places and a position into an address. Another map service only needs another implementation. */
interface PlaceProvider {

    /** Places near {@code near} come first, if it is given. */
    List<Place> search(String text, GeoPoint near);

    /** Empty when nothing is known about this position. */
    List<Place> at(GeoPoint point);
}
