package com.example.uberprojectlocationservice;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** For the admin app. */
@RestController
@RequestMapping("/api/location/live")
class LiveController {

    record Online(long drivers) {
    }

    private final DriverStore drivers;
    private final Demand demand;

    LiveController(DriverStore drivers, Demand demand) {
        this.drivers = drivers;
        this.demand = demand;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ride:view')")
    List<DriverStore.LiveDriver> live() {
        return drivers.live();
    }

    /** Where rides were requested in the last minutes, and what that does to the price. */
    @GetMapping("/demand")
    @PreAuthorize("hasAuthority('ride:view')")
    List<Demand.Cell> demand() {
        return demand.cells();
    }

    /** For the dashboard, which the admin service puts together. */
    @GetMapping("/count")
    @PreAuthorize("hasRole('SERVICE')")
    Online count() {
        return new Online(drivers.onlineCount());
    }
}
