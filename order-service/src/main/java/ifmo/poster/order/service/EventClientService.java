package ifmo.poster.order.service;

import ifmo.poster.contracts.event.EventBriefDto;
import ifmo.poster.contracts.event.ReserveTicketsRequest;
import ifmo.poster.contracts.event.TicketReservationDto;
import ifmo.poster.contracts.exception.ResourceNotFoundException;
import ifmo.poster.order.client.ClientFallbackSupport;
import ifmo.poster.order.client.EventClient;
import ifmo.poster.order.config.ClientsProperties;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class EventClientService {

    private final EventClient eventClient;
    private final ClientsProperties clientsProperties;

    @Retry(name = "eventService")
    @CircuitBreaker(name = "eventService", fallbackMethod = "getByIdFallback")
    public Mono<EventBriefDto> getById(Long eventId) {
        return eventClient.getById(eventId);
    }

    @Retry(name = "eventService")
    @CircuitBreaker(name = "eventService", fallbackMethod = "reserveFallback")
    public Mono<TicketReservationDto> reserve(ReserveTicketsRequest request) {
        return eventClient.reserve(request);
    }

    @Retry(name = "eventService")
    @CircuitBreaker(name = "eventService", fallbackMethod = "cancelReservationFallback")
    public Mono<Void> cancelReservation(String reservationId) {
        return eventClient.cancelReservation(reservationId)
                .onErrorResume(ResourceNotFoundException.class, ignored -> Mono.empty());
    }

    private Mono<EventBriefDto> getByIdFallback(Long eventId, Throwable cause) {
        return ClientFallbackSupport.unavailableOrPropagate(
                clientsProperties.eventService().serviceId(),
                "eventId=" + eventId,
                cause
        );
    }

    private Mono<TicketReservationDto> reserveFallback(ReserveTicketsRequest request, Throwable cause) {
        return ClientFallbackSupport.unavailableOrPropagate(
                clientsProperties.eventService().serviceId(),
                "eventId=" + request.eventId(),
                cause
        );
    }

    private Mono<Void> cancelReservationFallback(String reservationId, Throwable cause) {
        return ClientFallbackSupport.unavailableOrPropagate(
                clientsProperties.eventService().serviceId(),
                "reservationId=" + reservationId,
                cause
        );
    }
}
