package com.example.uberprojectlocationservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.DriverApprovalStatus;
import com.example.contracts.DriverLocationChanged;
import com.example.contracts.DriverPosition;
import com.example.contracts.DriverProfile;
import com.example.contracts.DriverProfileChanged;
import com.example.contracts.GeoPoint;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideRequested;
import com.example.contracts.RideStatusChanged;
import com.example.contracts.Topics;
import com.example.kafkasupport.EventSender;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/** Where drivers are, who is available, and who could take a ride. */
@Service
public class LocationService {

    /** A driver who sends no position for this long is taken offline. */
    static final Duration SILENT_AFTER = Duration.ofSeconds(30);
    private static final int MAX_CANDIDATES = 10;
    /** How long an arrival time is used before the route is looked up again. */
    private static final Duration ARRIVAL_VALID = Duration.ofSeconds(20);

    private final DriverStore drivers;
    private final EntityClient entityClient;
    private final EventSender events;
    private final Routes routes;

    public LocationService(DriverStore drivers, EntityClient entityClient, EventSender events, Routes routes) {
        this.drivers = drivers;
        this.entityClient = entityClient;
        this.events = events;
        this.routes = routes;
    }

    public void goOnline(Long driverId, GeoPoint position) {
        if (!drivers.isApproved(driverId)) {
            saveApproval(driverId, readProfile(driverId)); // Redis may have been emptied since the event
        }
        if (!drivers.isApproved(driverId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can go online once your account is approved.");
        }
        drivers.goOnline(driverId, position);
    }

    public boolean isOnline(Long driverId) {
        return drivers.isOnline(driverId);
    }

    public void goOffline(Long driverId) {
        drivers.goOffline(driverId);
    }

    /** Returns false if the driver is offline. During a ride the rider sees the new position. */
    public boolean move(Long driverId, GeoPoint position, Instant at) {
        if (at.isBefore(Instant.now().minus(SILENT_AFTER)) || !drivers.move(driverId, position, at)) {
            return false;
        }
        drivers.rideOf(driverId).ifPresent(ride -> events.sendAndForget(
                DriverLocationChanged.of(driverId, ride.bookingId(), ride.riderId(), position, arrival(driverId, ride, position))));
        return true;
    }

    private Instant arrival(Long driverId, DriverStore.Ride ride, GeoPoint position) {
        if (ride.target() == null) {
            return null;
        }
        return drivers.arrival(driverId).orElseGet(() -> {
            Instant at = Instant.now().plusSeconds(routes.find(position, ride.target()).seconds());
            drivers.saveArrival(driverId, at, ARRIVAL_VALID);
            return at;
        });
    }

    @KafkaListener(topics = Topics.DRIVER_POSITION)
    void onPosition(DriverPosition event) {
        move(event.driverId(), event.position(), event.meta().occurredAt());
    }

    @KafkaListener(topics = Topics.DRIVER_PROFILE)
    void onProfile(DriverProfileChanged event) {
        drivers.setCar(event.driverId(), event.approvalStatus() == DriverApprovalStatus.APPROVED ? event.carType() : null);
    }

    @KafkaListener(topics = Topics.RIDE_REQUESTED)
    void onRideRequested(RideRequested event) {
        events.send(RideCandidates.of(event.bookingId(), event.attempt(),
                drivers.findAvailable(event.pickup(), event.radiusKm(), event.carType(), event.excludedDriverIds(), MAX_CANDIDATES)));
    }

    @KafkaListener(topics = Topics.RIDE_STATUS)
    void onRideStatus(RideStatusChanged event) {
        if (event.previousDriverId() != null) {
            drivers.endRide(event.previousDriverId(), event.bookingId());
        }
        if (event.driverId() == null) {
            return;
        }
        if (event.status().isOpen()) {
            drivers.startRide(event.driverId(), new DriverStore.Ride(event.bookingId(), event.riderId(),
                    event.status() == BookingStatus.IN_RIDE ? event.destination() : event.pickup()));
        } else {
            drivers.endRide(event.driverId(), event.bookingId());
        }
    }

    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
    void removeSilentDrivers() {
        drivers.removeSilentSince(Instant.now().minus(SILENT_AFTER));
    }

    private DriverProfile readProfile(Long driverId) {
        try {
            return entityClient.driver(driverId);
        } catch (HttpClientErrorException.NotFound ex) {
            return null;
        }
    }

    private void saveApproval(Long driverId, DriverProfile profile) {
        if (profile != null && !profile.suspended() && profile.approvalStatus() == DriverApprovalStatus.APPROVED && profile.car() != null) {
            drivers.setCar(driverId, profile.car().carType());
        }
    }
}
