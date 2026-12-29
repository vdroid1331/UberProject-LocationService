package com.example.uberprojectlocationservice;

import com.example.contracts.Zone;
import org.springframework.web.service.annotation.GetExchange;

import java.util.List;

public interface BookingClient {

    @GetExchange("/internal/zones")
    List<Zone> zones();
}
