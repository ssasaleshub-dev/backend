package com.salescrm.web.rest;

import java.util.Set;
import java.util.HashSet;
import com.salescrm.security.SecurityUtils;
import com.salescrm.config.Constants;
import com.salescrm.domain.User;
import com.salescrm.repository.UserRepository;
import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.service.MailService;
import com.salescrm.service.UserActivityService;
import com.salescrm.service.UserService;
import com.salescrm.service.dto.AdminUserDTO;
import com.salescrm.web.rest.errors.BadRequestAlertException;
import com.salescrm.web.rest.errors.EmailAlreadyUsedException;
import com.salescrm.web.rest.errors.LoginAlreadyUsedException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.ForwardedHeaderUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tech.jhipster.web.util.HeaderUtil;
import tech.jhipster.web.util.PaginationUtil;

/**
 * REST controller for managing users.
 * <p>
 * This class accesses the {@link com.salescrm.domain.User} entity, and needs to fetch its collection of authorities.
 * <p>
 * For a normal use-case, it would be better to have an eager relationship between User and Authority,
 * and send everything to the client side: there would be no View Model and DTO, a lot less code, and an outer-join
 * which would be good for performance.
 * <p>
 * We use a View Model and a DTO for 3 reasons:
 * <ul>
 * <li>We want to keep a lazy association between the user and the authorities, because people will
 * quite often do relationships with the user, and we don't want them to get the authorities all
 * the time for nothing (for performance reasons). This is the #1 goal: we should not impact our users'
 * application because of this use-case.</li>
 * <li> Not having an outer join causes n+1 requests to the database. This is not a real issue as
 * we have by default a second-level cache. This means on the first HTTP call we do the n+1 requests,
 * but then all authorities come from the cache, so in fact it's much better than doing an outer join
 * (which will get lots of data from the database, for each HTTP call).</li>
 * <li> As this manages users, for security reasons, we'd rather have a DTO layer.</li>
 * </ul>
 * <p>
 * Another option would be to have a specific JPA entity graph to handle this case.
 */
@RestController
@RequestMapping("/api/admin")
public class UserResource {

    private static final List<String> ALLOWED_ORDERED_PROPERTIES = Collections.unmodifiableList(
        Arrays.asList(
            "id",
            "login",
            "firstName",
            "lastName",
            "email",
            "activated",
            "langKey",
            "createdBy",
            "createdDate",
            "lastModifiedBy",
            "lastModifiedDate"
        )
    );

    private static final Logger LOG = LoggerFactory.getLogger(UserResource.class);

    @Value("${jhipster.clientApp.name:salesCRM}")
    private String applicationName;

    private final UserService userService;

    private final UserRepository userRepository;

    private final MailService mailService;

    public UserResource(UserService userService, UserRepository userRepository, MailService mailService) {
        this.userService = userService;
        this.userRepository = userRepository;
        this.mailService = mailService;
    }

    /**
     * {@code POST  /admin/users}  : Creates a new user. Only for the super admin, like changing and deleting one.
     * <p>
     * Creates a new user if the login and email are not already used, and sends a
     * mail with an activation link.
     * The user needs to be activated on creation.
     *
     * @param userDTO the user to create.
     * @return the {@link ResponseEntity} with status {@code 201 (Created)} and with body the new user, or with status {@code 400 (Bad Request)} if the login or email is already in use.
     * @throws BadRequestAlertException {@code 400 (Bad Request)} if the login or email is already in use.
     */
    @PostMapping("/users")
    @PreAuthorize("hasAuthority(\"" + AuthoritiesConstants.SUPER_ADMIN + "\")")
    public Mono<ResponseEntity<User>> createUser(@Valid @RequestBody AdminUserDTO userDTO) {
        LOG.debug("REST request to save User : {}", userDTO);

        if (userDTO.getId() != null) {
            throw new BadRequestAlertException("A new user cannot already have an ID", "userManagement", "idexists");
            // Lowercase the user login before comparing with database
        }
        return userRepository
            .findOneByLogin(userDTO.getLogin().toLowerCase())
            .hasElement()
            .flatMap(loginExists -> {
                if (Boolean.TRUE.equals(loginExists)) {
                    return Mono.error(new LoginAlreadyUsedException());
                }
                return userRepository.findOneByEmailIgnoreCase(userDTO.getEmail());
            })
            .hasElement()
            .flatMap(emailExists -> {
                if (Boolean.TRUE.equals(emailExists)) {
                    return Mono.error(new EmailAlreadyUsedException());
                }
                boolean support = isSupport(userDTO.getAuthorities());
                if (!support && isMarketing(userDTO.getAuthorities())) {
                    userDTO.setAuthorities(onlyMarketing());
                }
                return requireSuperAdminIf(isSuperAdmin(userDTO.getAuthorities()) || support)
                    .then(support ? checkSupport(userDTO, null) : Mono.empty())
                    .then(Mono.defer(() -> userService.createUser(userDTO)))
                    .flatMap(user -> support ? supportStaffService.saveStaffOf(user.getLogin(), userDTO.getStaffLogin()).thenReturn(user) : Mono.just(user));
            })
            .doOnNext(user -> readMarketingTeamAgain())
            .doOnSuccess(mailService::sendCreationEmail)
            .map(user -> {
                try {
                    return ResponseEntity.created(new URI("/api/admin/users/" + user.getLogin()))
                        .headers(
                            HeaderUtil.createAlert(applicationName, "A user is created with identifier " + user.getLogin(), user.getLogin())
                        )
                        .body(user);
                } catch (URISyntaxException e) {
                    throw new RuntimeException(e);
                }
            });
    }

    /**
     * {@code PUT /admin/users} : Updates an existing User.
     *
     * @param userDTO the user to update.
     * @return the {@link ResponseEntity} with status {@code 200 (OK)} and with body the updated user.
     * @throws EmailAlreadyUsedException {@code 400 (Bad Request)} if the email is already in use.
     * @throws LoginAlreadyUsedException {@code 400 (Bad Request)} if the login is already in use.
     */
    @PutMapping({ "/users", "/users/{login}" })
    @PreAuthorize("hasAuthority(\"" + AuthoritiesConstants.SUPER_ADMIN + "\")")
    public Mono<ResponseEntity<AdminUserDTO>> updateUser(
        @PathVariable(name = "login", required = false) @Pattern(regexp = Constants.LOGIN_REGEX) String login,
        @Valid @RequestBody AdminUserDTO userDTO
    ) {
        LOG.debug("REST request to update User : {}", userDTO);
        return userRepository
            .findOneByEmailIgnoreCase(userDTO.getEmail())
            .filter(user -> !user.getId().equals(userDTO.getId()))
            .hasElement()
            .flatMap(emailExists -> {
                if (Boolean.TRUE.equals(emailExists)) {
                    return Mono.error(new EmailAlreadyUsedException());
                }
                return userRepository.findOneByLogin(userDTO.getLogin().toLowerCase());
            })
            .filter(user -> !user.getId().equals(userDTO.getId()))
            .hasElement()
            .flatMap(loginExists -> {
                if (Boolean.TRUE.equals(loginExists)) {
                    return Mono.error(new LoginAlreadyUsedException());
                }
                return userRepository
                    .findById(userDTO.getId())
                    .flatMap(current -> userService.getUserWithAuthoritiesByLogin(current.getLogin()))
                    .flatMap(current -> {
                        boolean targetIsSuper = isSuperAdmin(new AdminUserDTO(current).getAuthorities());
                        boolean wasSupport = isSupport(new AdminUserDTO(current).getAuthorities());
                        boolean support = isSupport(userDTO.getAuthorities());
                        String oldLogin = current.getLogin();
                        boolean needed = targetIsSuper || isSuperAdmin(userDTO.getAuthorities()) || wasSupport || support;
                        boolean marketing = !support && isMarketing(userDTO.getAuthorities());
                        boolean wasMarketing = isMarketing(new AdminUserDTO(current).getAuthorities());
                        if (targetIsSuper && support) {
                            return Mono.error(supportProblem("A super admin cannot be support staff"));
                        }
                        if (targetIsSuper && marketing) {
                            return Mono.error(supportProblem("A super admin cannot be in the marketing team"));
                        }
                        if (marketing) {
                            userDTO.setAuthorities(onlyMarketing());
                        }
                        if (targetIsSuper) {
                            // The Users screen sends a single role, which must not silently drop this one
                            Set<String> authorities = new HashSet<>(userDTO.getAuthorities());
                            authorities.add(AuthoritiesConstants.SUPER_ADMIN);
                            userDTO.setAuthorities(authorities);
                        }
                        boolean wasAdmin = new AdminUserDTO(current).getAuthorities().contains(AuthoritiesConstants.ADMIN);
                        return requireSuperAdminIf(needed)
                            .then(support ? checkSupport(userDTO, oldLogin) : marketing ? checkHasNoSupport(oldLogin) : Mono.empty())
                            .then(Mono.defer(() -> userService.updateUser(userDTO)))
                            .flatMap(saved -> updateSupport(oldLogin, wasSupport, support, userDTO.getStaffLogin(), saved))
                            .doOnNext(saved -> readMarketingTeamAgain())
                            // They can no longer be the responsible person of a lead
                            .flatMap(saved -> marketing && !wasMarketing ? handOverLeads(oldLogin, true).thenReturn(saved) : Mono.just(saved))
                            .flatMap(saved ->
                                !wasAdmin && userDTO.getAuthorities().contains(AuthoritiesConstants.ADMIN)
                                    ? handOverLeads(saved.getLogin(), false).thenReturn(saved)
                                    : Mono.just(saved)
                            );
                    });
            })
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND)))
            .map(user ->
                ResponseEntity.ok()
                    .headers(
                        HeaderUtil.createAlert(
                            applicationName,
                            "A user is updated with identifier " + userDTO.getLogin(),
                            userDTO.getLogin()
                        )
                    )
                    .body(user)
            );
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.salescrm.service.LeadAutoAssignService leadAutoAssignService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.salescrm.service.SupportStaffService supportStaffService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UserActivityService userActivityService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.salescrm.service.MarketingTeamService marketingTeamService;

    private void readMarketingTeamAgain() {
        if (marketingTeamService != null) marketingTeamService.forget();
    }

    private static boolean isMarketing(Set<String> authorities) {
        return authorities != null && authorities.contains(AuthoritiesConstants.MARKETING);
    }

    /** The marketing team holds only that role. */
    private static Set<String> onlyMarketing() {
        return new HashSet<>(Set.of(AuthoritiesConstants.MARKETING));
    }

    private static boolean isSupport(Set<String> authorities) {
        return authorities != null && authorities.contains(AuthoritiesConstants.SUPPORT_STAFF);
    }

    private static ResponseStatusException supportProblem(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    /** Support staff hold only that role and work under one staff member. */
    private Mono<Void> checkSupport(AdminUserDTO dto, String currentLogin) {
        dto.setAuthorities(new HashSet<>(Set.of(AuthoritiesConstants.SUPPORT_STAFF)));
        String staff = dto.getStaffLogin() == null ? "" : dto.getStaffLogin().trim();
        if (staff.isEmpty() || staff.equalsIgnoreCase(dto.getLogin()) || staff.equalsIgnoreCase(currentLogin)) {
            return Mono.error(supportProblem("Pick the staff member this support staff works under"));
        }
        return supportStaffService
            .canHaveSupport(staff)
            .flatMap(ok -> ok ? Mono.<Void>empty() : Mono.<Void>error(supportProblem("Support staff must work under an active staff member")))
            .then(currentLogin == null ? Mono.<Void>empty() : checkHasNoSupport(currentLogin));
    }

    private Mono<Void> checkHasNoSupport(String login) {
        if (supportStaffService == null) {
            return Mono.empty();
        }
        return supportStaffService
            .hasSupport(login)
            .flatMap(has -> has ? Mono.<Void>error(supportProblem("This user has support staff. Move them to another staff member first")) : Mono.<Void>empty());
    }

    private Mono<AdminUserDTO> updateSupport(String oldLogin, boolean was, boolean is, String staffLogin, AdminUserDTO saved) {
        if (supportStaffService == null) {
            return Mono.just(saved);
        }
        Mono<Void> links = supportStaffService.rename(oldLogin, saved.getLogin());
        if (is) {
            saved.setStaffLogin(staffLogin);
            links = links.then(supportStaffService.saveStaffOf(saved.getLogin(), staffLogin));
            // They can no longer be the responsible person of a lead
            if (!was) links = links.then(handOverLeads(oldLogin, true)).then();
        } else if (was) {
            links = links.then(supportStaffService.forgetSupport(saved.getLogin()));
        }
        return links.thenReturn(saved);
    }

    private Mono<Map<String, String>> staffOfSupport() {
        return supportStaffService == null ? Mono.just(Map.of()) : supportStaffService.staffOfSupport().onErrorReturn(Map.of());
    }

    private static AdminUserDTO withStaff(AdminUserDTO user, Map<String, String> staffOf) {
        if (isSupport(user.getAuthorities())) user.setStaffLogin(staffOf.get(user.getLogin().toLowerCase()));
        return user;
    }

    /** Without it, for whatever reason, the list of users is still there. */
    private Mono<Map<String, UserActivityService.Activity>> activity() {
        return userActivityService == null
            ? Mono.just(Map.of())
            : userActivityService.byLogin().onErrorResume(e -> {
                LOG.warn("Last activity of the users could not be read: {}", e.getMessage());
                return Mono.just(Map.of());
            });
    }

    private Flux<AdminUserDTO> withDetails(Flux<AdminUserDTO> users) {
        return Mono.zip(staffOfSupport(), activity()).flatMapMany(details ->
            users.map(user -> {
                user.setActivity(details.getT2().get(user.getLogin().toLowerCase()));
                return withStaff(user, details.getT1());
            })
        );
    }

    /** Runs after the user is saved or deleted, so a problem with the leads never undoes that. */
    private Mono<Long> handOverLeads(String login, boolean deleted) {
        return leadAutoAssignService == null ? Mono.just(0L) : leadAutoAssignService.handOver(login, deleted);
    }

    /**
     * {@code GET /admin/users} : get all users with all the details - calling this are only allowed for the administrators.
     *
     * @param request a {@link ServerHttpRequest} request.
     * @param pageable the pagination information.
     * @return the {@link ResponseEntity} with status {@code 200 (OK)} and with body all users.
     */
    @GetMapping("/users")
    @PreAuthorize("hasAuthority(\"" + AuthoritiesConstants.ADMIN + "\")")
    public Mono<ResponseEntity<Flux<AdminUserDTO>>> getAllUsers(
        @org.springdoc.core.annotations.ParameterObject ServerHttpRequest request,
        @org.springdoc.core.annotations.ParameterObject Pageable pageable
    ) {
        LOG.debug("REST request to get all User for an admin");
        if (!onlyContainsAllowedProperties(pageable)) {
            return Mono.just(ResponseEntity.badRequest().build());
        }

        return userService
            .countManagedUsers()
            .map(total -> new PageImpl<>(new ArrayList<>(), pageable, total))
            .map(page ->
                PaginationUtil.generatePaginationHttpHeaders(
                    ForwardedHeaderUtils.adaptFromForwardedHeaders(request.getURI(), request.getHeaders()),
                    page
                )
            )
            .map(headers -> ResponseEntity.ok().headers(headers).body(withDetails(userService.getAllManagedUsers(pageable))));
    }

    private static boolean isSuperAdmin(Set<String> authorities) {
        return authorities != null && authorities.contains(AuthoritiesConstants.SUPER_ADMIN);
    }

    /** Ordinary admins must not create, change or remove a super admin. */
    private Mono<Void> requireSuperAdminIf(boolean needed) {
        if (!needed) return Mono.empty();
        return SecurityUtils.hasCurrentUserThisAuthority(AuthoritiesConstants.SUPER_ADMIN).flatMap(allowed ->
            Boolean.TRUE.equals(allowed)
                ? Mono.<Void>empty()
                : Mono.error(new ResponseStatusException(HttpStatus.FORBIDDEN, "Only a super admin can do this"))
        );
    }

    private boolean onlyContainsAllowedProperties(Pageable pageable) {
        return pageable.getSort().stream().map(Sort.Order::getProperty).allMatch(ALLOWED_ORDERED_PROPERTIES::contains);
    }

    /**
     * {@code GET /admin/users/:login} : get the "login" user.
     *
     * @param login the login of the user to find.
     * @return the {@link ResponseEntity} with status {@code 200 (OK)} and with body the "login" user, or with status {@code 404 (Not Found)}.
     */
    @GetMapping("/users/{login}")
    @PreAuthorize("hasAuthority(\"" + AuthoritiesConstants.ADMIN + "\")")
    public Mono<AdminUserDTO> getUser(@PathVariable("login") String login) {
        LOG.debug("REST request to get User : {}", login);
        return userService
            .getUserWithAuthoritiesByLogin(login)
            .map(AdminUserDTO::new)
            .flatMap(user -> staffOfSupport().map(staffOf -> withStaff(user, staffOf)))
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND)));
    }

    /**
     * {@code DELETE /admin/users/:login} : delete the "login" User.
     *
     * @param login the login of the user to delete.
     * @return the {@link ResponseEntity} with status {@code 204 (NO_CONTENT)}.
     */
    @DeleteMapping("/users/{login}")
    @PreAuthorize("hasAuthority(\"" + AuthoritiesConstants.SUPER_ADMIN + "\")")
    public Mono<ResponseEntity<Void>> deleteUser(@PathVariable("login") @Pattern(regexp = Constants.LOGIN_REGEX) String login) {
        LOG.debug("REST request to delete User: {}", login);
        return userService
            .getUserWithAuthoritiesByLogin(login)
            .flatMap(target -> {
                Set<String> roles = new AdminUserDTO(target).getAuthorities();
                return requireSuperAdminIf(isSuperAdmin(roles) || isSupport(roles));
            })
            .then(Mono.defer(() -> userService.deleteUser(login)))
            .then(
                Mono.defer(() ->
                    supportStaffService == null
                        ? Mono.<Void>empty()
                        : supportStaffService.forgetUser(login).onErrorResume(e -> {
                            LOG.warn("Support staff links of {} were not removed: {}", login, e.getMessage());
                            return Mono.empty();
                        })
                )
            )
            .then(Mono.fromRunnable(this::readMarketingTeamAgain))
            .then(Mono.defer(() -> handOverLeads(login, true)))
            .then(
                Mono.just(
                    ResponseEntity.noContent()
                        .headers(HeaderUtil.createAlert(applicationName, "A user is deleted with identifier " + login, login))
                        .build()
                )
            );
    }
}
