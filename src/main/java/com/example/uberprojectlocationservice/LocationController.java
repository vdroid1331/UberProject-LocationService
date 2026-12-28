package com.example.uberprojectlocationservice;

import com.example.contracts.DriverLocation;
import com.example.contracts.GeoPoint;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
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
    public void saveDriverLocation(@Valid @RequestBody DriverLocation location) {
        locationService.save(location);
    }

    @PostMapping("/nearby/drivers")
    public List<DriverLocation> nearbyDrivers(@Valid @RequestBody GeoPoint centre) {
        return locationService.nearby(centre);
    }
}
