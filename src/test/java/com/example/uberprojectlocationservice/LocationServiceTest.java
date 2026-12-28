package com.example.uberprojectlocationservice;

import com.example.contracts.DriverLocation;
import com.example.contracts.GeoPoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@SpringBootTest
class LocationServiceTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {
        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:8.12-alpine").withExposedPorts(6379);
        }
    }

    private static final GeoPoint DELHI = new GeoPoint(28.6139, 77.2090);

    @Autowired
    private LocationService service;
    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void clear() {
        redis.delete(LocationService.KEY);
    }

    @Test
    void radiusIsFiveKilometresInEveryDirection() {
        // At this latitude 0.01 degrees is 1.11 km north-south and 0.98 km east-west
        service.save(new DriverLocation(1L, 28.6539, 77.2090)); // 4.4 km north
        service.save(new DriverLocation(2L, 28.6139, 77.2580)); // 4.8 km east
        service.save(new DriverLocation(3L, 28.6639, 77.2090)); // 5.6 km north
        service.save(new DriverLocation(4L, 28.6139, 77.2690)); // 5.9 km east

        assertThat(service.nearby(DELHI)).extracting(DriverLocation::driverId).containsExactly(1L, 2L);
    }

    @Test
    void returnsTheSavedPosition() {
        service.save(new DriverLocation(1L, 28.6200, 77.2100));

        DriverLocation found = service.nearby(DELHI).getFirst();
        assertThat(found.latitude()).isCloseTo(28.6200, within(0.0001));
        assertThat(found.longitude()).isCloseTo(77.2100, within(0.0001));
    }

    @Test
    void worksInKolkata() {
        service.save(new DriverLocation(1L, 22.5726, 88.3639));

        assertThat(service.nearby(new GeoPoint(22.5726, 88.3639))).hasSize(1);
    }
}
