package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import com.example.websupport.Caller;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

/** For drivers, about themselves. The app usually sends positions over the WebSocket instead. */
@RestController
@RequestMapping("/api/location/drivers")
@PreAuthorize("hasRole('DRIVER')")
public class LocationController {

    /** Further away the riders have a car before the driver is there. */
    private static final double DEMAND_KM = 15;

    private final LocationService locations;
    private final DriverStore drivers;
    private final Zones zones;
    private final Demand demand;

    LocationController(LocationService locations, DriverStore drivers, Zones zones, Demand demand) {
        this.locations = locations;
        this.drivers = drivers;
        this.zones = zones;
        this.demand = demand;
    }

    public record OnlineView(boolean online) {
    }

    /** So an app that was reopened shows the right state. */
    @GetMapping("/me/online")
    public OnlineView isOnline(Authentication caller) {
        return new OnlineView(locations.isOnline(Caller.of(caller).id()));
    }

    @PutMapping("/me/online")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void goOnline(Authentication caller, @Valid @RequestBody GeoPoint position) {
        locations.goOnline(Caller.of(caller).id(), position);
    }

    @DeleteMapping("/me/online")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void goOffline(Authentication caller) {
        locations.goOffline(Caller.of(caller).id());
    }

    @PutMapping("/me/position")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void move(Authentication caller, @Valid @RequestBody GeoPoint position) {
        if (!locations.move(Caller.of(caller).id(), position, Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Go online first.");
        }
    }

    /** Where many riders wait, around a driver who is online. Empty for everyone else. */
    @GetMapping("/me/demand")
    List<Demand.BusyCell> demand(Authentication caller) {
        Long id = Caller.of(caller).id();
        return locations.isOnline(id) ? drivers.positionOf(id).map(position -> demand.busyNear(position, DEMAND_KM)).orElse(List.of()) : List.of();
    }

    /** @param place from 1. Empty when the driver does not wait at an airport, as the rest */
    public record QueueView(String airport, Long place, Long drivers) {
    }

    @GetMapping("/me/queue")
    public QueueView queue(Authentication caller) {
        return drivers.queueOf(Caller.of(caller).id())
                .flatMap(queue -> zones.find(queue.zoneId()).map(zone -> new QueueView(zone.name(), queue.place(), queue.drivers()))).orElse(new QueueView(null, null, null));
    }
}
