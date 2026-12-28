package com.example.uberprojectlocationservice;

import com.example.contracts.DriverProfile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;

public interface EntityClient {

    @GetExchange("/api/v1/drivers/{id}")
    DriverProfile driver(@PathVariable Long id);
}
