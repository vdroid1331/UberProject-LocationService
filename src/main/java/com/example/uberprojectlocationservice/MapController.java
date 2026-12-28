package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import com.example.contracts.RouteRequest;
import com.example.websupport.Caller;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** What the apps show on their maps. It goes through here, so the map services never see who is asking. */
@RestController
@RequestMapping("/api/location/map")
@PreAuthorize("hasRole('RIDER') or hasRole('DRIVER')")
class MapController {

    /** The map services are shared with others, so one person cannot use them without limit. */
    private static final int PER_MINUTE = 60;

    private final PlaceProvider places;
    private final Routes routes;
    private final StringRedisTemplate redis;

    MapController(PlaceProvider places, Routes routes, StringRedisTemplate redis) {
        this.places = places;
        this.routes = routes;
        this.redis = redis;
    }

    @GetMapping("/places")
    List<Place> search(Authentication caller, @RequestParam @NotBlank @Size(min = 3, max = 100) String q,
                       @RequestParam(required = false) @DecimalMin("-85") @DecimalMax("85") Double latitude,
                       @RequestParam(required = false) @DecimalMin("-180") @DecimalMax("180") Double longitude) {
        count(caller);
        return places.search(q, latitude == null || longitude == null ? null : new GeoPoint(latitude, longitude));
    }

    /** The nearest known address, as a list with at most one entry. */
    @GetMapping("/address")
    List<Place> address(Authentication caller, @RequestParam @DecimalMin("-85") @DecimalMax("85") Double latitude,
                        @RequestParam @DecimalMin("-180") @DecimalMax("180") Double longitude) {
        count(caller);
        return places.at(new GeoPoint(latitude, longitude)).stream().limit(1).toList();
    }

    @PostMapping("/route")
    RoutePath route(Authentication caller, @Valid @RequestBody RouteRequest request) {
        count(caller);
        return routes.path(request.from(), request.to());
    }

    private void count(Authentication caller) {
        String key = "map:requests:" + Caller.of(caller).id() + ":" + Instant.now().getEpochSecond() / 60;
        Long used = redis.opsForValue().increment(key);
        redis.expire(key, Duration.ofMinutes(2));
        if (used != null && used > PER_MINUTE) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many searches. Please wait a moment.");
        }
    }
}
