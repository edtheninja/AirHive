
package com.airhive.backend.service;

import java.util.List;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.airhive.backend.dto.CreateUserRequest;
import com.airhive.backend.dto.UpdateUserRoleRequest;
import com.airhive.backend.dto.UpdateUserStatusRequest;
import com.airhive.backend.dto.UserResponse;
import com.airhive.backend.entity.AppUser;
import com.airhive.backend.entity.Role;
import com.airhive.backend.entity.UserAuditLog;
import com.airhive.backend.exception.DuplicateResourceException;
import com.airhive.backend.exception.LastAdminException;
import com.airhive.backend.exception.ResourceNotFoundException;
import com.airhive.backend.repository.AppUserRepository;
import com.airhive.backend.repository.GovernanceLockRepository;
import com.airhive.backend.repository.UserAuditLogRepository;

@Service
public class UserManagementService {

    private static final long GOVERNANCE_LOCK_ID = 1L;

    private final AppUserRepository appUserRepository;
    private final PasswordEncoder passwordEncoder;
    private final GovernanceLockRepository governanceLockRepository;
    private final UserAuditLogRepository userAuditLogRepository;

    public UserManagementService(
            AppUserRepository appUserRepository,
            PasswordEncoder passwordEncoder,
            GovernanceLockRepository governanceLockRepository,
            UserAuditLogRepository userAuditLogRepository) {
        this.appUserRepository = appUserRepository;
        this.passwordEncoder = passwordEncoder;
        this.governanceLockRepository = governanceLockRepository;
        this.userAuditLogRepository = userAuditLogRepository;
    }

    @Transactional(readOnly = true)
    public List<UserResponse> getAllUsers() {
        return appUserRepository.findAll().stream()
                .map(this::toResponse)
                .toList();
    }

    // Invoked only by the pilot startup runner. No HTTP route.
    @Transactional
    public void bootstrapAdmin(String username, String password) {
        acquireGovernanceLock();
        if (appUserRepository.existsByRole(Role.ADMIN)
                || userAuditLogRepository.existsByAction("ADMIN_BOOTSTRAPPED")) {
            throw new IllegalStateException("Administrator bootstrap is closed.");
        }
        if (!username.matches("[A-Za-z0-9_.-]{3,100}") || password.isBlank()
                || password.length() < 20 || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("Invalid pilot administrator credentials.");
        }
        if (appUserRepository.existsByUsername(username)) {
            throw new IllegalStateException("Bootstrap requires an unused username.");
        }
        AppUser admin = new AppUser();
        admin.setUsername(username);
        admin.setPassword(passwordEncoder.encode(password));
        admin.setRole(Role.ADMIN);
        admin.setEnabled(true);
        AppUser saved = appUserRepository.saveAndFlush(admin);
        userAuditLogRepository.save(new UserAuditLog(null, saved.getId(),
                "ADMIN_BOOTSTRAPPED", null, "actor=system,role=ADMIN,enabled=true"));
    }

    @Transactional
    public UserResponse createUser(Long actorUserId, CreateUserRequest request) {
        acquireGovernanceLock();
        AppUser actor = requireEnabledAdmin(actorUserId);

        if (appUserRepository.existsByUsername(request.username())) {
            throw new DuplicateResourceException(
                    "User already exists with username: " + request.username());
        }

        AppUser user = new AppUser();
        user.setUsername(request.username());
        user.setPassword(passwordEncoder.encode(request.password()));
        user.setRole(request.role());
        user.setEnabled(true);

        AppUser savedUser = appUserRepository.saveAndFlush(user);

        userAuditLogRepository.save(new UserAuditLog(
                actor.getId(),
                savedUser.getId(),
                "USER_CREATED",
                null,
                "role=" + savedUser.getRole().name() + ",enabled=true"));

        return toResponse(savedUser);
    }

    @Transactional
    public UserResponse updateUserRole(
            Long actorUserId,
            Long userId,
            UpdateUserRoleRequest request) {

        acquireGovernanceLock();
        AppUser actor = requireEnabledAdmin(actorUserId);
        AppUser target = findUser(userId);

        Role previousRole = target.getRole();
        Role newRole = request.role();

        if (previousRole == newRole) {
            return toResponse(target);
        }

        if (target.isEnabled()
                && previousRole == Role.ADMIN
                && newRole != Role.ADMIN) {
            checkAdminRemoval(actorUserId, userId);
        }

        target.setRole(newRole);
        AppUser savedUser = appUserRepository.saveAndFlush(target);

        userAuditLogRepository.save(new UserAuditLog(
                actor.getId(),
                savedUser.getId(),
                "USER_ROLE_CHANGED",
                previousRole.name(),
                newRole.name()));

        return toResponse(savedUser);
    }

    @Transactional
    public UserResponse updateUserStatus(
            Long actorUserId,
            Long userId,
            UpdateUserStatusRequest request) {

        acquireGovernanceLock();
        AppUser actor = requireEnabledAdmin(actorUserId);
        AppUser target = findUser(userId);

        boolean previousStatus = target.isEnabled();
        boolean newStatus = request.enabled();

        if (previousStatus == newStatus) {
            return toResponse(target);
        }

        if (target.getRole() == Role.ADMIN
                && previousStatus
                && !newStatus) {
            checkAdminRemoval(actorUserId, userId);
        }

        target.setEnabled(newStatus);
        AppUser savedUser = appUserRepository.saveAndFlush(target);

        userAuditLogRepository.save(new UserAuditLog(
                actor.getId(),
                savedUser.getId(),
                "USER_STATUS_CHANGED",
                previousStatus ? "enabled" : "disabled",
                newStatus ? "enabled" : "disabled"));

        return toResponse(savedUser);
    }

    private void acquireGovernanceLock() {
        governanceLockRepository.lockById(GOVERNANCE_LOCK_ID)
                .orElseThrow(() -> new IllegalStateException(
                        "Governance lock row is missing. User mutation aborted."));
    }

    private AppUser requireEnabledAdmin(Long actorUserId) {
        if (actorUserId == null) {
            throw new IllegalStateException(
                    "Authenticated administrator ID is missing.");
        }

        AppUser actor = appUserRepository.findById(actorUserId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Acting user not found with id: " + actorUserId));

        if (!actor.isEnabled() || actor.getRole() != Role.ADMIN) {
            throw new IllegalStateException(
                    "Only an enabled administrator can perform user governance.");
        }

        return actor;
    }

    private AppUser findUser(Long userId) {
        return appUserRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "User not found with id: " + userId));
    }

    private void checkAdminRemoval(Long actorUserId, Long userId) {
        long enabledAdmins =
                appUserRepository.countByRoleAndEnabledTrue(Role.ADMIN);

        if (enabledAdmins <= 1) {
            throw new LastAdminException(
                    "The last enabled administrator cannot be demoted or disabled.");
        }
        if (actorUserId.equals(userId)) {
            throw new LastAdminException("Another administrator must change your access.");
        }
    }

    private UserResponse toResponse(AppUser user) {
        return new UserResponse(
                user.getId(),
                user.getUsername(),
                user.getRole(),
                user.isEnabled());
    }
}
