package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Compares how many riders want a car with how many cars are free, per cell of a grid of about two kilometres.
 * The cells around count too, so the price does not jump at a border. Only real ride requests count: looking at prices again and again
 * does not make them higher.
 */
@Component
class Demand {

    static final double CELL = 0.02;
    private static final Duration WINDOW = Duration.ofMinutes(5);
    /** Everyone in a cell sees the same price for this long. */
    private static final Duration KEEP = Duration.ofSeconds(20);
    private static final double SUPPLY_KM = 3.5;
    /** Fewer requests say nothing. */
    private static final int ENOUGH = 3;
    private static final int MOST = 200;

    /** @param percent of the normal price */
    record Cell(double latitude, double longitude, double size, long requests, long freeCars, int percent) {
    }

    private final StringRedisTemplate redis;
    private final DriverStore drivers;

    Demand(StringRedisTemplate redis, DriverStore drivers) {
        this.redis = redis;
        this.drivers = drivers;
    }

    private static long index(double degrees) {
        return (long) Math.floor(degrees / CELL + 1e-9);
    }

    void requested(Long bookingId, GeoPoint pickup) {
        String cell = index(pickup.latitude()) + ":" + index(pickup.longitude());
        long now = Instant.now().toEpochMilli();
        redis.opsForZSet().add("demand:" + cell, bookingId.toString(), now);
        redis.expire("demand:" + cell, WINDOW);
        redis.opsForZSet().add("demand", cell, now);
    }

    int percent(GeoPoint point) {
        long row = index(point.latitude());
        long column = index(point.longitude());
        String key = "surge:" + row + ":" + column;
        String known = redis.opsForValue().get(key);
        if (known != null) {
            return Integer.parseInt(known);
        }
        int percent = cell(row, column).percent();
        redis.opsForValue().set(key, String.valueOf(percent), KEEP);
        return percent;
    }

    private Cell cell(long row, long column) {
        long since = Instant.now().minus(WINDOW).toEpochMilli();
        long requests = 0;
        for (long r = row - 1; r <= row + 1; r++) {
            for (long c = column - 1; c <= column + 1; c++) {
                requests += redis.opsForZSet().count("demand:" + r + ":" + c, since, Double.MAX_VALUE);
            }
        }
        long free = requests < ENOUGH ? 0 : drivers.countAvailable(new GeoPoint((row + 0.5) * CELL, (column + 0.5) * CELL), SUPPLY_KM);
        return new Cell(row * CELL, column * CELL, CELL, requests, free, percent(requests, free));
    }

    /** As many requests as cars is normal. From there it is 40 % more for each request per car, in steps of ten. */
    static int percent(long requests, long freeCars) {
        double perCar = (double) requests / Math.max(1, freeCars);
        return requests < ENOUGH || perCar <= 1 ? 100 : (int) Math.min(MOST, 100 + Math.round((perCar - 1) * 4) * 10);
    }

    /** Where rides were requested lately. */
    List<Cell> cells() {
        redis.opsForZSet().removeRangeByScore("demand", 0, Instant.now().minus(WINDOW).toEpochMilli());
        return redis.opsForZSet().reverseRange("demand", 0, 199).stream().map(cell -> cell.split(":")).map(c -> cell(Long.parseLong(c[0]), Long.parseLong(c[1]))).toList();
    }
}
