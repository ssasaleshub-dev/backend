package com.salescrm.web.rest;

import com.salescrm.repository.CustomerRepository;
import com.salescrm.service.CustomerService;
import com.salescrm.service.dto.CustomerDTO;
import com.salescrm.web.rest.errors.BadRequestAlertException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.ForwardedHeaderUtils;
import reactor.core.publisher.Mono;
import tech.jhipster.web.util.HeaderUtil;
import tech.jhipster.web.util.PaginationUtil;
import tech.jhipster.web.util.reactive.ResponseUtil;

/**
 * REST controller for managing {@link com.salescrm.domain.Customer}.
 */
@RestController
@RequestMapping("/api/customers")
public class CustomerResource {

    private static final Logger LOG = LoggerFactory.getLogger(CustomerResource.class);

    private static final String ENTITY_NAME = "customer";

    @Value("${jhipster.clientApp.name:salesCRM}")
    private String applicationName;

    private final CustomerService customerService;

    private final CustomerRepository customerRepository;

    private final com.salescrm.repository.LeadRepository leadRepository;

    private final com.salescrm.service.LeadAccessService leadAccessService;

    private final com.salescrm.repository.LeadPreferenceRepository leadPreferenceRepository;

    /**
     * Which contacts a non-admin may see: those linked to a lead they can access, plus contacts with
     * no lead at all (e.g. added by hand). Contacts that only belong to other desks' leads are hidden.
     */
    private record ContactScope(boolean all, boolean support, java.util.Set<Long> allowed, java.util.Set<Long> withLeads) {
        boolean canSee(Long customerId) {
            // Support staff: only the contacts of the leads given to them
            if (support) return customerId != null && allowed.contains(customerId);
            return all || customerId == null || allowed.contains(customerId) || !withLeads.contains(customerId);
        }
    }

    private Mono<ContactScope> contactScope() {
        return leadAccessService
            .currentScope()
            .flatMap(scope -> {
                if (scope.seesAllLeads()) {
                    return Mono.just(new ContactScope(true, false, java.util.Set.of(), java.util.Set.of()));
                }
                return Mono.zip(
                    leadRepository.findAll().collectList(),
                    leadPreferenceRepository
                        .findAll()
                        .filter(p -> p.getLeadId() != null)
                        .collectMap(com.salescrm.domain.LeadPreference::getLeadId)
                ).map(t -> {
                    java.util.Set<Long> allowed = new java.util.HashSet<>();
                    java.util.Set<Long> withLeads = new java.util.HashSet<>();
                    for (com.salescrm.domain.Lead lead : t.getT1()) {
                        if (lead.getCustomerId() == null) continue;
                        withLeads.add(lead.getCustomerId());
                        com.salescrm.domain.LeadPreference pref = t.getT2().get(lead.getId());
                        if (
                            scope.isSupport()
                                ? scope.getSupportLeads().contains(lead.getId())
                                : pref != null && scope.canAccess(pref.getVisaType(), pref.getAssignedTo())
                        ) {
                            allowed.add(lead.getCustomerId());
                        }
                    }
                    return new ContactScope(false, scope.isSupport(), allowed, withLeads);
                });
            });
    }

    private Mono<Void> checkContactAccess(Long customerId) {
        return contactScope().flatMap(cs ->
            cs.canSee(customerId)
                ? Mono.<Void>empty()
                : Mono.<Void>error(new org.springframework.security.access.AccessDeniedException("You do not have access to this contact"))
        );
    }

    public CustomerResource(
        CustomerService customerService,
        CustomerRepository customerRepository,
        com.salescrm.repository.LeadRepository leadRepository,
        com.salescrm.service.LeadAccessService leadAccessService,
        com.salescrm.repository.LeadPreferenceRepository leadPreferenceRepository
    ) {
        this.leadPreferenceRepository = leadPreferenceRepository;
        this.customerService = customerService;
        this.customerRepository = customerRepository;
        this.leadRepository = leadRepository;
        this.leadAccessService = leadAccessService;
    }

    /**
     * {@code POST  /customers} : Create a new customer.
     *
     * @param customerDTO the customerDTO to create.
     * @return the {@link ResponseEntity} with status {@code 201 (Created)} and with body the new customerDTO, or with status {@code 400 (Bad Request)} if the customer has already an ID.
     * @throws URISyntaxException if the Location URI syntax is incorrect.
     */
    @PostMapping("")
    public Mono<ResponseEntity<CustomerDTO>> createCustomer(@Valid @RequestBody CustomerDTO customerDTO) throws URISyntaxException {
        LOG.debug("REST request to save Customer : {}", customerDTO);
        if (customerDTO.getId() != null) {
            throw new BadRequestAlertException("A new customer cannot already have an ID", ENTITY_NAME, "idexists");
        }
        return leadAccessService
            .checkCanAddLeads()
            .then(Mono.defer(() -> customerService.save(customerDTO)))
            .map(result -> {
                try {
                    return ResponseEntity.created(new URI("/api/customers/" + result.getId()))
                        .headers(HeaderUtil.createEntityCreationAlert(applicationName, false, ENTITY_NAME, result.getId().toString()))
                        .body(result);
                } catch (URISyntaxException e) {
                    throw new RuntimeException(e);
                }
            });
    }

    /**
     * {@code PUT  /customers/:id} : Updates an existing customer.
     *
     * @param id the id of the customerDTO to save.
     * @param customerDTO the customerDTO to update.
     * @return the {@link ResponseEntity} with status {@code 200 (OK)} and with body the updated customerDTO,
     * or with status {@code 400 (Bad Request)} if the customerDTO is not valid,
     * or with status {@code 500 (Internal Server Error)} if the customerDTO couldn't be updated.
     * @throws URISyntaxException if the Location URI syntax is incorrect.
     */
    @PutMapping("/{id}")
    public Mono<ResponseEntity<CustomerDTO>> updateCustomer(
        @PathVariable(value = "id", required = false) final Long id,
        @Valid @RequestBody CustomerDTO customerDTO
    ) throws URISyntaxException {
        LOG.debug("REST request to update Customer : {}, {}", id, customerDTO);
        if (customerDTO.getId() == null) {
            throw new BadRequestAlertException("Invalid id", ENTITY_NAME, "idnull");
        }
        if (!Objects.equals(id, customerDTO.getId())) {
            throw new BadRequestAlertException("Invalid ID", ENTITY_NAME, "idinvalid");
        }

        return checkContactAccess(id)
            .then(Mono.defer(() -> customerRepository.existsById(id)))
            .flatMap(exists -> {
                if (!exists) {
                    return Mono.error(new BadRequestAlertException("Entity not found", ENTITY_NAME, "idnotfound"));
                }

                return customerService
                    .update(customerDTO)
                    .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND)))
                    .map(result ->
                        ResponseEntity.ok()
                            .headers(HeaderUtil.createEntityUpdateAlert(applicationName, false, ENTITY_NAME, result.getId().toString()))
                            .body(result)
                    );
            });
    }

    /**
     * {@code PATCH  /customers/:id} : Partial updates given fields of an existing customer, field will ignore if it is null
     *
     * @param id the id of the customerDTO to save.
     * @param customerDTO the customerDTO to update.
     * @return the {@link ResponseEntity} with status {@code 200 (OK)} and with body the updated customerDTO,
     * or with status {@code 400 (Bad Request)} if the customerDTO is not valid,
     * or with status {@code 404 (Not Found)} if the customerDTO is not found,
     * or with status {@code 500 (Internal Server Error)} if the customerDTO couldn't be updated.
     * @throws URISyntaxException if the Location URI syntax is incorrect.
     */
    @PatchMapping(value = "/{id}", consumes = { "application/json", "application/merge-patch+json" })
    public Mono<ResponseEntity<CustomerDTO>> partialUpdateCustomer(
        @PathVariable(value = "id", required = false) final Long id,
        @NotNull @RequestBody CustomerDTO customerDTO
    ) throws URISyntaxException {
        LOG.debug("REST request to partial update Customer partially : {}, {}", id, customerDTO);
        if (customerDTO.getId() == null) {
            throw new BadRequestAlertException("Invalid id", ENTITY_NAME, "idnull");
        }
        if (!Objects.equals(id, customerDTO.getId())) {
            throw new BadRequestAlertException("Invalid ID", ENTITY_NAME, "idinvalid");
        }

        return checkContactAccess(id)
            .then(Mono.defer(() -> customerRepository.existsById(id)))
            .flatMap(exists -> {
                if (!exists) {
                    return Mono.error(new BadRequestAlertException("Entity not found", ENTITY_NAME, "idnotfound"));
                }

                Mono<CustomerDTO> result = customerService.partialUpdate(customerDTO);

                return result
                    .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND)))
                    .map(res ->
                        ResponseEntity.ok()
                            .headers(HeaderUtil.createEntityUpdateAlert(applicationName, false, ENTITY_NAME, res.getId().toString()))
                            .body(res)
                    );
            });
    }

    /**
     * {@code GET  /customers} : get all the Customers.
     *
     * @param pageable the pagination information.
     * @param request a {@link ServerHttpRequest} request.
     * @param paged whether to return an encapsulated pagination envelope with metadata (default: false).
     * @return the {@link ResponseEntity} with status {@code 200 (OK)} and the list or page envelope of Customers in body.
     */
    @GetMapping(value = "", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<Object>> getAllCustomers(
        @org.springdoc.core.annotations.ParameterObject Pageable pageable,
        ServerHttpRequest request,
        @RequestParam(name = "paged", required = false, defaultValue = "false") boolean paged
    ) {
        LOG.debug("REST request to get a page of Customers, paged: {}", paged);
        return contactScope()
            .flatMap(cs -> {
                if (cs.all()) {
                    return customerService.countAll().zipWith(customerService.findAll(pageable).collectList());
                }
                return customerService
                    // Everything, still sorted. An unpaged Pageable has no page size and crashes the query
                    .findAll(org.springframework.data.domain.PageRequest.of(0, Integer.MAX_VALUE, pageable.getSort()))
                    .filter(c -> cs.canSee(c.getId()))
                    .collectList()
                    .map(all -> {
                        int size = pageable.isPaged() ? pageable.getPageSize() : all.size();
                        int from = pageable.isPaged() ? (int) Math.min((long) pageable.getPageNumber() * size, all.size()) : 0;
                        int to = Math.min(from + Math.max(size, 0), all.size());
                        return reactor.util.function.Tuples.of((long) all.size(), all.subList(from, to));
                    });
            })
            .map(countWithEntities -> {
                Long total = countWithEntities.getT1();
                List<CustomerDTO> entities = countWithEntities.getT2();
                var headers = PaginationUtil.generatePaginationHttpHeaders(
                    ForwardedHeaderUtils.adaptFromForwardedHeaders(request.getURI(), request.getHeaders()),
                    new PageImpl<>(entities, pageable, total)
                );

                if (paged) {
                    int pageSize =
                        pageable.isPaged() && pageable.getPageSize() > 0
                            ? pageable.getPageSize()
                            : (entities.isEmpty() ? 20 : entities.size());
                    int pageNumber = pageable.isPaged() ? pageable.getPageNumber() : 0;
                    int totalPages = pageSize > 0 ? (int) Math.ceil((double) total / pageSize) : 1;
                    boolean hasMore = ((long) (pageNumber + 1) * pageSize) < total;

                    Map<String, Object> body = new HashMap<>();
                    body.put("content", entities);
                    body.put("totalElements", total);
                    body.put("totalPages", totalPages);
                    body.put("page", pageNumber);
                    body.put("size", pageSize);
                    body.put("hasMore", hasMore);
                    return ResponseEntity.ok().headers(headers).body((Object) body);
                } else {
                    return ResponseEntity.ok().headers(headers).body((Object) entities);
                }
            });
    }

    /**
     * {@code GET  /customers/:id} : get the "id" customer.
     *
     * @param id the id of the customerDTO to retrieve.
     * @return the {@link ResponseEntity} with status {@code 200 (OK)} and with body the customerDTO, or with status {@code 404 (Not Found)}.
     */
    @GetMapping("/{id}")
    public Mono<ResponseEntity<CustomerDTO>> getCustomer(@PathVariable("id") Long id) {
        LOG.debug("REST request to get Customer : {}", id);
        Mono<CustomerDTO> customerDTO = checkContactAccess(id).then(Mono.defer(() -> customerService.findOne(id)));
        return ResponseUtil.wrapOrNotFound(customerDTO);
    }

    /**
     * {@code DELETE  /customers/:id} : delete the "id" customer.
     *
     * @param id the id of the customerDTO to delete.
     * @return the {@link ResponseEntity} with status {@code 204 (NO_CONTENT)}.
     */
    @DeleteMapping("/{id}")
    public Mono<ResponseEntity<Void>> deleteCustomer(@PathVariable("id") Long id) {
        LOG.debug("REST request to delete Customer : {}", id);
        // Admins may delete any customer. Staff may only delete a customer no lead refers to
        // (e.g. rolling back a contact whose lead failed to save).
        return leadAccessService
            .currentScope()
            .flatMap(scope ->
                scope.isAdmin()
                    ? Mono.<Void>empty()
                    : scope.isSupport()
                        ? Mono.<Void>error(
                              new org.springframework.security.access.AccessDeniedException("Support staff cannot delete contacts")
                          )
                        : leadRepository
                              .findByCustomer(id)
                              .hasElements()
                              .flatMap(inUse ->
                                  inUse
                                      ? Mono.<Void>error(
                                            new org.springframework.security.access.AccessDeniedException(
                                                "Only administrators can delete contacts linked to leads"
                                            )
                                        )
                                      : Mono.<Void>empty()
                              )
            )
            .then(Mono.defer(() -> customerService.delete(id)))
            .then(
                Mono.just(
                    ResponseEntity.noContent()
                        .headers(HeaderUtil.createEntityDeletionAlert(applicationName, false, ENTITY_NAME, id.toString()))
                        .build()
                )
            );
    }
}
