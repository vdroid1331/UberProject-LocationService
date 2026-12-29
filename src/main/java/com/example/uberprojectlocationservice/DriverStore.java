package com.example.uberprojectlocationservice;

import com.example.contracts.CarType;
import com.example.contracts.GeoPoint;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * What this service knows about drivers, in Redis.
 * <ul>
 * <li>{@code drivers:available:<car type>}: GEO sets with exactly the drivers who can get an offer. Searches use only these.</li>
 * <li>{@code drivers:positions}, {@code drivers:seen}, {@code drivers:online}, {@code drivers:car} (approved drivers), {@code drivers:ride}</li>
 * </ul>
 * Each change is one script that also updates the available sets, so they always match the rest,
 * even when several events about a driver arrive at once.
 */
@Component
class DriverStore {

    /** The ride a driver is on. {@code target} is where they are driving to now. */
    record Ride(Long bookingId, Long riderId, GeoPoint target) {

        static Ride parse(String value) {
            String[] parts = value.split(":");
            return new Ride(Long.valueOf(parts[0]), Long.valueOf(parts[1]),
                    parts.length < 4 ? null : new GeoPoint(Double.valueOf(parts[2]), Double.valueOf(parts[3])));
        }

        @Override
        public String toString() {
            return bookingId + ":" + riderId + (target == null ? "" : ":" + target.latitude() + ":" + target.longitude());
        }
    }

    private static final String AVAILABLE = "drivers:available:";
    private static final String TYPES = Arrays.stream(CarType.values()).map(type -> "'" + type + "'").collect(Collectors.joining(","));
    private static final String PLACE = """
            local id = ARGV[1]
            local function place(id)
              for _, type in ipairs({%s}) do redis.call('ZREM', 'drivers:available:' .. type, id) end
              local car = redis.call('HGET', 'drivers:car', id)
              if car and redis.call('SISMEMBER', 'drivers:online', id) == 1 and redis.call('HEXISTS', 'drivers:ride', id) == 0 then
                local at = redis.call('GEOPOS', 'drivers:positions', id)[1]
                if at then redis.call('GEOADD', 'drivers:available:' .. car, at[1], at[2], id) end
              end
            end
            local function leave(id)
              redis.call('SREM', 'drivers:online', id)
              redis.call('ZREM', 'drivers:positions', id)
              redis.call('ZREM', 'drivers:seen', id)
              place(id)
            end
            """.formatted(TYPES);

    private static final RedisScript<String> MOVE = script("""
            if ARGV[5] == 'online' then redis.call('SADD', 'drivers:online', id) end
            local ride = redis.call('HGET', 'drivers:ride', id)
            if not ride and redis.call('SISMEMBER', 'drivers:online', id) == 0 then return 'OFFLINE' end
            redis.call('GEOADD', 'drivers:positions', ARGV[3], ARGV[4], id)
            redis.call('ZADD', 'drivers:seen', 'GT', ARGV[2], id)
            place(id)
            return ride or 'FREE'""");
    private static final RedisScript<String> LEAVE = script("leave(id) return 'OK'");
    private static final RedisScript<String> SET_CAR = script("""
            if ARGV[2] == '' then
              redis.call('HDEL', 'drivers:car', id)
              redis.call('SREM', 'drivers:online', id)
            else redis.call('HSET', 'drivers:car', id, ARGV[2]) end
            place(id)
            return 'OK'""");
    private static final RedisScript<String> START_RIDE = script("redis.call('HSET', 'drivers:ride', id, ARGV[2]) place(id) return 'OK'");
    private static final RedisScript<String> END_RIDE = script("""
            local ride = redis.call('HGET', 'drivers:ride', id)
            if ride and string.match(ride, '^%d+') == ARGV[2] then redis.call('HDEL', 'drivers:ride', id) end
            place(id)
            return 'OK'""");
    private static final RedisScript<String> REMOVE_SILENT = script("""
            for _, silent in ipairs(redis.call('ZRANGEBYSCORE', 'drivers:seen', '-inf', id)) do leave(silent) end
            return 'OK'""");

    private static RedisScript<String> script(String body) {
        return RedisScript.of(PLACE + body, String.class);
    }

    private final StringRedisTemplate redis;

    DriverStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    boolean isApproved(Long driverId) {
        return redis.opsForHash().hasKey("drivers:car", driverId.toString());
    }

    boolean isOnline(Long driverId) {
        return Boolean.TRUE.equals(redis.opsForSet().isMember("drivers:online", driverId.toString()));
    }

    void setCar(Long driverId, CarType approvedCar) {
        run(SET_CAR, driverId, approvedCar == null ? "" : approvedCar.name());
    }

    void goOnline(Long driverId, GeoPoint position) {
        move(driverId, position, Instant.now(), "online");
    }

    /** Returns false if the driver is offline, so the position was not saved. */
    boolean move(Long driverId, GeoPoint position, Instant at) {
        return !"OFFLINE".equals(move(driverId, position, at, ""));
    }

    Optional<Ride> rideOf(Long driverId) {
        return Optional.ofNullable((String) redis.opsForHash().get("drivers:ride", driverId.toString())).map(Ride::parse);
    }

    private String move(Long driverId, GeoPoint position, Instant at, String online) {
        // Redis takes longitude first
        return run(MOVE, driverId, String.valueOf(at.toEpochMilli()), position.longitude().toString(), position.latitude().toString(), online);
    }

    void goOffline(Long driverId) {
        run(LEAVE, driverId);
    }

    Optional<Instant> arrival(Long driverId) {
        return Optional.ofNullable(redis.opsForValue().get("drivers:arrival:" + driverId)).map(value -> Instant.ofEpochSecond(Long.parseLong(value)));
    }

    void saveArrival(Long driverId, Instant at, Duration validFor) {
        redis.opsForValue().set("drivers:arrival:" + driverId, String.valueOf(at.getEpochSecond()), validFor);
    }

    /** Also after each step of the ride, because then the driver goes somewhere else. */
    void startRide(Long driverId, Ride ride) {
        redis.delete("drivers:arrival:" + driverId);
        run(START_RIDE, driverId, ride.toString());
    }

    /** Does nothing if the driver is already on another ride. */
    void endRide(Long driverId, Long bookingId) {
        run(END_RIDE, driverId, bookingId.toString());
    }

    /** For the live map. {@code ride} is empty while the driver is free. */
    record LiveDriver(Long driverId, GeoPoint position, CarType carType, Long bookingId) {
    }

    /** Everyone who sends positions, at most 2000. */
    List<LiveDriver> live() {
        List<String> ids = List.copyOf(redis.opsForZSet().range("drivers:positions", 0, 1999));
        if (ids.isEmpty()) {
            return List.of();
        }
        List<Point> positions = redis.opsForGeo().position("drivers:positions", ids.toArray(String[]::new));
        List<Object> cars = redis.opsForHash().multiGet("drivers:car", List.copyOf(ids));
        List<Object> rides = redis.opsForHash().multiGet("drivers:ride", List.copyOf(ids));
        return IntStream.range(0, ids.size()).filter(i -> positions.get(i) != null) // gone offline in between
                .mapToObj(i -> new LiveDriver(Long.valueOf(ids.get(i)), new GeoPoint(positions.get(i).getY(), positions.get(i).getX()),
                        cars.get(i) == null ? null : CarType.valueOf(cars.get(i).toString()),
                        rides.get(i) == null ? null : Ride.parse(rides.get(i).toString()).bookingId())).toList();
    }

    long onlineCount() {
        return redis.opsForSet().size("drivers:online");
    }

    void removeSilentSince(Instant time) {
        run(REMOVE_SILENT, time.toEpochMilli());
    }

    /** Available drivers, nearest first. */
    List<Long> findAvailable(GeoPoint centre, double radiusKm, CarType carType, List<Long> excluded, int max) {
        record Found(Long driverId, double distance) {
        }
        return (carType == null ? Arrays.stream(CarType.values()) : Stream.of(carType))
                .flatMap(type -> redis.opsForGeo().search(AVAILABLE + type, GeoReference.fromCoordinate(centre.longitude(), centre.latitude()),
                                new Distance(radiusKm, Metrics.KILOMETERS),
                                GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().sortAscending().limit(max + excluded.size())).getContent().stream())
                .map(result -> new Found(Long.valueOf(result.getContent().getName()), result.getDistance().getValue()))
                .filter(found -> !excluded.contains(found.driverId()))
                .sorted(Comparator.comparingDouble(Found::distance)).limit(max).map(Found::driverId).toList();
    }

    private String run(RedisScript<String> script, Long first, String... others) {
        return redis.execute(script, List.of(), Stream.concat(Stream.of(first.toString()), Stream.of(others)).toArray());
    }
}
