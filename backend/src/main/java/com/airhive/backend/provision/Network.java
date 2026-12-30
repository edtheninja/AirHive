package com.airhive.backend.provision;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.core.io.ClassPathResource;

record Network(List<Station> stations, List<Model> models, List<Sector> sectors) {
    record Station(String code, String icao, String name, String city, double lat, double lon) {}
    record Model(String code, String maker, String name, int seats, int crew) {}
    record Sector(String from, String to, int km, int minutes) {}
    record Tail(String registration, String type, boolean grounded) {}
    record Leg(String number, String tail, Sector sector, LocalDateTime departure) {
        LocalDateTime arrival() { return departure.plusMinutes(sector.minutes()); }
    }

    static Network india() throws IOException {
        var stations = new ArrayList<Station>();
        var file = new ClassPathResource("provision/india.psv");
        for (String line : file.getContentAsString(StandardCharsets.UTF_8).lines().toList()) {
            String[] p = line.split("\\|", -1);
            require(p.length == 6, "airport field count");
            stations.add(new Station(p[0], p[1], p[2], p[3], Double.parseDouble(p[4]), Double.parseDouble(p[5])));
        }
        // Capacities describe fictional AirHive layouts, not certified limits.
        var models = List.of(new Model("A20N","Airbus","A320neo",180,6),
                new Model("A21N","Airbus","A321neo",210,7),
                new Model("B38M","Boeing","737 MAX 8",174,6),
                new Model("A359","Airbus","A350-900",300,12),
                new Model("B788","Boeing","787-8",240,10),
                new Model("B77W","Boeing","777-300ER",340,14),
                new Model("AT76","ATR","72-600",70,4),
                new Model("E190","Embraer","E190",96,4));
        var sectors = new ArrayList<Sector>();
        Station hub = stations.stream().filter(a -> a.code.equals("DEL")).findFirst().orElseThrow();
        for (Station a : stations) {
            if (a == hub) continue;
            int km = distance(hub, a);
            int minutes = 35 + 5 * (int) Math.ceil(km / 60.0);
            sectors.add(new Sector(hub.code, a.code, km, minutes));
            sectors.add(new Sector(a.code, hub.code, km, minutes));
        }
        return new Network(stations, models, sectors);
    }

    static int distance(Station a, Station b) {
        double lat = Math.sin(Math.toRadians(a.lat - b.lat) / 2);
        double lon = Math.sin(Math.toRadians(a.lon - b.lon) / 2);
        double h = lat * lat + Math.cos(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat)) * lon * lon;
        return (int) Math.round(12742 * Math.asin(Math.sqrt(h)));
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new Provisioning.Rejected("invalid=1 Invalid dataset: " + reason);
    }

    void validate(List<Tail> fleet) {
        Set<String> codes = new HashSet<>(), icaos = new HashSet<>(), types = new HashSet<>();
        Set<String> routes = new HashSet<>(), tails = new HashSet<>();
        for (var a : stations) {
            require(a.code.matches("[A-Z]{3}") && codes.add(a.code)
                    && a.icao.matches("[A-Z]{4}") && icaos.add(a.icao)
                    && !a.name.isBlank() && !a.city.isBlank()
                    && Math.abs(a.lat) <= 90 && Math.abs(a.lon) <= 180, "airport " + a.code);
        }
        for (var m : models) {
            require(types.add(m.code) && m.seats > 0 && m.crew > 0, "model " + m.code);
        }
        for (var r : sectors) {
            require(codes.contains(r.from) && codes.contains(r.to) && !r.from.equals(r.to)
                    && routes.add(r.from + r.to) && r.km > 0 && r.minutes > 0, "route " + r.from + "-" + r.to);
        }
        for (var t : fleet) {
            require(types.contains(t.type) && tails.add(t.registration), "aircraft " + t.registration);
        }
    }

    static List<Tail> fleet() {
        var fleet = new ArrayList<Tail>();
        var types = List.of("A20N","A21N","B38M");
        for (int i = 0; i < 14; i++) {
            fleet.add(new Tail("SIM-AH-" + (101 + i), types.get(i % types.size()), i >= 12));
        }
        return fleet;
    }

    List<Leg> schedule(LocalDate start, int turn) {
        require(turn >= 30 && turn <= 180, "turnaround must be 30 to 180 minutes");
        var result = new ArrayList<Leg>();
        var fleet = fleet().stream().filter(t -> !t.grounded).toList();
        // Calendar-based selection keeps overlapping rolling windows identical.
        for (int day = 0; day < 30; day++) {
            LocalDate date = start.plusDays(day);
            for (int slot = 0; slot < 2; slot++) {
                long sequence = date.toEpochDay() * 2 + slot;
                String tail = fleet.get(Math.floorMod(sequence, fleet.size())).registration;
                int pair = Math.floorMod(sequence, sectors.size() / 2) * 2;
                String key = "AH" + date.format(DateTimeFormatter.BASIC_ISO_DATE) + slot;
                Leg out = new Leg(key + "1", tail, sectors.get(pair), date.atTime(7 + slot * 3, 0));
                Leg back = new Leg(key + "2", tail, sectors.get(pair + 1), out.arrival().plusMinutes(turn));
                require(out.sector.to.equals(back.sector.from) && back.sector.to.equals("DEL")
                        && back.arrival().toLocalDate().equals(date), "rotation " + key);
                result.add(out);
                result.add(back);
            }
        }
        return result;
    }
}
