package ifmo.poster.user.service;

import ifmo.poster.contracts.exception.ResourceNotFoundException;
import ifmo.poster.contracts.support.Pagination;
import ifmo.poster.security.AuthenticatedUser;
import ifmo.poster.user.dto.CreateNotificationRequest;
import ifmo.poster.user.dto.NotificationResponse;
import ifmo.poster.user.dto.UpdateNotificationRequest;
import ifmo.poster.user.entity.Notification;
import ifmo.poster.user.entity.User;
import ifmo.poster.user.mapper.NotificationMapper;
import ifmo.poster.user.repository.NotificationRepository;
import ifmo.poster.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final TransactionTemplate transactionTemplate;

    public Mono<NotificationResponse> create(CreateNotificationRequest request) {
        return Mono.fromCallable(() -> transactionTemplate.execute(status -> {
                    User user = requireUser(request.userId());
                    Notification saved = notificationRepository.save(
                            NotificationMapper.toEntity(request, user)
                    );
                    return NotificationMapper.toResponse(saved);
                }))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<NotificationResponse> getById(Long id) {
        return Mono.fromCallable(() -> NotificationMapper.toResponse(requireNotification(id)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<Page<NotificationResponse>> findAll(Long userId, int page, int size, AuthenticatedUser actor) {
        return Mono.fromCallable(() -> {
                    Pagination.validate(page, size);
                    Long effectiveUserId = actor.isAdmin() ? userId : actor.id();
                    Pageable pageable = PageRequest.of(page, size);
                    if (effectiveUserId != null) {
                        requireUser(effectiveUserId);
                        return notificationRepository
                                .findByUserIdOrderByCreatedAtDesc(effectiveUserId, pageable)
                                .map(NotificationMapper::toResponse);
                    }
                    if (!actor.isAdmin()) {
                        throw new AccessDeniedException("Нельзя просматривать чужие уведомления");
                    }
                    return notificationRepository.findAll(pageable).map(NotificationMapper::toResponse);
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<NotificationResponse> update(
            Long id,
            UpdateNotificationRequest request,
            AuthenticatedUser actor
    ) {
        return Mono.fromCallable(() -> transactionTemplate.execute(status -> {
                    Notification notification = requireNotification(id);
                    Long ownerId = notification.getUser().getId();
                    if (!actor.isAdmin() && !actor.owns(ownerId)) {
                        throw new AccessDeniedException("Нельзя просматривать чужие уведомления");
                    }
                    if (!actor.isAdmin()
                            && (!notification.getTitle().equals(request.title())
                            || !notification.getMessage().equals(request.message()))) {
                        throw new AccessDeniedException(
                                "Пользователь может изменять только статус прочтения уведомления"
                        );
                    }
                    NotificationMapper.updateEntity(notification, request);
                    return NotificationMapper.toResponse(notificationRepository.save(notification));
                }))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<Void> delete(Long id) {
        return Mono.<Void>fromRunnable(() -> transactionTemplate.executeWithoutResult(status -> {
                    requireNotification(id);
                    notificationRepository.deleteById(id);
                }))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private User requireUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Пользователь не найден: id=" + userId));
    }

    private Notification requireNotification(Long id) {
        return notificationRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Уведомление не найдено: id=" + id));
    }
}
