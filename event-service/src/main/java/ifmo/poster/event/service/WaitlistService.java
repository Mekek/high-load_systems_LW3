package ifmo.poster.event.service;

import ifmo.poster.contracts.enums.EventStatus;
import ifmo.poster.contracts.enums.WaitlistStatus;
import ifmo.poster.contracts.exception.ConflictException;
import ifmo.poster.contracts.exception.ResourceNotFoundException;
import ifmo.poster.contracts.support.Pagination;
import ifmo.poster.event.dto.CreateWaitlistRequest;
import ifmo.poster.event.dto.UpdateWaitlistRequest;
import ifmo.poster.event.dto.WaitlistResponse;
import ifmo.poster.event.entity.TicketWaitlist;
import ifmo.poster.event.mapper.WaitlistMapper;
import ifmo.poster.event.repository.TicketWaitlistRepository;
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
public class WaitlistService {

    private final TicketWaitlistRepository waitlistRepository;
    private final EventService eventService;
    private final TicketTypeService ticketTypeService;
    private final TransactionalOperator transactionalOperator;
    private final Validator validator;

    public Mono<WaitlistResponse> create(CreateWaitlistRequest request) {
        Mono<WaitlistResponse> pipeline = eventService.requireEvent(request.eventId())
                .flatMap(event -> {
                    if (event.getStatus() != EventStatus.ACTIVE) {
                        return Mono.error(new ConflictException(
                                "Регистрация невозможна, так как событие не активно: eventId=" + request.eventId()
                        ));
                    }
                    return Mono.just(event);
                })
                .then(ticketTypeService.requireTicketType(request.ticketTypeId()))
                .then(waitlistRepository.findByUserIdAndEventIdAndTicketTypeIdAndStatus(
                        request.userId(),
                        request.eventId(),
                        request.ticketTypeId(),
                        WaitlistStatus.WAITING
                ))
                .flatMap(existing -> Mono.<TicketWaitlist>error(new ConflictException(
                        "Активная запись waitlist уже существует"
                )))
                .switchIfEmpty(Mono.defer(() -> {
                    TicketWaitlist entity = WaitlistMapper.toEntity(request);
                    validateOrThrow(entity);
                    return waitlistRepository.save(entity);
                }))
                .map(WaitlistMapper::toResponse);

        return transactionalOperator.transactional(pipeline);
    }

    public Mono<WaitlistResponse> getById(Long id) {
        return requireWaitlist(id).map(WaitlistMapper::toResponse);
    }

    public Mono<Tuple2<List<WaitlistResponse>, Long>> findAll(
            Long eventId,
            Long userId,
            int page,
            int size,
            AuthenticatedUser actor
    ) {
        Long effectiveUserId = actor.isAdmin() ? userId : actor.id();
        long offset = Pagination.offset(page, size);
        Mono<List<WaitlistResponse>> items = waitlistRepository
                .findFilteredPaged(eventId, effectiveUserId, size, offset)
                .map(WaitlistMapper::toResponse)
                .collectList();
        Mono<Long> total = waitlistRepository.countFiltered(eventId, effectiveUserId);
        return Mono.zip(items, total);
    }

    public Mono<WaitlistResponse> update(Long id, UpdateWaitlistRequest request, AuthenticatedUser actor) {
        return requireWaitlist(id)
                .flatMap(waitlist -> {
                    if (!actor.isAdmin() && !actor.owns(waitlist.getUserId())) {
                        return Mono.error(new AccessDeniedException("Нельзя управлять чужим листом ожидания"));
                    }
                    if (!actor.isAdmin() && request.status() != WaitlistStatus.CANCELLED) {
                        return Mono.error(new AccessDeniedException(
                                "Пользователь может изменить статус заявки только на CANCELLED"
                        ));
                    }
                    WaitlistMapper.updateEntity(waitlist, request);
                    validateOrThrow(waitlist);
                    return waitlistRepository.save(waitlist);
                })
                .map(WaitlistMapper::toResponse);
    }

    public Mono<Void> delete(Long id, AuthenticatedUser actor) {
        return requireWaitlist(id)
                .flatMap(waitlist -> {
                    if (!actor.isAdmin() && !actor.owns(waitlist.getUserId())) {
                        return Mono.error(new AccessDeniedException("Нельзя управлять чужим листом ожидания"));
                    }
                    return waitlistRepository.deleteById(id);
                });
    }

    private Mono<TicketWaitlist> requireWaitlist(Long id) {
        return waitlistRepository.findById(id)
                .switchIfEmpty(Mono.error(new ResourceNotFoundException("Запись waitlist не найдена: id=" + id)));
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
