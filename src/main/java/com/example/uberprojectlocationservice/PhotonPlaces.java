package com.example.uberprojectlocationservice;

import com.example.contracts.GeoPoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Uses a Photon server, which searches OpenStreetMap data. The default is the public demo server, for development only.
 * Set {@code PHOTON_URL} to your own.
 */
@Component
class PhotonPlaces implements PlaceProvider {

    private static final Logger log = LoggerFactory.getLogger(PhotonPlaces.class);
    private static final int MAX_RESULTS = 6;

    private final String url;
    private final RestClient http;

    PhotonPlaces(@Value("${places.photon-url}") String url) {
        this.url = url;
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        requests.setReadTimeout(Duration.ofSeconds(4));
        requests.enableCompression(false);
        this.http = RestClient.builder().requestFactory(requests).defaultHeader("User-Agent", "ride-hailing-demo").build();
    }

    private record Answer(List<Feature> features) {
    }

    private record Feature(Map<String, Object> properties, Point geometry) {
    }

    /** Longitude first. */
    private record Point(List<Double> coordinates) {
    }

    @Override
    public List<Place> search(String text, GeoPoint near) {
        return near == null ? ask("/api/?q={text}&limit={max}&lang=en", text, MAX_RESULTS)
                : ask("/api/?q={text}&limit={max}&lang=en&lat={latitude}&lon={longitude}", text, MAX_RESULTS, near.latitude(), near.longitude());
    }

    @Override
    public List<Place> at(GeoPoint point) {
        return ask("/reverse?lang=en&lat={latitude}&lon={longitude}", point.latitude(), point.longitude());
    }

    private List<Place> ask(String path, Object... values) {
        if (!url.isBlank()) {
            try {
                Answer answer = http.get().uri(url + path, values).retrieve().body(Answer.class);
                return answer == null ? List.of() : answer.features().stream().map(PhotonPlaces::place).filter(Objects::nonNull).distinct().toList();
            } catch (RestClientException ex) {
                log.warn("No answer from the place search: {}", NestedExceptionUtils.getMostSpecificCause(ex).toString());
            }
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Place search is not available right now. Choose the place on the map.");
    }

    private static Place place(Feature feature) {
        Map<String, Object> about = feature.properties();
        String street = join(" ", Stream.of(about.get("housenumber"), about.get("street")));
        String name = about.get("name") != null ? about.get("name").toString() : street;
        if (name.isEmpty()) {
            return null;
        }
        String address = join(", ", Stream.of(street, about.get("district"), about.get("city"), about.get("state")).filter(part -> !name.equals(part)));
        return new Place(name, address, new GeoPoint(feature.geometry().coordinates().get(1), feature.geometry().coordinates().get(0)));
    }

    private static String join(String separator, Stream<Object> parts) {
        return parts.filter(Objects::nonNull).map(Object::toString).filter(part -> !part.isEmpty()).distinct().collect(Collectors.joining(separator));
    }
}
