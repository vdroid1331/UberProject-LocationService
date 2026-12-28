# Location service

Knows where drivers are and who is available, and finds the nearest ones for a ride, using Redis GEO. Also finds routes and arrival times.

Part of a ride-hailing backend built from microservices. [uber-springboot-platform](https://github.com/vdroid1331/uber-springboot-platform) has the overview, the infrastructure and the scripts that start everything.

## API

Every call needs a token, which this service checks itself. Riders and drivers are identified by the token, never by an ID in the request.

| Path | Who |
|---|---|
| `PUT /api/location/drivers/me/online` | A driver who is approved. The body is their position |
| `DELETE /api/location/drivers/me/online` | A driver |
| `PUT /api/location/drivers/me/position` | A driver who is online. The app usually sends positions over the WebSocket instead |
| `POST /api/location/routes` | Services. Distance and time by car between two points |

## Routes

`RouteProvider` is the interface to the map. The implementation uses [OSRM](https://project-osrm.org/), an open-source router for OpenStreetMap data. If it has no answer within 3 seconds, the route is estimated from the straight line and marked `estimated`.

`OSRM_URL` defaults to OSRM's public demo server, which receives the coordinates and is meant for development only. Use your own server for anything else, or set it to nothing to always estimate.

## Events

| Topic | What happens |
|---|---|
| `ride.requested` | Answers with `ride.candidates`: the nearest 10 available drivers with the right car |
| `ride.status` | A driver on a ride is not available until it ends |
| `driver.position` | Saves the position. During a ride it is passed on as `driver.location`, for the rider, with the time of arrival |
| `driver.profile` | Only approved drivers with a car can be online |

Redis has one GEO set of available drivers per car type. Each change is one Lua script, so the sets always match the rest. A driver who sends no position for 30 seconds goes offline.

API docs: `/swagger-ui.html` while it runs.

## Run

Java 25 and Docker are needed, and [UberSpringboot-Common](https://github.com/vdroid1331/UberSpringboot-Common) cloned next to this folder as `UberCommon`. It uses Redis and Kafka.

```bash
./gradlew build
```

builds it and runs the tests, which start their own containers. To run it with everything else, use `scripts/start-all.sh` in the platform repo. It listens on port 7777.
