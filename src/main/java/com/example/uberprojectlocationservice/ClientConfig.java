package com.example.uberprojectlocationservice;

import com.example.contracts.ServiceNames;
import com.example.websupport.ServiceClients;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ClientConfig {

    @Bean
    EntityClient entityClient(ServiceClients clients) {
        return clients.create(EntityClient.class, ServiceNames.ENTITY);
    }

    @Bean
    BookingClient bookingClient(ServiceClients clients) {
        return clients.create(BookingClient.class, ServiceNames.BOOKING);
    }
}
