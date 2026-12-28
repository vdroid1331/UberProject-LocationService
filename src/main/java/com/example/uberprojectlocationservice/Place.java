package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;

/** @param address the parts after the name, for example street and city. Can be empty */
record Place(String name, String address, GeoPoint location) {
}
