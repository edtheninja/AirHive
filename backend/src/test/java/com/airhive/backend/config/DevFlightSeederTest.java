package com.airhive.backend.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.util.HashSet;

import org.junit.jupiter.api.Test;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.DataAccessResourceFailureException;

import com.airhive.backend.dto.FlightRequestDTO;
import com.airhive.backend.exception.DuplicateResourceException;
import com.airhive.backend.exception.FlightCreationConflictException;
import com.airhive.backend.repository.FlightRepository;
import com.airhive.backend.service.FlightService;

class DevFlightSeederTest {
    private final FlightRepository flights = mock(FlightRepository.class);
    private final FlightService service = mock(FlightService.class);
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(DevFlightSeeder.class)
            .withBean(FlightRepository.class, () -> flights)
            .withBean(FlightService.class, () -> service);

    private ApplicationContextRunner enabled() {
        return context.withPropertyValues("spring.profiles.active=dev", "airhive.seed.flights=true");
    }

    @Test
    void disabledByDefaultAndWhenExplicitlyFalse() {
        var dev = context.withPropertyValues("spring.profiles.active=dev");
        dev.run(ctx -> assertThat(ctx).doesNotHaveBean(DevFlightSeeder.class));
        dev.withPropertyValues("airhive.seed.flights=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(DevFlightSeeder.class));
    }

    @Test
    void enablingOutsideDevNeverRegistersSeeder() {
        var configured = context.withPropertyValues("airhive.seed.flights=true");
        configured.run(ctx -> assertThat(ctx).doesNotHaveBean(DevFlightSeeder.class));
        configured.withPropertyValues("spring.profiles.active=pilot")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(DevFlightSeeder.class));
    }

    @Test
    void enabledCreatesEachSampleOnlyOnceAcrossTwoStartups() {
        var numbers = new HashSet<String>();
        when(flights.existsByFlightNumber(anyString())).thenAnswer(call -> numbers.contains(call.getArgument(0)));
        when(service.createFlight(any())).thenAnswer(call -> {
            FlightRequestDTO request = call.getArgument(0);
            assertThat(numbers.add(request.getFlightNumber())).isTrue();
            return null;
        });
        for (int startup = 0; startup < 2; startup++) {
            enabled().run(ctx -> ctx.getBean(CommandLineRunner.class).run());
            assertThat(numbers).hasSize(3);
        }
        verify(service, times(3)).createFlight(any());
    }

    @Test
    void existingNumbersSkipCreation() {
        when(flights.existsByFlightNumber(anyString())).thenReturn(true);
        enabled().run(ctx -> ctx.getBean(CommandLineRunner.class).run());
        verifyNoInteractions(service);
    }

    @Test
    void scheduleConflictDoesNotPreventLaterSamples() {
        when(service.createFlight(any())).thenThrow(new FlightCreationConflictException("occupied"))
                .thenReturn(null);
        enabled().run(ctx -> ctx.getBean(CommandLineRunner.class).run());
        verify(service, times(3)).createFlight(any());
    }

    @Test
    void unexpectedFailuresEscapeTheRunner() {
        enabled().run(ctx -> {
            var runner = ctx.getBean(CommandLineRunner.class);
            for (var failure : new RuntimeException[] {
                    new DuplicateResourceException("unrelated duplicate"),
                    new DataAccessResourceFailureException("database unavailable"),
                    new IllegalStateException("configuration error") }) {
                doThrow(failure).when(service).createFlight(any());
                assertThatThrownBy(() -> runner.run()).isSameAs(failure);
            }
        });
    }
}
