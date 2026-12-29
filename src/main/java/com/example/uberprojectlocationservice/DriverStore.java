package com.example.uberprojectlocationservice;

import com.example.contracts.CarType;
import com.example.contracts.DriverTripChanged;
import com.example.contracts.GeoPoint;
import com.example.contracts.ServiceType;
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
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * What this service knows about drivers, in Redis.
 * <ul>
 * <li>{@code drivers:available:<car type>}: GEO sets with exactly the drivers who can get an offer. Searches use only these.</li>
 * <li>{@code drivers:positions}, {@code drivers:seen}, {@code drivers:online}, {@code drivers:car} (approved drivers), {@code drivers:ride},
 * {@code drivers:services} (what they want to drive)</li>
 * <li>{@code queue:<zone>}: free drivers at an airport, by the time they came. {@code drivers:queue} says who is in which</li>
 * <li>{@code ride:meters:<booking>}: how far the car drove</li>
 * </ul>
 * Each change is one script that also updates the available sets, so they always match the rest,
 * even when several events about a driver arrive at once.
 */
@Component
class DriverStore {

    /**
     * What a driver does. {@code target} is where they are driving to now.
     *
     * @param metered the distance is counted, for the price of a rental
     */
    record Trip(List<DriverTripChanged.Passenger> passengers, GeoPoint target, boolean metered) {

        /** For example {@code 5:7:1,6:8:0|28.6:77.2|m}. The script that saves a position reads the first ID and the last letter. */
        static Trip parse(String value) {
            String[] parts = value.split("\\|", -1);
            String[] target = parts[1].split(":");
            return new Trip(Arrays.stream(parts[0].split(",")).map(ride -> ride.split(":"))
                    .map(ride -> new DriverTripChanged.Passenger(Long.valueOf(ride[0]), Long.valueOf(ride[1]), "1".equals(ride[2]))).toList(),
                    target.length < 2 ? null : new GeoPoint(Double.valueOf(target[0]), Double.valueOf(target[1])), "m".equals(parts[2]));
        }

        @Override
        public String toString() {
            return passengers.stream().map(p -> p.bookingId() + ":" + p.riderId() + ":" + (p.next() ? 1 : 0)).collect(Collectors.joining(","))
                    + "|" + (target == null ? "" : target.latitude() + ":" + target.longitude()) + "|" + (metered ? "m" : "");
        }
    }

    private static final String AVAILABLE = "drivers:available:";
    private static final String TYPES = Arrays.stream(CarType.values()).map(type -> "'" + type + "'").collect(Collectors.joining(","));
    private static final String PLACE = """
            local id = ARGV[1]
            local function unqueue(id)
              local zone = redis.call('HGET', 'drivers:queue', id)
              if zone then
                redis.call('ZREM', 'queue:' .. zone, id)
                redis.call('HDEL', 'drivers:queue', id)
              end
            end
            local function place(id)
              for _, type in ipairs({%s}) do redis.call('ZREM', 'drivers:available:' .. type, id) end
              local car = redis.call('HGET', 'drivers:car', id)
              if car and redis.call('SISMEMBER', 'drivers:online', id) == 1 and redis.call('HEXISTS', 'drivers:ride', id) == 0 then
                local at = redis.call('GEOPOS', 'drivers:positions', id)[1]
                if at then redis.call('GEOADD', 'drivers:available:' .. car, at[1], at[2], id) end
              else unqueue(id) end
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
            if ride and string.sub(ride, -1) == 'm' then
              local old = redis.call('GEOPOS', 'drivers:positions', id)[1]
              if old then
                redis.call('GEOADD', 'drivers:step', old[1], old[2], 'from', ARGV[3], ARGV[4], 'to')
                local meters = tonumber(redis.call('GEODIST', 'drivers:step', 'from', 'to', 'm'))
                local key = 'ride:meters:' .. string.match(ride, '^%d+')
                if meters > 3 then redis.call('INCRBYFLOAT', key, meters) end
                redis.call('EXPIRE', key, 172800)
              end
            end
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
    private static final RedisScript<String> SET_TRIP = script("""
            if ARGV[2] == '' then redis.call('HDEL', 'drivers:ride', id) else redis.call('HSET', 'drivers:ride', id, ARGV[2]) end
            place(id)
            return 'OK'""");
    /** Whoever leaves an airport loses the place in its queue. */
    private static final RedisScript<String> QUEUE = script("""
            local zone = redis.call('HGET', 'drivers:queue', id)
            if zone and zone ~= ARGV[2] then unqueue(id) end
            local car = redis.call('HGET', 'drivers:car', id)
            if ARGV[2] ~= '' and zone ~= ARGV[2] and car and redis.call('ZSCORE', 'drivers:available:' .. car, id) then
              redis.call('ZADD', 'queue:' .. ARGV[2], ARGV[3], id)
              redis.call('HSET', 'drivers:queue', id, ARGV[2])
            end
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

    /** @param services empty for everything */
    void setCar(Long driverId, CarType approvedCar, Set<ServiceType> services) {
        if (services == null) {
            redis.opsForHash().delete("drivers:services", driverId.toString());
        } else {
            redis.opsForHash().put("drivers:services", driverId.toString(), services.stream().map(Enum::name).collect(Collectors.joining(",")));
        }
        run(SET_CAR, driverId, approvedCar == null ? "" : approvedCar.name());
    }

    void goOnline(Long driverId, GeoPoint position) {
        move(driverId, position, Instant.now(), "online");
    }

    /** Returns false if the driver is offline, so the position was not saved. */
    boolean move(Long driverId, GeoPoint position, Instant at) {
        return !"OFFLINE".equals(move(driverId, position, at, ""));
    }

    Optional<Trip> tripOf(Long driverId) {
        return Optional.ofNullable((String) redis.opsForHash().get("drivers:ride", driverId.toString())).map(Trip::parse);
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

    /** Also after each step, because then the driver goes somewhere else. */
    void setTrip(Long driverId, Trip trip) {
        redis.delete("drivers:arrival:" + driverId);
        run(SET_TRIP, driverId, trip == null ? "" : trip.toString());
    }

    Optional<GeoPoint> positionOf(Long driverId) {
        List<Point> found = redis.opsForGeo().position("drivers:positions", driverId.toString());
        return found.isEmpty() || found.getFirst() == null ? Optional.empty() : Optional.of(new GeoPoint(found.getFirst().getY(), found.getFirst().getX()));
    }

    Optional<Instant> seenAt(Long driverId) {
        return Optional.ofNullable(redis.opsForZSet().score("drivers:seen", driverId.toString())).map(score -> Instant.ofEpochMilli(score.longValue()));
    }

    long meters(Long bookingId) {
        String meters = redis.opsForValue().get("ride:meters:" + bookingId);
        return meters == null ? 0 : Math.round(Double.parseDouble(meters));
    }

    /** @param zoneId empty when the driver is not at an airport */
    void queue(Long driverId, Long zoneId) {
        run(QUEUE, driverId, zoneId == null ? "" : zoneId.toString(), String.valueOf(Instant.now().toEpochMilli()));
    }

    /** @param place from 1 */
    record QueuePlace(Long zoneId, long place, long drivers) {
    }

    Optional<QueuePlace> queueOf(Long driverId) {
        String zone = (String) redis.opsForHash().get("drivers:queue", driverId.toString());
        Long rank = zone == null ? null : redis.opsForZSet().rank("queue:" + zone, driverId.toString());
        return rank == null ? Optional.empty() : Optional.of(new QueuePlace(Long.valueOf(zone), rank + 1, redis.opsForZSet().zCard("queue:" + zone)));
    }

    /** Who waits at an airport and could take this ride, longest first. */
    List<Long> findQueued(Long zoneId, CarType carType, ServiceType service, List<Long> excluded, int max) {
        List<Long> all = redis.opsForZSet().range("queue:" + zoneId, 0, 199).stream().map(Long::valueOf).filter(id -> !excluded.contains(id))
                .filter(id -> carType == null || redis.opsForZSet().score(AVAILABLE + carType, id.toString()) != null).toList();
        return wanting(service, all).stream().limit(max).toList();
    }

    private List<Long> wanting(ServiceType service, List<Long> driverIds) {
        if (service == null || driverIds.isEmpty()) {
            return driverIds;
        }
        List<Object> services = redis.opsForHash().multiGet("drivers:services", List.copyOf(driverIds.stream().map(String::valueOf).toList()));
        return IntStream.range(0, driverIds.size()).filter(i -> services.get(i) == null || List.of(services.get(i).toString().split(",")).contains(service.name()))
                .mapToObj(driverIds::get).toList();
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
                        rides.get(i) == null ? null : Trip.parse(rides.get(i).toString()).passengers().getFirst().bookingId())).toList();
    }

    long onlineCount() {
        return redis.opsForSet().size("drivers:online");
    }

    void removeSilentSince(Instant time) {
        run(REMOVE_SILENT, time.toEpochMilli());
    }

    record Free(Long driverId, GeoPoint position, double km) {
    }

    /** Available drivers, nearest first. */
    List<Free> findAvailable(GeoPoint centre, double radiusKm, CarType carType, ServiceType service, List<Long> excluded, int max) {
        List<Free> found = (carType == null ? Arrays.stream(CarType.values()) : Stream.of(carType))
                .flatMap(type -> redis.opsForGeo().search(AVAILABLE + type, GeoReference.fromCoordinate(centre.longitude(), centre.latitude()),
                                new Distance(radiusKm, Metrics.KILOMETERS),
                                // More than needed, because some may not want this kind of ride
                                GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().includeCoordinates().sortAscending().limit(3L * max + excluded.size())).getContent().stream())
                .map(result -> new Free(Long.valueOf(result.getContent().getName()),
                        new GeoPoint(result.getContent().getPoint().getY(), result.getContent().getPoint().getX()), result.getDistance().getValue()))
                .filter(driver -> !excluded.contains(driver.driverId())).sorted(Comparator.comparingDouble(Free::km)).toList();
        List<Long> wanting = wanting(service, found.stream().map(Free::driverId).toList());
        return found.stream().filter(driver -> wanting.contains(driver.driverId())).limit(max).toList();
    }

    long countAvailable(GeoPoint centre, double radiusKm) {
        return findAvailable(centre, radiusKm, null, null, List.of(), 200).size();
    }

    private String run(RedisScript<String> script, Long first, String... others) {
        return redis.execute(script, List.of(), Stream.concat(Stream.of(first.toString()), Stream.of(others)).toArray());
    }
}
