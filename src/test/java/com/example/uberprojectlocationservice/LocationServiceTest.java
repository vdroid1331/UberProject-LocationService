package com.example.uberprojectlocationservice;

import com.example.contracts.Candidate;
import com.example.contracts.CarDetails;
import com.example.contracts.CarType;
import com.example.contracts.DriverApprovalStatus;
import com.example.contracts.DriverLocationChanged;
import com.example.contracts.DriverPosition;
import com.example.contracts.DriverProfile;
import com.example.contracts.DriverProfileChanged;
import com.example.contracts.DriverTripChanged;
import com.example.contracts.GeoPoint;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideRequested;
import com.example.contracts.Route;
import com.example.contracts.ServiceType;
import com.example.contracts.Topics;
import com.example.contracts.Zone;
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
import java.util.Set;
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
    @MockitoBean
    private BookingClient bookings;
    @Autowired
    private Zones zones;
    @Autowired
    private Demand demand;

    /** The first passenger is the one the driver brings now. The rider of ride 5 is 7, of ride 6 it is 8. */
    private static DriverTripChanged trip(Long driver, GeoPoint target, boolean metered, Long... rides) {
        return DriverTripChanged.of(driver, Stream.of(rides).map(ride -> new DriverTripChanged.Passenger(ride, ride + 2, ride.equals(rides[0]))).toList(), target, metered);
    }

    @BeforeEach
    void clear() {
        redis.delete(redis.keys("*"));
        when(bookings.zones()).thenReturn(List.of(new Zone(3L, "Delhi Airport", Zone.Type.AIRPORT, List.of(new GeoPoint(28.575, 77.075), new GeoPoint(28.575, 77.13),
                new GeoPoint(28.54, 77.13), new GeoPoint(28.54, 77.075)))));
        zones.load();
    }

    private void online(long id, CarType car, double latitude, double longitude) {
        drivers.setCar(id, car, null);
        service.goOnline(id, new GeoPoint(latitude, longitude));
    }

    private void online(long id) {
        online(id, CarType.SUV, DELHI.latitude(), DELHI.longitude());
    }

    private List<Long> available() {
        return find(5, null, List.of(), 10);
    }

    private List<Long> find(double km, CarType car, List<Long> excluded, int max) {
        return drivers.findAvailable(DELHI, km, car, null, excluded, max).stream().map(DriverStore.Free::driverId).toList();
    }

    @Test
    void radiusIsFiveKilometresInEveryDirectionAndNearestComesFirst() {
        // At this latitude 0.01 degrees is 1.11 km north-south and 0.98 km east-west
        online(1, CarType.SUV, 28.6139, 77.2580); // 4.8 km east
        online(2, CarType.SEDAN, 28.6539, 77.2090); // 4.4 km north
        online(3, CarType.SUV, 28.6639, 77.2090); // 5.6 km north
        online(4, CarType.SEDAN, 28.6139, 77.2690); // 5.9 km east
        assertThat(available()).containsExactly(2L, 1L);
        assertThat(find(10, CarType.SUV, List.of(), 10)).containsExactly(1L, 3L);
        assertThat(find(10, null, List.of(2L), 2)).containsExactly(1L, 3L);
    }

    @Test
    void aRequestIsAnsweredOverKafka() {
        online(1);
        online(2);
        long ride = RIDES.incrementAndGet();
        kafka.send(RideRequested.of(ride, 1, DELHI, 5, CarType.SUV, ServiceType.RIDE, List.of(2L)));
        RideCandidates answer = sent.await(RideCandidates.class, e -> e.bookingId() == ride);
        assertThat(answer.drivers().stream().map(Candidate::driverId)).containsExactly(1L);
        assertThat(answer.meta().eventId()).isEqualTo("candidates-" + ride + "-1");
    }

    @Test
    void busyDriversAreNotMatchedUntilTheyAreFree() {
        online(1);
        service.onTrip(trip(1L, DELHI, false, 5L));
        assertThat(available()).isEmpty();
        service.move(1L, DELHI, Instant.now());
        assertThat(available()).isEmpty();
        service.onTrip(DriverTripChanged.free(1L));
        assertThat(available()).containsExactly(1L);
    }

    @Test
    void theRiderSeesTheirDriverMove() {
        online(1);
        GeoPoint next = new GeoPoint(28.6200, 77.2100);
        service.onTrip(trip(1L, DELHI, false, 5L));
        kafka.send(DriverPosition.of(1L, next));
        DriverLocationChanged seen = sent.await(DriverLocationChanged.class, e -> e.position().equals(next));
        assertThat(seen.riderId()).isEqualTo(7L);
        assertThat(seen.bookingId()).isEqualTo(5L);
        assertThat(seen.arrivesAt()).isBetween(Instant.now(), Instant.now().plusSeconds(180)); // 700 m to the pickup
        service.onTrip(trip(1L, AIRPORT, false, 5L));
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
        service.onProfile(DriverProfileChanged.of(1L, DriverApprovalStatus.PENDING, CarType.SUV, null));
        assertThat(available()).isEmpty();
        service.onProfile(DriverProfileChanged.of(1L, DriverApprovalStatus.APPROVED, CarType.SUV, null));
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
        return new DriverProfile(id, "Asha", "98", "L", status, null, new CarDetails("P", "Tata", "Nexon", CarType.SUV, "Blue"), null, false, Set.of(ServiceType.RIDE));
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
    void aSuspendedDriverCannotGoOnline() {
        DriverProfile p = profile(43L, DriverApprovalStatus.APPROVED);
        when(entityClient.driver(43L)).thenReturn(new DriverProfile(43L, p.name(), p.phoneNumber(), p.licenseNumber(), p.approvalStatus(), null, p.car(), null, true, null));
        assertThat(put("/online", as("43", "ROLE_DRIVER"))).hasStatus(403);
    }

    @Test
    void staffSeeEveryoneOnTheMap() {
        RequestPostProcessor staff = as("900", "ride:view");
        assertThat(mvc.get().uri("/api/location/live").with(staff)).bodyText().isEqualTo("[]");
        online(1);
        online(2, CarType.SEDAN, 19.07, 72.87);
        service.onTrip(trip(1L, AIRPORT, false, 5L));
        assertThat(mvc.get().uri("/api/location/live").with(staff)).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("[{\"driverId\":2,\"carType\":\"SEDAN\",\"bookingId\":null},{\"driverId\":1,\"carType\":\"SUV\",\"bookingId\":5}]");
        assertThat(mvc.get().uri("/api/location/live/count").with(as("service:x", "ROLE_SERVICE"))).bodyJson().extractingPath("$.drivers").isEqualTo(2);
        for (String path : List.of("/api/location/live", "/api/location/live/count")) {
            assertThat(mvc.get().uri(path).with(as("1", "ROLE_DRIVER"))).hasStatus(403);
        }
    }

    private static final RequestPostProcessor SERVICE = as("service:x", "ROLE_SERVICE");

    private RideCandidates candidatesAt(GeoPoint pickup, ServiceType service) {
        long ride = RIDES.incrementAndGet();
        kafka.send(RideRequested.of(ride, 1, pickup, 5, CarType.SUV, service, List.of()));
        return sent.await(RideCandidates.class, e -> e.bookingId() == ride);
    }

    @Test
    void everyCandidateComesWithTheTimeToThePickup() {
        online(1, CarType.SUV, 28.6239, 77.2090); // 1.1 km
        online(2, CarType.SUV, 28.6439, 77.2090); // 3.3 km
        List<Candidate> found = candidatesAt(DELHI, ServiceType.RIDE).drivers();
        assertThat(found).extracting(Candidate::driverId).containsExactly(1L, 2L);
        assertThat(found.get(0).etaSeconds()).isBetween(180L, 230L);
        assertThat(found.get(1).etaSeconds()).isBetween(560L, 680L);
        assertThat(found.getFirst().queuePlace()).isNull();
    }

    @Test
    void driversOnlyGetWhatTheyWantToDrive() {
        online(1);
        online(2);
        service.onProfile(DriverProfileChanged.of(1L, DriverApprovalStatus.APPROVED, CarType.SUV, Set.of(ServiceType.RIDE)));
        service.onProfile(DriverProfileChanged.of(2L, DriverApprovalStatus.APPROVED, CarType.SUV, Set.of(ServiceType.RIDE, ServiceType.PARCEL)));
        assertThat(candidatesAt(DELHI, ServiceType.PARCEL).drivers()).extracting(Candidate::driverId).containsExactly(2L);
        assertThat(candidatesAt(DELHI, ServiceType.RIDE).drivers()).hasSize(2);
    }

    @Test
    void atAnAirportTheFirstToComeIsTheFirstToDrive() throws InterruptedException {
        online(1, CarType.SUV, 28.545, 77.08); // further from the pickup, but first
        Thread.sleep(5);
        online(2, CarType.SUV, AIRPORT.latitude(), AIRPORT.longitude());
        online(3, CarType.SUV, 28.5762, 77.1); // just outside
        assertThat(candidatesAt(AIRPORT, ServiceType.RIDE).drivers()).containsExactly(new Candidate(1L, 0, 1), new Candidate(2L, 0, 2));
        assertThat(mvc.get().uri("/api/location/drivers/me/queue").with(as("2", "ROLE_DRIVER"))).bodyJson().isLenientlyEqualTo("{\"airport\":\"Delhi Airport\",\"place\":2,\"drivers\":2}");
        service.move(1L, new GeoPoint(28.60, 77.2), Instant.now()); // leaves
        service.move(1L, AIRPORT, Instant.now());
        assertThat(candidatesAt(AIRPORT, ServiceType.RIDE).drivers()).extracting(Candidate::driverId).containsExactly(2L, 1L);
        service.onTrip(trip(2L, DELHI, false, 5L));
        service.goOffline(1L);
        assertThat(candidatesAt(AIRPORT, ServiceType.RIDE).drivers()).extracting(Candidate::driverId).containsExactly(3L); // nobody waits, so the nearest one
        assertThat(mvc.get().uri("/api/location/drivers/me/queue").with(as("2", "ROLE_DRIVER"))).bodyJson().extractingPath("$.place").isNull();
    }

    @Test
    void theOthersInAPoolFollowTheCarButGetNoArrivalTime() {
        online(1);
        service.onTrip(trip(1L, AIRPORT, false, 5L, 6L));
        GeoPoint next = new GeoPoint(28.6205, 77.2105);
        kafka.send(DriverPosition.of(1L, next));
        assertThat(sent.await(DriverLocationChanged.class, e -> e.position().equals(next) && e.riderId() == 7L).arrivesAt()).isNotNull();
        assertThat(sent.await(DriverLocationChanged.class, e -> e.position().equals(next) && e.riderId() == 8L).arrivesAt()).isNull();
    }

    @Test
    void onlyRentalsAreMeasured() {
        online(1);
        service.onTrip(trip(1L, AIRPORT, false, 5L));
        service.move(1L, new GeoPoint(28.6239, 77.2090), Instant.now());
        service.onTrip(trip(1L, AIRPORT, true, 6L));
        service.move(1L, new GeoPoint(28.6339, 77.2090), Instant.now());
        service.move(1L, new GeoPoint(28.6239, 77.2090), Instant.now());
        assertThat(mvc.get().uri("/api/location/rides/5/meters").with(SERVICE)).bodyJson().extractingPath("$.meters").isEqualTo(0);
        assertThat(drivers.meters(6L)).isBetween(2_200L, 2_250L); // there and back
    }

    @Test
    void manyRequestsForFewCarsRaiseThePrice() {
        online(1);
        assertThat(demand.percent(DELHI)).isEqualTo(100);
        for (long ride = 100; ride < 104; ride++) {
            demand.requested(ride, DELHI);
        }
        assertThat(demand.percent(DELHI)).isEqualTo(100); // the same for everyone for some seconds
        redis.delete(redis.keys("surge:*"));
        assertThat(mvc.get().uri("/api/location/surge?latitude=28.6139&longitude=77.2090").with(SERVICE)).hasStatusOk().bodyJson().extractingPath("$.percent").isEqualTo(200);
        assertThat(demand.percent(AIRPORT)).isEqualTo(100);
        assertThat(mvc.get().uri("/api/location/live/demand").with(as("900", "ride:view"))).bodyJson().isLenientlyEqualTo("[{\"requests\":4,\"freeCars\":1,\"percent\":200}]");
        assertThat(mvc.get().uri("/api/location/surge?latitude=28.6139&longitude=77.2090").with(as("7", "ROLE_RIDER"))).hasStatus(403);
        assertThat(List.of(Demand.percent(2, 0), Demand.percent(5, 5), Demand.percent(6, 4), Demand.percent(50, 1))).containsExactly(100, 100, 120, 200);
    }

    @Test
    void driversSeeWhereManyRidersWaitButNeverASingleOne() {
        online(1);
        online(2, CarType.SUV, AIRPORT.latitude() + 1, AIRPORT.longitude());
        demand.requested(100L, DELHI);
        demand.requested(101L, DELHI);
        assertThat(busy("1")).isEqualTo("[]");
        demand.requested(102L, DELHI);
        assertThat(busy("1")).isEqualTo("[]"); // counted once for all drivers, and kept for some seconds
        redis.delete("busy");
        assertThat(mvc.get().uri("/api/location/drivers/me/demand").with(as("1", "ROLE_DRIVER"))).hasStatusOk().bodyJson().isLenientlyEqualTo("[{\"latitude\":28.6,\"longitude\":77.2,\"size\":0.02,\"level\":3}]");
        assertThat(busy("1")).doesNotContain("requests", "percent", "freeCars");
        assertThat(List.of(busy("2"), busy("3"))).as("far away, and offline").containsOnly("[]");
        assertThat(mvc.get().uri("/api/location/drivers/me/demand").with(as("7", "ROLE_RIDER"))).hasStatus(403);
        assertThat(List.of(Demand.level(100), Demand.level(140), Demand.level(150))).containsExactly(1, 2, 3);
    }

    private String busy(String driver) {
        return new String(mvc.get().uri("/api/location/drivers/me/demand").with(as(driver, "ROLE_DRIVER")).exchange().getResponse().getContentAsByteArray());
    }

    @Test
    void onlyServicesAskWhereACarIs() {
        online(1);
        assertThat(mvc.get().uri("/api/location/places/1").with(SERVICE)).hasStatusOk().bodyJson().extractingPath("$.position.latitude").asNumber().satisfies(n -> assertThat(n.doubleValue()).isBetween(28.6138, 28.6140));
        assertThat(mvc.get().uri("/api/location/places/77").with(SERVICE)).hasStatus(404);
        assertThat(mvc.get().uri("/api/location/places/1").with(as("7", "ROLE_RIDER"))).hasStatus(403);
    }
}
