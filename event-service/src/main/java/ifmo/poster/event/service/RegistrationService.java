package ifmo.poster.event.service;

import ifmo.poster.contracts.enums.EventStatus;
import ifmo.poster.contracts.exception.ConflictException;
import ifmo.poster.contracts.exception.ResourceNotFoundException;
import ifmo.poster.contracts.support.Pagination;
import ifmo.poster.event.dto.CreateRegistrationRequest;
import ifmo.poster.event.dto.RegistrationResponse;
import ifmo.poster.event.dto.UpdateRegistrationRequest;
import ifmo.poster.event.entity.EventRegistration;
import ifmo.poster.event.mapper.RegistrationMapper;
import ifmo.poster.event.repository.EventRegistrationRepository;
import ifmo.poster.security.AuthenticatedUser;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;
import reactor.util.function.Tuple2;

@Service
@RequiredArgsConstructor
public class RegistrationService {

    private final EventRegistrationRepository registrationRepository;
    private final EventService eventService;
    private final TransactionalOperator transactionalOperator;
    private final Validator validator;

    public Mono<RegistrationResponse> create(CreateRegistrationRequest request) {
        Mono<RegistrationResponse> pipeline = eventService.requireEvent(request.eventId())
                .flatMap(event -> {
                    if (event.getStatus() != EventStatus.ACTIVE) {
                        return Mono.error(new ConflictException(
                                "Регистрация невозможна, так как событие не активно: eventId=" + request.eventId()
                        ));
                    }
                    return Mono.just(event);
                })
                .then(registrationRepository.existsByUserIdAndEventId(request.userId(), request.eventId()))
                .flatMap(exists -> {
                    if (Boolean.TRUE.equals(exists)) {
                        return Mono.error(new ConflictException(
                                "Регистрация уже существует для userId=" + request.userId()
                                        + ", eventId=" + request.eventId()
                        ));
                    }

                    EventRegistration entity = RegistrationMapper.toEntity(request);
                    validateOrThrow(entity);

                    return registrationRepository.save(entity);
                })
                .map(RegistrationMapper::toResponse);

        return transactionalOperator.transactional(pipeline);
    }

    public Mono<RegistrationResponse> getById(Long id) {
        return requireRegistration(id).map(RegistrationMapper::toResponse);
    }

    public Mono<Tuple2<List<RegistrationResponse>, Long>> findAll(
            Long eventId,
            Long userId,
            int page,
            int size,
            AuthenticatedUser actor
    ) {
        Long effectiveUserId = actor.isAdmin() ? userId : actor.id();
        long offset = Pagination.offset(page, size);
        Mono<List<RegistrationResponse>> items = registrationRepository
                .findFilteredPaged(eventId, effectiveUserId, size, offset)
                .map(RegistrationMapper::toResponse)
                .collectList();
        Mono<Long> total = registrationRepository.countFiltered(eventId, effectiveUserId);
        return Mono.zip(items, total);
    }

    public Mono<RegistrationResponse> update(
            Long id,
            UpdateRegistrationRequest request,
            AuthenticatedUser actor
    ) {
        return requireRegistration(id)
                .flatMap(registration -> {
                    if (!actor.isAdmin() && !actor.owns(registration.getUserId())) {
                        return Mono.error(new AccessDeniedException("Нельзя управлять чужой регистрацией"));
                    }
                    RegistrationMapper.updateEntity(registration, request);
                    validateOrThrow(registration);
                    return registrationRepository.save(registration);
                })
                .map(RegistrationMapper::toResponse);
    }

    public Mono<Void> delete(Long id, AuthenticatedUser actor) {
        return requireRegistration(id)
                .flatMap(registration -> {
                    if (!actor.isAdmin() && !actor.owns(registration.getUserId())) {
                        return Mono.error(new AccessDeniedException("Нельзя управлять чужой регистрацией"));
                    }
                    return registrationRepository.deleteById(id);
                });
    }

    private Mono<EventRegistration> requireRegistration(Long id) {
        return registrationRepository.findById(id)
                .switchIfEmpty(Mono.error(new ResourceNotFoundException("Регистрация не найдена: id=" + id)));
    }

    private void validateOrThrow(Object obj) {
        Set<ConstraintViolation<Object>> violations = validator.validate(obj);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                    .collect(Collectors.joining("; "));
            throw new ConstraintViolationException(message, violations);
        }
    }
}
