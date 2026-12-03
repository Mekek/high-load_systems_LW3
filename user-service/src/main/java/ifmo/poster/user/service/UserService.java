package ifmo.poster.user.service;

import ifmo.poster.contracts.enums.Role;
import ifmo.poster.contracts.user.UserDto;
import ifmo.poster.user.dto.ChangePasswordRequest;
import ifmo.poster.user.dto.CreateUserRequest;
import ifmo.poster.user.dto.UpdateUserRequest;
import ifmo.poster.user.dto.UpdateUserStatusRequest;
import ifmo.poster.user.dto.UserResponse;
import ifmo.poster.user.entity.User;
import ifmo.poster.contracts.exception.ConflictException;
import ifmo.poster.contracts.exception.ResourceNotFoundException;
import ifmo.poster.user.exception.AuthenticationFailedException;
import ifmo.poster.user.mapper.UserMapper;
import ifmo.poster.user.repository.NotificationRepository;
import ifmo.poster.user.repository.UserRepository;
import ifmo.poster.contracts.support.Pagination;
import ifmo.poster.security.AuthenticatedUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final TransactionTemplate transactionTemplate;
    private final PasswordEncoder passwordEncoder;

    @PersistenceContext
    private EntityManager entityManager;

    public Mono<UserResponse> create(CreateUserRequest request) {
        return Mono.fromCallable(() -> transactionTemplate.execute(status -> createOne(request)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<List<UserResponse>> createBulk(List<CreateUserRequest> requests) {
        return Mono.fromCallable(() -> transactionTemplate.execute(status -> {
                    assertUniqueWithinBatch(requests);
                    List<UserResponse> created = new ArrayList<>(requests.size());
                    for (CreateUserRequest request : requests) {
                        created.add(createOne(request));
                    }
                    return created;
                }))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<Void> clearAllData() {
        return Mono.<Void>fromRunnable(() -> transactionTemplate.executeWithoutResult(status -> {
                        entityManager.createNativeQuery(
                                        "TRUNCATE TABLE notifications RESTART IDENTITY CASCADE")
                                .executeUpdate();
                        entityManager.createNativeQuery(
                                        "TRUNCATE TABLE revoked_refresh_tokens")
                                .executeUpdate();
                        entityManager.createNativeQuery(
                                        "DELETE FROM users WHERE username <> 'admin'")
                                .executeUpdate();
                }))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<UserResponse> getById(Long id) {
        return Mono.fromCallable(() -> UserMapper.toResponse(requireUser(id)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<UserDto> getContractById(Long id) {
        return Mono.fromCallable(() -> UserMapper.toContract(requireUser(id)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<Page<UserResponse>> findAll(int page, int size) {
        return Mono.fromCallable(() -> {
                    Pagination.validate(page, size);
                    Pageable pageable = PageRequest.of(page, size);
                    return userRepository.findAll(pageable).map(UserMapper::toResponse);
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<UserResponse> update(Long id, UpdateUserRequest request, AuthenticatedUser actor) {
        return Mono.fromCallable(() -> transactionTemplate.execute(status -> {
                    User user = requireUser(id);
                    if (!actor.isAdmin() && request.role() != user.getRole()) {
                        throw new AccessDeniedException("Пользователь не может менять собственную роль");
                    }
                    assertUnique(request.userName(), request.email(), id);
                    String previousUserName = user.getUserName();
                    Role previousRole = user.getRole();
                    UserMapper.updateEntity(user, request);
                    if (!previousUserName.equals(user.getUserName()) || previousRole != user.getRole()) {
                        user.incrementTokenVersion();
                    }
                    return UserMapper.toResponse(userRepository.save(user));
                }))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<UserResponse> updateStatus(Long id, UpdateUserStatusRequest request) {
        return Mono.fromCallable(() -> transactionTemplate.execute(status -> {
                    User user = requireUser(id);
                    boolean enabled = request.enabled();
                    boolean locked = request.locked();
                    if (user.isEnabled() != enabled || user.isLocked() != locked) {
                        user.setEnabled(enabled);
                        user.setLocked(locked);
                        user.incrementTokenVersion();
                    }
                    return UserMapper.toResponse(userRepository.save(user));
                }))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<Void> changePassword(Long id, ChangePasswordRequest request) {
        return Mono.<Void>fromRunnable(() -> transactionTemplate.executeWithoutResult(status -> {
                    User user = requireUser(id);
                    if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
                        throw new AuthenticationFailedException("Неверный текущий пароль");
                    }
                    user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
                    user.incrementTokenVersion();
                    userRepository.save(user);
                }))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<Void> delete(Long id) {
        return Mono.<Void>fromRunnable(() -> transactionTemplate.executeWithoutResult(status -> {
                    requireUser(id);
                    notificationRepository.deleteByUserId(id);
                    userRepository.deleteById(id);
                }))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private UserResponse createOne(CreateUserRequest request) {
        assertUnique(request.userName(), request.email(), null);
        User saved = userRepository.save(UserMapper.toEntity(
                request,
                passwordEncoder.encode(request.password())
        ));
        return UserMapper.toResponse(saved);
    }

    private User requireUser(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Пользователь не найден: id=" + id));
    }

    private void assertUniqueWithinBatch(List<CreateUserRequest> requests) {
        Set<String> names = new HashSet<>();
        Set<String> emails = new HashSet<>();
        for (CreateUserRequest request : requests) {
            String userName = request.userName().trim().toLowerCase(Locale.ROOT);
            if (!names.add(userName)) {
                throw new ConflictException("Дубликат имени пользователя в запросе: " + request.userName());
            }
            if (request.email() == null || request.email().isBlank()) {
                continue;
            }
            String email = request.email().trim().toLowerCase(Locale.ROOT);
            if (!emails.add(email)) {
                throw new ConflictException("Дубликат email в запросе: " + request.email());
            }
        }
    }

    private void assertUnique(String userName, String email, Long currentUserId) {
        userRepository.findByUserName(userName)
                .filter(existing -> currentUserId == null || !existing.getId().equals(currentUserId))
                .ifPresent(existing -> {
                    throw new ConflictException("Имя пользователя уже занято: " + userName);
                });

        if (email == null || email.isBlank()) {
            return;
        }

        userRepository.findByEmail(email.trim())
                .filter(existing -> currentUserId == null || !existing.getId().equals(currentUserId))
                .ifPresent(existing -> {
                    throw new ConflictException("Email уже занят: " + email);
                });
    }
}
