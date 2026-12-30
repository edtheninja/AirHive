package com.airhive.backend.provision;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NetworkTest {
    private final Network india = Network.india();
    private final LocalDate first = LocalDate.of(2031, 12, 18);

    NetworkTest() throws IOException {}

    @Test
    void validatesCatalogAndBothDirections() {
        india.validate(Network.fleet());
        assertEquals(25, india.stations().size());
        assertEquals(8, india.models().size());
        assertEquals(48, india.sectors().size());
        for (var r : india.sectors()) {
            assertTrue(india.sectors().contains(new Network.Sector(r.to(), r.from(), r.km(), r.minutes())));
        }
        assertTrue(india.sectors().getFirst().km() > 1100 && india.sectors().getFirst().km() < 1200);
    }

    private void invalid(Network.Sector... routes) {
        var broken = new Network(india.stations(), india.models(), List.of(routes));
        assertThrows(Provisioning.Rejected.class, () -> broken.validate(Network.fleet()));
    }

    @Test
    void rejectsUnknownAirport() {
        invalid(new Network.Sector("DEL", "ZZZ", 150, 50));
    }

    @Test
    void rejectsSelfRoute() {
        invalid(new Network.Sector("DEL", "DEL", 150, 50));
    }

    @Test
    void rejectsDuplicateRoute() {
        var r = india.sectors().getFirst();
        invalid(r, r);
    }

    @Test
    void rejectsDuplicateRegistrationEvenAcrossTypes() {
        var fleet = Network.fleet();
        fleet.add(new Network.Tail(fleet.getFirst().registration(), "E190", false));
        assertThrows(Provisioning.Rejected.class, () -> india.validate(fleet));
    }

    @Test
    void rollingWindowsHaveIdenticalSharedLegs() {
        var legs = india.schedule(first, 60);
        assertEquals(legs.subList(4,120), india.schedule(first.plusDays(1),60).subList(0,116));
    }

    @Test
    void rejectsUnsafeTurnaround() {
        assertThrows(Provisioning.Rejected.class, () -> india.schedule(first, 29));
        assertThrows(Provisioning.Rejected.class, () -> india.schedule(first, 181));
    }

    @Test
    void rotationsRespectMaintenanceContinuityAndTurnaroundAcrossYearBoundary() {
        for (int turn : List.of(30,60,180)) {
            var legs = india.schedule(first, turn);
            assertEquals(120, legs.size());
            var numbers = new HashSet<String>();
            var last = new HashMap<String, Network.Leg>();
            var active = Network.fleet().stream().filter(t -> !t.grounded()).map(Network.Tail::registration).toList();
            for (var leg : legs) {
                assertTrue(numbers.add(leg.number()));
                assertTrue(active.contains(leg.tail()));
                assertTrue(leg.departure().isBefore(leg.arrival()));
                assertTrue(india.sectors().contains(leg.sector()));
                var prev = last.put(leg.tail(), leg);
                assertEquals(prev == null ? "DEL" : prev.sector().to(), leg.sector().from());
                if (prev != null) assertFalse(prev.arrival().plusMinutes(turn).isAfter(leg.departure()));
            }
            assertEquals(12, last.size());
            for (var leg : last.values()) assertEquals("DEL", leg.sector().to());
        }
    }
}
