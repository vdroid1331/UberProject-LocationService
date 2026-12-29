package com.example.uberprojectlocationservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.CarDetails;
import com.example.contracts.CarType;
import com.example.contracts.DriverApprovalStatus;
import com.example.contracts.DriverLocationChanged;
import com.example.contracts.DriverPosition;
import com.example.contracts.DriverProfile;
import com.example.contracts.DriverProfileChanged;
import com.example.contracts.GeoPoint;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideRequested;
import com.example.contracts.RideStatusChanged;
import com.example.contracts.Route;
import com.example.contracts.Topics;
import com.example.kafkasupport.EventSender;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/** Uses a real Redis and Kafka. */
@SpringBootTest
@AutoConfigureMockMvc
class LocationServiceTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:8.12-alpine").withExposedPorts(6379);
        }

        @Bean
        @ServiceConnection
        KafkaContainer kafka() {
            return new KafkaContainer("apache/kafka:4.4.0");
        }
    }

    /** Everything the service sent. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Sent {

        final List<Object> events = new CopyOnWriteArrayList<>();

        @KafkaListener(topics = Topics.RIDE_CANDIDATES, groupId = "test")
        void onRideCandidates(RideCandidates event) {
            events.add(event);
        }

        @KafkaListener(topics = Topics.DRIVER_LOCATION, groupId = "test")
        void onDriverLocationChanged(DriverLocationChanged event) {
            events.add(event);
        }

        <T> T await(Class<T> type, Predicate<T> wanted) {
            return Awaitility.await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(50))
                    .until(() -> all(type, wanted).findFirst(), Optional::isPresent).orElseThrow();
        }

        <T> Stream<T> all(Class<T> type, Predicate<T> wanted) {
            return events.stream().filter(type::isInstance).map(type::cast).filter(wanted);
        }
    }

    private static final GeoPoint DELHI = new GeoPoint(28.6139, 77.2090);
    private static final GeoPoint AIRPORT = new GeoPoint(28.5562, 77.1000);
    private static final AtomicLong RIDES = new AtomicLong(1);

    @Autowired
    private LocationService service;
    @Autowired
    private DriverStore drivers;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private EventSender kafka;
    @Autowired
    private Sent sent;
    @Autowired
    private MockMvcTester mvc;
    @MockitoBean
    private EntityClient entityClient;
    @MockitoBean
    private PlaceProvider places;

    @BeforeEach
    void clear() {
        redis.delete(redis.keys("drivers:*"));
    }

    private void online(long id, CarType car, double latitude, double longitude) {
        drivers.setCar(id, car);
        service.goOnline(id, new GeoPoint(latitude, longitude));
    }

    private void online(long id) {
        online(id, CarType.SUV, DELHI.latitude(), DELHI.longitude());
    }

    private List<Long> available() {
        return drivers.findAvailable(DELHI, 5, null, List.of(), 10);
    }

    @Test
    void radiusIsFiveKilometresInEveryDirectionAndNearestComesFirst() {
        // At this latitude 0.01 degrees is 1.11 km north-south and 0.98 km east-west
        online(1, CarType.SUV, 28.6139, 77.2580); // 4.8 km east
        online(2, CarType.SEDAN, 28.6539, 77.2090); // 4.4 km north
        online(3, CarType.SUV, 28.6639, 77.2090); // 5.6 km north
        online(4, CarType.SEDAN, 28.6139, 77.2690); // 5.9 km east
        assertThat(available()).containsExactly(2L, 1L);
        assertThat(drivers.findAvailable(DELHI, 10, CarType.SUV, List.of(), 10)).containsExactly(1L, 3L);
        assertThat(drivers.findAvailable(DELHI, 10, null, List.of(2L), 2)).containsExactly(1L, 3L);
    }

    @Test
    void aRequestIsAnsweredOverKafka() {
        online(1);
        online(2);
        long ride = RIDES.incrementAndGet();
        kafka.send(RideRequested.of(ride, 1, DELHI, 5, CarType.SUV, List.of(2L)));
        RideCandidates answer = sent.await(RideCandidates.class, e -> e.bookingId() == ride);
        assertThat(answer.driverIds()).containsExactly(1L);
        assertThat(answer.meta().eventId()).isEqualTo("candidates-" + ride + "-1");
    }

    @Test
    void busyDriversAreNotMatchedUntilTheirOwnRideEnds() {
        online(1);
        service.onRideStatus(RideStatusChanged.of(5L, 7L, 1L, BookingStatus.DRIVER_ASSIGNED, 2, DELHI, AIRPORT, null));
        assertThat(available()).isEmpty();
        service.move(1L, DELHI, Instant.now());
        assertThat(available()).isEmpty();
        service.onRideStatus(RideStatusChanged.of(4L, 7L, 1L, BookingStatus.COMPLETED, 5, DELHI, AIRPORT, null)); // an older ride
        assertThat(available()).isEmpty();
        service.onRideStatus(RideStatusChanged.of(5L, 7L, 1L, BookingStatus.COMPLETED, 5, DELHI, AIRPORT, null));
        assertThat(available()).containsExactly(1L);
    }

    @Test
    void theRiderSeesTheirDriverMove() {
        online(1);
        GeoPoint next = new GeoPoint(28.6200, 77.2100);
        service.onRideStatus(RideStatusChanged.of(5L, 7L, 1L, BookingStatus.DRIVER_ASSIGNED, 2, DELHI, AIRPORT, null));
        kafka.send(DriverPosition.of(1L, next));
        DriverLocationChanged seen = sent.await(DriverLocationChanged.class, e -> e.position().equals(next));
        assertThat(seen.riderId()).isEqualTo(7L);
        assertThat(seen.bookingId()).isEqualTo(5L);
        assertThat(seen.arrivesAt()).isBetween(Instant.now(), Instant.now().plusSeconds(180)); // 700 m to the pickup
        service.onRideStatus(RideStatusChanged.of(5L, 7L, 1L, BookingStatus.IN_RIDE, 4, DELHI, AIRPORT, null));
        GeoPoint later = new GeoPoint(28.6201, 77.2100);
        kafka.send(DriverPosition.of(1L, later));
        assertThat(sent.await(DriverLocationChanged.class, e -> e.position().equals(later)).arrivesAt()).isAfter(Instant.now().plusSeconds(1200)); // now to the airport
    }

    @Test
    void positionsOfFreeDriversAreNotPublished() throws InterruptedException {
        online(9);
        assertThat(service.move(9L, DELHI, Instant.now())).isTrue();
        Thread.sleep(500);
        assertThat(sent.all(DriverLocationChanged.class, e -> e.driverId() == 9L)).isEmpty();
    }

    @Test
    void silentDriversGoOffline() {
        online(1);
        online(2);
        redis.opsForZSet().add("drivers:seen", "1", Instant.now().minusSeconds(31).toEpochMilli());
        service.removeSilentDrivers();
        assertThat(available()).containsExactly(2L);
        assertThat(service.move(1L, DELHI, Instant.now())).isFalse();
    }

    @Test
    void oldPositionsAreIgnored() {
        online(1);
        assertThat(service.move(1L, new GeoPoint(10.0, 10.0), Instant.now().minusSeconds(60))).isFalse();
        assertThat(available()).containsExactly(1L);
    }

    @Test
    void losingApprovalTakesTheDriverOffline() {
        online(1);
        service.onProfile(DriverProfileChanged.of(1L, DriverApprovalStatus.PENDING, CarType.SUV));
        assertThat(available()).isEmpty();
        service.onProfile(DriverProfileChanged.of(1L, DriverApprovalStatus.APPROVED, CarType.SUV));
        assertThat(available()).isEmpty(); // has to go online again
    }

    private static RequestPostProcessor as(String subject, String... authorities) {
        return jwt().jwt(token -> token.subject(subject)).authorities(AuthorityUtils.createAuthorityList(authorities));
    }

    private MvcTestResult put(String path, RequestPostProcessor who) {
        return mvc.put().uri("/api/location/drivers/me" + path).with(who).contentType(MediaType.APPLICATION_JSON)
                .content("{\"driverId\":1,\"latitude\":28.6139,\"longitude\":77.2090}").exchange();
    }

    private static DriverProfile profile(Long id, DriverApprovalStatus status) {
        return new DriverProfile(id, "Asha", "98", "L", status, null, new CarDetails("P", "Tata", "Nexon", CarType.SUV, "Blue"), null, false);
    }

    @Test
    void onlyApprovedDriversGoOnlineAndOnlyAsThemselves() {
        RequestPostProcessor driver = as("42", "ROLE_DRIVER");
        assertThat(put("/position", driver)).hasStatus(409);
        when(entityClient.driver(42L)).thenReturn(profile(42L, DriverApprovalStatus.PENDING));
        assertThat(put("/online", driver)).hasStatus(403);
        when(entityClient.driver(42L)).thenReturn(profile(42L, DriverApprovalStatus.APPROVED));
        assertThat(put("/online", driver)).hasStatus(204);
        assertThat(available()).containsExactly(42L); // not 1, from the body
        assertThat(put("/position", driver)).hasStatus(204);
        assertThat(mvc.delete().uri("/api/location/drivers/me/online").with(driver)).hasStatus(204);
        assertThat(available()).isEmpty();
        assertThat(put("/online", as("42", "ROLE_RIDER"))).hasStatus(403);
        assertThat(mvc.delete().uri("/api/location/drivers/me/online")).hasStatus(401);
    }

    @Test
    void routesAreForServicesAndEstimatedWithoutAMap() {
        String body = "{\"from\":{\"latitude\":28.6139,\"longitude\":77.2090},\"to\":{\"latitude\":28.5562,\"longitude\":77.1000}}";
        assertThat(mvc.post().uri("/api/location/routes").with(as("service:x", "ROLE_SERVICE")).contentType(MediaType.APPLICATION_JSON).content(body))
                .hasStatusOk().bodyJson().isLenientlyEqualTo("{\"estimated\":true}");
        assertThat(mvc.post().uri("/api/location/routes").with(as("1", "ROLE_DRIVER")).contentType(MediaType.APPLICATION_JSON).content(body)).hasStatus(403);
        Route route = Routes.estimate(DELHI, AIRPORT); // 12.4 km in a straight line
        assertThat(route.meters()).isBetween(15_500L, 16_800L);
        assertThat(route.seconds()).isBetween(2_200L, 2_450L);
    }

    @Test
    void ridersAndDriversSearchPlacesWithinALimit() {
        when(places.search("connaught", DELHI)).thenReturn(List.of(new Place("Connaught Place", "New Delhi", DELHI)));
        String search = "/api/location/map/places?q=connaught&latitude=28.6139&longitude=77.2090";
        assertThat(mvc.get().uri(search).with(as("71", "ROLE_RIDER"))).hasStatusOk().bodyJson().extractingPath("$[0].name").isEqualTo("Connaught Place");
        assertThat(mvc.get().uri("/api/location/map/places?q=co").with(as("71", "ROLE_RIDER"))).hasStatus(400);
        assertThat(mvc.get().uri(search).with(as("900", "ride:view"))).hasStatus(403);
        List<Integer> statuses = Stream.generate(() -> mvc.get().uri(search).with(as("72", "ROLE_DRIVER")).exchange().getResponse().getStatus()).limit(125).toList();
        assertThat(statuses).contains(200, 429); // 125, because a new minute may begin
        assertThat(mvc.get().uri(search).with(as("71", "ROLE_RIDER"))).hasStatusOk();
    }

    @Test
    void theRouteHasALineToDraw() {
        assertThat(mvc.post().uri("/api/location/map/route").with(as("73", "ROLE_RIDER")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"from\":{\"latitude\":28.6139,\"longitude\":77.2090},\"to\":{\"latitude\":28.5562,\"longitude\":77.1000}}"))
                .hasStatusOk().bodyJson().extractingPath("$.points.length()").isEqualTo(2);
    }

    @Test
    void aReopenedAppSeesWhetherTheDriverIsOnline() {
        assertThat(mvc.get().uri("/api/location/drivers/me/online").with(as("74", "ROLE_DRIVER"))).bodyJson().extractingPath("$.online").isEqualTo(false);
        online(74);
        assertThat(mvc.get().uri("/api/location/drivers/me/online").with(as("74", "ROLE_DRIVER"))).bodyJson().extractingPath("$.online").isEqualTo(true);
    }

    @Test
    void aDriverWhoLosesTheRideToAnotherIsFreeAgain() {
        online(1);
        service.onRideStatus(RideStatusChanged.of(5L, 7L, 1L, BookingStatus.DRIVER_ASSIGNED, 2, DELHI, AIRPORT, null));
        service.onRideStatus(RideStatusChanged.of(5L, 7L, null, BookingStatus.REQUESTED, 3, DELHI, AIRPORT, 1L));
        assertThat(available()).containsExactly(1L);
    }

    @Test
    void aSuspendedDriverCannotGoOnline() {
        DriverProfile p = profile(43L, DriverApprovalStatus.APPROVED);
        when(entityClient.driver(43L)).thenReturn(new DriverProfile(43L, p.name(), p.phoneNumber(), p.licenseNumber(), p.approvalStatus(), null, p.car(), null, true));
        assertThat(put("/online", as("43", "ROLE_DRIVER"))).hasStatus(403);
    }

    @Test
    void staffSeeEveryoneOnTheMap() {
        RequestPostProcessor staff = as("900", "ride:view");
        assertThat(mvc.get().uri("/api/location/live").with(staff)).bodyText().isEqualTo("[]");
        online(1);
        online(2, CarType.SEDAN, 19.07, 72.87);
        service.onRideStatus(RideStatusChanged.of(5L, 7L, 1L, BookingStatus.IN_RIDE, 4, DELHI, AIRPORT, null));
        assertThat(mvc.get().uri("/api/location/live").with(staff)).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("[{\"driverId\":2,\"carType\":\"SEDAN\",\"bookingId\":null},{\"driverId\":1,\"carType\":\"SUV\",\"bookingId\":5}]");
        assertThat(mvc.get().uri("/api/location/live/count").with(as("service:x", "ROLE_SERVICE"))).bodyJson().extractingPath("$.drivers").isEqualTo(2);
        for (String path : List.of("/api/location/live", "/api/location/live/count")) {
            assertThat(mvc.get().uri(path).with(as("1", "ROLE_DRIVER"))).hasStatus(403);
        }
    }
}
