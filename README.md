# Location service

Knows where drivers are and who is available, and finds those who can be at a pickup soonest, using Redis GEO. Counts demand for higher prices, and keeps the queues at airports. Also finds routes, arrival times and places.

Part of a ride-hailing backend built from microservices. [uber-springboot-platform](https://github.com/vdroid1331/uber-springboot-platform) has the overview, the infrastructure and the scripts that start everything.

## API

Every call needs a token, which this service checks itself. Riders and drivers are identified by the token, never by an ID in the request.

| Path | Who |
|---|---|
| `PUT /api/location/drivers/me/online` | A driver who is approved. The body is their position |
| `GET`, `DELETE /api/location/drivers/me/online` | A driver |
| `PUT /api/location/drivers/me/position` | A driver who is online. The app usually sends positions over the WebSocket instead |
| `GET /api/location/live` | Staff with `ride:view`. Every driver who is online: position, car type and ride |
| `GET /api/location/live/count` | Services. How many drivers are online |
| `GET /api/location/live/demand` | Staff with `ride:view`. Where riders asked for cars lately, and how much higher prices are there |
| `GET /api/location/drivers/me/demand` | A driver who is online: where many riders wait, up to 15 km away |
| `GET /api/location/drivers/me/queue` | A driver: their place in the queue of an airport |
| `GET /api/location/surge`, `/api/location/places/{driverId}` | Services |
| `POST /api/location/routes` | Services. Distance and time by car between two points |
| `GET /api/location/map/places?q=` | Riders and drivers. Places by name, those near `latitude` and `longitude` first |
| `GET /api/location/map/address?latitude=&longitude=` | Riders and drivers. The nearest known address |
| `POST /api/location/map/route` | Riders and drivers. A route with the line to draw, through the stops in `via` (up to 10) |

Each person can make 60 `map` requests a minute.

## Routes

`RouteProvider` is the interface to the map. The implementation uses [OSRM](https://project-osrm.org/), an open-source router for OpenStreetMap data. If it has no answer within 3 seconds, the route is estimated from the straight line and marked `estimated`.

`OSRM_URL` defaults to OSRM's public demo server, which receives the coordinates and is meant for development only. Use your own server for anything else, or set it to nothing to always estimate.

## Places

`PlaceProvider` is the interface to the place search. The implementation uses [Photon](https://github.com/komoot/photon), which searches OpenStreetMap data. `PHOTON_URL` defaults to the public demo server, for development only. The apps never call it themselves, so it does not see who is asking. Without it, places can still be chosen on the map.

## Events

| Topic | What happens |
|---|---|
| `ride.requested` | Counts for the demand. Answers with `ride.candidates`: available drivers with the right car who take this kind of ride, with the time they need to the pickup. At an airport, those at the front of the queue |
| `ride.status` | A driver on a ride is not available until it ends |
| `driver.position` | Saves the position. During a ride it is passed on as `driver.location`, for the rider, with the time of arrival |
| `driver.trip` | Where the driver goes next, over which stops, and which riders follow the car |
| `driver.profile` | Only approved drivers with a car, who are not suspended, can be online |

Redis has one GEO set of available drivers per car type. Each change is one Lua script, so the sets always match the rest. A driver who sends no position for 30 seconds goes offline.

## Demand and zones

The map is divided into cells of 0.02 degrees. A cell counts the requests of the last 5 minutes in it and its neighbours, and the free cars within 3.5 km. With at least 3 requests and more requests than cars, prices rise in steps of 10 %, up to double. Booking applies the limit of the city.

Drivers see the same cells on their map, with a level from 1 (enough cars) to 3 (by far too few). They are counted once for all drivers and kept for 20 seconds. Cells with fewer than 3 requests are left out, so that nobody can find a single rider.

Zones come from the booking service every 15 seconds. A free driver in an `AIRPORT` zone joins its queue, and loses the place by leaving or going offline.

API docs: `/swagger-ui.html` while it runs.

## Run

Java 25 and Docker are needed, and [UberSpringboot-Common](https://github.com/vdroid1331/UberSpringboot-Common) cloned next to this folder as `UberCommon`. It uses Redis and Kafka.

```bash
./gradlew build
```

builds it and runs the tests, which start their own containers. To run it with everything else, use `scripts/start-all.sh` in the platform repo. It listens on port 7777.
