package com.example.uberprojectlocationservice;

import com.example.contracts.DriverLocation;
import com.example.contracts.GeoPoint;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class LocationService {

    static final String KEY = "driver-locations";
    private static final Distance RADIUS = new Distance(5, Metrics.KILOMETERS);

    private final StringRedisTemplate redis;

    public LocationService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void save(DriverLocation location) {
        // Redis takes longitude first
        redis.opsForGeo().add(KEY, new Point(location.longitude(), location.latitude()), location.driverId().toString());
    }

    /** Drivers within 5 km, nearest first. */
    public List<DriverLocation> nearby(GeoPoint centre) {
        var results = redis.opsForGeo().search(KEY,
                GeoReference.fromCoordinate(centre.longitude(), centre.latitude()), RADIUS,
                GeoSearchCommandArgs.newGeoSearchArgs().includeCoordinates().sortAscending());
        return results.getContent().stream()
                .map(result -> new DriverLocation(Long.valueOf(result.getContent().getName()),
                        result.getContent().getPoint().getY(), result.getContent().getPoint().getX()))
                .toList();
    }
}
