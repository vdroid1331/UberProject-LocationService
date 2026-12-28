package com.example.uberprojectlocationservice;

import com.example.contracts.DriverLocation;
import com.example.contracts.GeoPoint;
import com.example.websupport.Caller;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/location")
public class LocationController {

    private final LocationService locationService;

    public LocationController(LocationService locationService) {
        this.locationService = locationService;
    }

    @PostMapping("/drivers")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('DRIVER')")
    public void saveMyLocation(Authentication caller, @Valid @RequestBody GeoPoint position) {
        locationService.save(new DriverLocation(Caller.of(caller).id(), position.latitude(), position.longitude()));
    }

    @PostMapping("/nearby/drivers")
    @PreAuthorize("hasRole('SERVICE')")
    public List<DriverLocation> nearbyDrivers(@Valid @RequestBody GeoPoint centre) {
        return locationService.nearby(centre);
    }
}
