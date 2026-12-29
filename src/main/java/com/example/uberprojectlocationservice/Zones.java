package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import com.example.contracts.Zone;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Keeps the areas from the booking service at hand. If it does not answer, the last ones stay. */
@Component
class Zones {

    private static final Logger log = LoggerFactory.getLogger(Zones.class);

    private final BookingClient bookings;
    private volatile List<Zone> all = List.of();

    Zones(BookingClient bookings) {
        this.bookings = bookings;
    }

    @Scheduled(fixedDelay = 15, timeUnit = TimeUnit.SECONDS)
    void load() {
        try {
            all = bookings.zones();
        } catch (RuntimeException ex) {
            log.info("The areas could not be loaded: {}", ex.toString());
        }
    }

    Optional<Zone> airportAt(GeoPoint point) {
        return all.stream().filter(zone -> zone.type() == Zone.Type.AIRPORT && zone.contains(point)).findFirst();
    }

    Optional<Zone> find(Long id) {
        return all.stream().filter(zone -> zone.id().equals(id)).findFirst();
    }
}
