package com.example.uberprojectlocationservice;

import com.example.contracts.Candidate;
import com.example.contracts.DriverApprovalStatus;
import com.example.contracts.DriverLocationChanged;
import com.example.contracts.DriverPosition;
import com.example.contracts.DriverProfile;
import com.example.contracts.DriverProfileChanged;
import com.example.contracts.DriverTripChanged;
import com.example.contracts.GeoPoint;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideRequested;
import com.example.contracts.Topics;
import com.example.contracts.Zone;
import com.example.kafkasupport.EventSender;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/** Where drivers are, who is available, and who could take a ride. */
@Service
public class LocationService {

    /** A driver who sends no position for this long is taken offline. */
    static final Duration SILENT_AFTER = Duration.ofSeconds(30);
    private static final int MAX_CANDIDATES = 20;
    /** How long an arrival time is used before the route is looked up again. */
    private static final Duration ARRIVAL_VALID = Duration.ofSeconds(20);

    private final DriverStore drivers;
    private final EntityClient entityClient;
    private final EventSender events;
    private final Routes routes;
    private final Zones zones;
    private final Demand demand;

    public LocationService(DriverStore drivers, EntityClient entityClient, EventSender events, Routes routes, Zones zones, Demand demand) {
        this.drivers = drivers;
        this.entityClient = entityClient;
        this.events = events;
        this.routes = routes;
        this.zones = zones;
        this.demand = demand;
    }

    public void goOnline(Long driverId, GeoPoint position) {
        if (!drivers.isApproved(driverId)) {
            saveApproval(driverId, readProfile(driverId)); // Redis may have been emptied since the event
        }
        if (!drivers.isApproved(driverId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can go online once your account is approved.");
        }
        drivers.goOnline(driverId, position);
        queue(driverId, position);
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
        DriverStore.Trip trip = drivers.tripOf(driverId).orElse(null);
        if (trip == null) {
            queue(driverId, position);
            return true;
        }
        Instant arrival = arrival(driverId, trip, position);
        for (DriverTripChanged.Passenger p : trip.passengers()) {
            events.sendAndForget(DriverLocationChanged.of(driverId, p.bookingId(), p.riderId(), position, p.next() ? arrival : null));
        }
        return true;
    }

    private void queue(Long driverId, GeoPoint position) {
        drivers.queue(driverId, zones.airportAt(position).map(Zone::id).orElse(null));
    }

    private Instant arrival(Long driverId, DriverStore.Trip trip, GeoPoint position) {
        if (trip.target() == null) {
            return null;
        }
        return drivers.arrival(driverId).orElseGet(() -> {
            Instant at = Instant.now().plusSeconds(routes.find(List.of(position, trip.target())).seconds());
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
        drivers.setCar(event.driverId(), event.approvalStatus() == DriverApprovalStatus.APPROVED ? event.carType() : null, event.services());
    }

    @KafkaListener(topics = Topics.RIDE_REQUESTED)
    void onRideRequested(RideRequested event) {
        if (event.attempt() == 1) {
            demand.requested(event.bookingId(), event.pickup());
        }
        events.send(RideCandidates.of(event.bookingId(), event.attempt(), candidates(event)));
    }

    /** At an airport those who wait in its queue come first. If nobody does, it is like anywhere else. */
    private List<Candidate> candidates(RideRequested event) {
        List<Long> queue = zones.airportAt(event.pickup())
                .map(zone -> drivers.findQueued(zone.id(), event.carType(), event.service(), event.excludedDriverIds(), MAX_CANDIDATES)).orElse(List.of());
        if (!queue.isEmpty()) {
            return IntStream.range(0, queue.size()).mapToObj(i -> new Candidate(queue.get(i), 0, i + 1)).toList();
        }
        List<DriverStore.Free> near = drivers.findAvailable(event.pickup(), event.radiusKm(), event.carType(), event.service(), event.excludedDriverIds(), MAX_CANDIDATES);
        List<Long> seconds = routes.seconds(near.stream().map(DriverStore.Free::position).toList(), event.pickup());
        return IntStream.range(0, near.size()).mapToObj(i -> new Candidate(near.get(i).driverId(), seconds.get(i), null)).toList();
    }

    @KafkaListener(topics = Topics.DRIVER_TRIP)
    void onTrip(DriverTripChanged event) {
        drivers.setTrip(event.driverId(), event.passengers().isEmpty() ? null : new DriverStore.Trip(event.passengers(), event.target(), event.metered()));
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
            drivers.setCar(driverId, profile.car().carType(), profile.services());
        }
    }
}
