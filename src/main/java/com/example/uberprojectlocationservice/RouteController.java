package com.example.uberprojectlocationservice;

import com.example.contracts.Route;
import com.example.contracts.RouteRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** For the booking service, which turns routes into fares. */
@RestController
class RouteController {

    private final Routes routes;

    RouteController(Routes routes) {
        this.routes = routes;
    }

    @PostMapping("/api/location/routes")
    @PreAuthorize("hasRole('SERVICE')")
    Route route(@Valid @RequestBody RouteRequest request) {
        return routes.find(request.from(), request.to());
    }
}
