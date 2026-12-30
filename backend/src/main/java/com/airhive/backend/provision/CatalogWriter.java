package com.airhive.backend.provision;

import com.airhive.backend.dto.*;
import com.airhive.backend.entity.AppUser;
import com.airhive.backend.notification.NotificationSeverity;
import com.airhive.backend.notification.NotificationType;
import com.airhive.backend.service.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

@Component
@Profile("provision")
class CatalogWriter {
    private final JdbcTemplate db;
    private final AirportService airports;
    private final AircraftTypeService types;
    private final RouteService routes;
    private final AircraftService aircraft;
    private final FlightService flights;
    private final BookingService bookings;
    private final NotificationService notices;

    CatalogWriter(JdbcTemplate db, AirportService airports, AircraftTypeService types, RouteService routes,
                  AircraftService aircraft, FlightService flights, BookingService bookings, NotificationService notices) {
        this.db = db;
        this.airports = airports;
        this.types = types;
        this.routes = routes;
        this.aircraft = aircraft;
        this.flights = flights;
        this.bookings = bookings;
        this.notices = notices;
    }

    private Long airport(String code) {
        return db.queryForObject("select id from airports where iata_code=?", Long.class, code);
    }

    void reference(Network network, Plan p) {
        for (var a : network.stations()) {
            p.add("airport:" + a.code(), () -> {
                var dto = new AirportRequestDTO();
                dto.setIataCode(a.code());
                dto.setIcaoCode(a.icao());
                dto.setName(a.name());
                dto.setCity(a.city());
                dto.setCountry("India");
                dto.setStatus("ACTIVE");
                dto.setTerminalCount(0);
                airports.createAirport(dto);
            }, """
                    select iata_code=? and icao_code=? and name=? and city=? and country='India'
                           and terminal_count=0 and status='ACTIVE'
                    from airports where upper(iata_code)=? or upper(icao_code)=?
                    """, a.code(), a.icao(), a.name(), a.city(), a.code(), a.icao());
        }
        for (var m : network.models()) {
            p.add("model:" + m.code(), () -> {
                var dto = new AircraftTypeRequestDTO();
                dto.setTypeCode(m.code());
                dto.setManufacturer(m.maker());
                dto.setModel(m.name());
                dto.setPassengerCapacity(m.seats());
                dto.setCrewCapacity(m.crew());
                types.createAircraftType(dto);
            }, """
                    select type_code=? and manufacturer=? and model=? and passenger_capacity=? and crew_capacity=?
                    from aircraft_types where upper(type_code)=?
                    """, m.code(), m.maker(), m.name(), m.seats(), m.crew(), m.code());
        }
        for (var r : network.sectors()) {
            p.add("route:" + r.from() + "-" + r.to(), () -> {
                var dto = new RouteRequestDTO();
                dto.setDepartureAirportId(airport(r.from()));
                dto.setArrivalAirportId(airport(r.to()));
                dto.setDistanceKm((double) r.km());
                dto.setEstimatedDurationMinutes(r.minutes());
                dto.setStatus("ACTIVE");
                routes.createRoute(dto);
            }, """
                    select r.distance_km=? and r.estimated_duration_minutes=? and r.status='ACTIVE'
                    from routes r join airports a on r.departure_airport_id=a.id
                    join airports b on r.arrival_airport_id=b.id where a.iata_code=? and b.iata_code=?
                    """, r.km(), r.minutes(), r.from(), r.to());
        }
    }

    void demo(List<Network.Leg> legs, int turn, AppUser actor, List<AppUser> owners, Plan p) {
        for (var tail : Network.fleet()) {
            String reg = tail.registration();
            String status = tail.grounded() ? "INACTIVE" : "ACTIVE";
            p.add(reg, () -> {
                var dto = new AircraftRequestDTO();
                dto.setRegistrationNumber(reg);
                dto.setAircraftTypeId(db.queryForObject("select id from aircraft_types where type_code=?",
                        Long.class, tail.type()));
                dto.setStatus(status);
                aircraft.createAircraft(dto);
            }, """
                    select a.registration_number=? and a.status=? and t.type_code=?
                    from aircraft a join aircraft_types t on a.aircraft_type_id=t.id
                    where upper(a.registration_number)=?
                    """, reg, status, tail.type(), reg);
            // V4 only stores work orders as text. Reserve two aircraft completely.
            if (tail.grounded()) {
                if (exists("select 1 from flight f join aircraft a on f.aircraft_id=a.id where a.registration_number=?", reg))
                    p.conflict("maintenance:" + reg);
                String order = "CHECK-" + reg;
                p.add(order, () -> db.update("""
                        insert into maintenance(order_number,aircraft,type,severity,due,progress,engineer)
                        values (?,?,'Inspection','Routine','Before return to service',0,'AirHive simulation')
                        """, order, reg), """
                        select aircraft=? and type='Inspection' and severity='Routine'
                            and due='Before return to service' and progress=0 and engineer='AirHive simulation'
                        from maintenance where order_number=?
                        """, reg, order);
            } else if (exists("select 1 from maintenance where upper(aircraft)=? and progress<100", reg)) {
                p.conflict("open work order:" + reg);
            } else {
                checkRotation(reg, legs, turn, p);
            }
        }

        for (int i = 1; i <= 42; i++) {
            String code = "AH-SIM-" + i;
            String name = "AirHive Crew " + i;
            String role = switch (i % 3) { case 1 -> "Captain"; case 2 -> "First Officer"; default -> "Cabin Crew"; };
            p.add(code, () -> db.update("""
                    insert into crew_members(crew_code,name,role,base,availability,rest_hours,next_flight,medical,initials)
                    values (?,?,?,'DEL','Available',24,'Unassigned','Simulation','AH')
                    """, code, name, role), """
                    select name=? and role=? and base='DEL' and availability='Available' and rest_hours=24
                        and next_flight='Unassigned' and medical='Simulation' and initials='AH'
                    from crew_members where crew_code=?
                    """, name, role, code);
        }
        for (Network.Leg leg : legs) schedule(leg, p);
        for (int i = 0; i < owners.size(); i++) reserve(legs.get(i * 2), owners.get(i), p);

        String title = "AirHive simulation ready";
        String body = "Review the demonstration schedule.";
        p.add("admin notification", () -> notices.createNotification(actor.getId(), NotificationType.SYSTEM,
                title, body, NotificationSeverity.INFO, null, null), """
                select message=? and type='SYSTEM' and severity='INFO' from notification where user_id=? and title=?
                """, body, actor.getId(), title);
    }

    private boolean exists(String query, Object... params) {
        return Boolean.TRUE.equals(db.queryForObject("select exists (" + query + ")", Boolean.class, params));
    }

    private record Movement(String from, String to, LocalDateTime departure, LocalDateTime arrival) {}

    // The window can overlap earlier runs. Check the union, including adjacent days.
    private void checkRotation(String registration, List<Network.Leg> legs, int turn, Plan plan) {
        var movements = new ArrayList<Movement>();
        var proposed = new HashSet<String>();
        for (var leg : legs) {
            if (registration.equals(leg.tail())) {
                proposed.add(leg.number());
                movements.add(new Movement(leg.sector().from(), leg.sector().to(), leg.departure(), leg.arrival()));
            }
        }
        db.query("""
                select f.flight_number, d.iata_code, b.iata_code, f.scheduled_departure, f.scheduled_arrival
                from flight f join aircraft a on f.aircraft_id=a.id
                join airports d on f.departure_airport_id=d.id join airports b on f.arrival_airport_id=b.id
                where a.registration_number=?
                """, row -> {
            // schedule() checks the full identity of every proposed key separately.
            if (!proposed.contains(row.getString(1))) {
                movements.add(new Movement(row.getString(2), row.getString(3),
                        row.getObject(4, LocalDateTime.class), row.getObject(5, LocalDateTime.class)));
            }
        }, registration);
        movements.sort(Comparator.comparing(Movement::departure));
        String station = "DEL";
        LocalDateTime ready = LocalDateTime.MIN;
        for (var move : movements) {
            if (!station.equals(move.from()) || move.departure().isBefore(ready)
                    || !move.departure().isBefore(move.arrival())) {
                plan.conflict("aircraft rotation:" + registration);
                return;
            }
            station = move.to();
            ready = move.arrival().plusMinutes(turn);
        }
        if (!station.equals("DEL")) plan.conflict("aircraft rotation:" + registration);
    }

    private void schedule(Network.Leg leg, Plan p) {
        var r = leg.sector();
        p.add(leg.number(), () -> {
            var dto = new FlightRequestDTO();
            dto.setFlightNumber(leg.number());
            dto.setAircraftId(db.queryForObject("select id from aircraft where registration_number=?",
                    Long.class, leg.tail()));
            dto.setDepartureAirportId(airport(r.from()));
            dto.setArrivalAirportId(airport(r.to()));
            dto.setRouteId(db.queryForObject("select id from routes where departure_airport_id=? and arrival_airport_id=?",
                    Long.class, dto.getDepartureAirportId(), dto.getArrivalAirportId()));
            dto.setScheduledDeparture(leg.departure());
            dto.setScheduledArrival(leg.arrival());
            dto.setStatus("SCHEDULED");
            flights.createFlight(dto);
        }, """
                select f.status='SCHEDULED' and a.registration_number=? and f.scheduled_departure=?
                    and f.scheduled_arrival=? and d.iata_code=? and b.iata_code=?
                    and r.departure_airport_id=d.id and r.arrival_airport_id=b.id
                from flight f join aircraft a on f.aircraft_id=a.id join routes r on f.route_id=r.id
                    join airports d on f.departure_airport_id=d.id join airports b on f.arrival_airport_id=b.id
                where f.flight_number=?
                """, leg.tail(), leg.departure(), leg.arrival(), r.from(), r.to(), leg.number());
    }

    private void reserve(Network.Leg leg, AppUser owner, Plan p) {
        String code = "SIM-" + leg.number();
        String label = "AirHive Guest " + leg.number();
        String route = leg.sector().from() + "-" + leg.sector().to();
        String key = "reservation:" + leg.number();
        var existing = db.queryForList("""
                select b.user_id=? and f.flight_number=? and b.flight=f.flight_number and b.route=?
                    and b.travel_date=? and b.status='CONFIRMED' and b.cabin='ECONOMY'
                    and p.user_id=b.user_id and p.seat=b.seat and p.flight=b.flight and p.route=b.route and p.name=b.passenger
                from bookings b left join flight f on b.flight_id=f.id
                left join passengers p on p.passenger_code=? where b.passenger=?
                """, Boolean.class, owner.getId(), leg.number(), route, leg.departure().toLocalDate(), code, label);
        if (!existing.isEmpty()) {
            if (existing.size() == 1 && Boolean.TRUE.equals(existing.getFirst())) p.skipped += 2;
            else p.conflict(key);
            return;
        }
        if (exists("select 1 from passengers where passenger_code=?", code)
                || exists("select 1 from bookings b join flight f on b.flight_id=f.id where f.flight_number=?", leg.number())) {
            p.conflict(key);
            return;
        }
        p.actions.add(() -> {
            var dto = new CreateBookingRequestDTO();
            dto.setFlightId(db.queryForObject("select id from flight where flight_number=?", Long.class, leg.number()));
            dto.setPassenger(label);
            dto.setCabin("ECONOMY");
            bookings.createBooking(dto, owner.getId());
        });
        p.actions.add(() -> {
            int count = db.update("""
                    insert into passengers(passenger_code,name,flight,route,seat,bags,checked_in,tier,user_id)
                    select ?,passenger,flight,route,seat,0,false,'Blue',user_id from bookings
                    where passenger=? and user_id=? and flight_id is not null
                    """, code, label, owner.getId());
            if (count != 1) throw new IllegalStateException("Booking reconciliation failed");
        });
    }
}
