package com.example.uberprojectlocationservice;

import com.example.contracts.DriverPlace;
import com.example.contracts.GeoPoint;
import com.example.contracts.RideMeters;
import com.example.contracts.Surge;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** For the booking service: demand, and where cars are. */
@RestController
@RequestMapping("/api/location")
@PreAuthorize("hasRole('SERVICE')")
class RideFactsController {

    private final DriverStore drivers;
    private final Demand demand;

    RideFactsController(DriverStore drivers, Demand demand) {
        this.drivers = drivers;
        this.demand = demand;
    }

    @GetMapping("/surge")
    Surge surge(@RequestParam double latitude, @RequestParam double longitude) {
        return new Surge(demand.percent(new GeoPoint(latitude, longitude)));
    }

    @GetMapping("/places/{driverId}")
    DriverPlace place(@PathVariable Long driverId) {
        return drivers.positionOf(driverId).map(position -> new DriverPlace(position, drivers.seenAt(driverId).orElse(null)))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Nobody knows where driver " + driverId + " is"));
    }

    @GetMapping("/rides/{bookingId}/meters")
    RideMeters meters(@PathVariable Long bookingId) {
        return new RideMeters(drivers.meters(bookingId));
    }
}
