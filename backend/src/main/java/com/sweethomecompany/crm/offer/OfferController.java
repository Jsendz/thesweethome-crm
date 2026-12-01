package com.sweethomecompany.crm.offer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sweethomecompany.crm.audit.AuditAction;
import com.sweethomecompany.crm.audit.AuditLogService;
import com.sweethomecompany.crm.deal.Deal;
import com.sweethomecompany.crm.deal.DealRepository;
import com.sweethomecompany.crm.property.Property;
import com.sweethomecompany.crm.property.PropertyRepository;
import com.sweethomecompany.crm.security.AppUserPrincipal;
import com.sweethomecompany.crm.user.AppUser;
import com.sweethomecompany.crm.user.AppUserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A deal's single current offer, nested under the deal. No role
 * restriction, same as every Phase 3/4 controller. Every "today" default
 * comes from the injected Europe/Andorra Clock (see ClockConfig), never
 * the server's default zone or the request.
 */
@RestController
@RequestMapping("/api/deals/{dealId}/offer")
public class OfferController {

    static final String NO_PROPERTY_MESSAGE = "Link a property to this deal before logging an offer.";
    static final String ALREADY_HAS_OFFER_MESSAGE = "This deal already has an offer";

    private final OfferRepository offerRepository;
    private final DealRepository dealRepository;
    private final PropertyRepository propertyRepository;
    private final AppUserRepository appUserRepository;
    private final OfferStageSync offerStageSync;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final UUID defaultAgencyId;

    public OfferController(
            OfferRepository offerRepository,
            DealRepository dealRepository,
            PropertyRepository propertyRepository,
            AppUserRepository appUserRepository,
            OfferStageSync offerStageSync,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            Clock clock,
            @Value("${app.default-agency-id}") UUID defaultAgencyId) {
        this.objectMapper = objectMapper;
        this.offerRepository = offerRepository;
        this.dealRepository = dealRepository;
        this.propertyRepository = propertyRepository;
        this.appUserRepository = appUserRepository;
        this.offerStageSync = offerStageSync;
        this.auditLogService = auditLogService;
        this.clock = clock;
        this.defaultAgencyId = defaultAgencyId;
    }

    @GetMapping
    public OfferResponse get(@PathVariable UUID dealId) {
        Deal deal = findDeal(dealId);
        Offer offer = offerRepository.findByDealId(deal.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "This deal has no offer"));
        return toResponse(offer, deal);
    }

    @PostMapping
    @Transactional
    public ResponseEntity<OfferResponse> create(
            @PathVariable UUID dealId,
            @RequestBody CreateOfferRequest request,
            @AuthenticationPrincipal AppUserPrincipal actor) {
        Deal deal = findDeal(dealId);
        if (!isPositive(request.amount())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Offer amount must be greater than zero");
        }
        if (deal.getPropertyId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, NO_PROPERTY_MESSAGE);
        }
        if (offerRepository.findByDealId(deal.getId()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ALREADY_HAS_OFFER_MESSAGE);
        }

        Offer offer = new Offer();
        offer.setId(UUID.randomUUID());
        offer.setAgencyId(defaultAgencyId);
        offer.setDealId(deal.getId());
        offer.setAmount(request.amount());
        offer.setCurrency("EUR");
        offer.setStatus(OfferStatus.SUBMITTED);
        offer.setSubmittedDate(request.submittedDate() != null ? request.submittedDate() : LocalDate.now(clock));
        offer.setConditions(request.conditions());
        offer.setNotes(request.notes());
        offer.setCreatedByUserId(actor.getId());
        Instant now = Instant.now();
        offer.setCreatedAt(now);
        offer.setUpdatedAt(now);

        Offer saved = insertOrConflict(offer);

        auditLogService.log(defaultAgencyId, actor.getId(), AuditAction.CREATE, "OFFER", saved.getId(), null);
        offerStageSync.apply(deal, OfferStatus.SUBMITTED, actor.getId());

        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(saved, deal));
    }

    /**
     * PATCH semantics: an omitted field is left unchanged. Every rule is
     * checked against the offer as it would be after the request, before
     * anything is mutated (Phase 5 design §5).
     */
    @PatchMapping
    @Transactional
    public OfferResponse update(
            @PathVariable UUID dealId,
            @RequestBody UpdateOfferRequest request,
            @AuthenticationPrincipal AppUserPrincipal actor) {
        Deal deal = findDeal(dealId);
        Offer offer = offerRepository.findByDealId(deal.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "This deal has no offer"));

        OfferStatus oldStatus = offer.getStatus();
        OfferStatus requestedStatus = request.status();
        OfferStatus newStatus = requestedStatus != null ? requestedStatus : oldStatus;
        boolean enteringExit = requestedStatus != null && requestedStatus.isExit();
        // Out of REJECTED/WITHDRAWN into any live status: the old reason and
        // the seller's old counter no longer apply. Cleared first, so values
        // sent in this same request (e.g. a fresh counter) still win.
        boolean resubmission = oldStatus.isExit() && requestedStatus != null && !requestedStatus.isExit();

        if (request.amount() != null && !isPositive(request.amount())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Offer amount must be greater than zero");
        }
        if (request.counterAmount() != null && !isPositive(request.counterAmount())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Counter amount must be greater than zero");
        }
        if (enteringExit && oldStatus.isAcceptedOrLater()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An accepted offer can't be rejected or withdrawn");
        }
        if (enteringExit && (request.statusReason() == null || request.statusReason().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A reason is required to mark an offer as " + requestedStatus);
        }

        BigDecimal newAmount = request.amount() != null ? request.amount() : offer.getAmount();
        BigDecimal newCounter = request.counterAmount() != null
                ? request.counterAmount()
                : (resubmission ? null : offer.getCounterAmount());
        String newReason = enteringExit ? request.statusReason() : (resubmission ? null : offer.getStatusReason());
        LocalDate newSubmittedDate = request.submittedDate() != null
                ? request.submittedDate()
                : (resubmission ? LocalDate.now(clock) : offer.getSubmittedDate());
        LocalDate newNotaryDate = request.notaryDate() != null ? request.notaryDate() : offer.getNotaryDate();
        String newConditions = request.conditions() != null ? request.conditions() : offer.getConditions();
        String newNotes = request.notes() != null ? request.notes() : offer.getNotes();

        if (requestedStatus == OfferStatus.NOTARY_SCHEDULED && newNotaryDate == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A notary date is required to schedule the notary");
        }
        if (requestedStatus == OfferStatus.COUNTERED && newCounter == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A counter amount is required to mark an offer as countered");
        }

        Map<String, Object> changes = new LinkedHashMap<>();
        record(changes, "amount", offer.getAmount(), newAmount);
        record(changes, "counterAmount", offer.getCounterAmount(), newCounter);
        record(changes, "status", oldStatus, newStatus);
        record(changes, "statusReason", offer.getStatusReason(), newReason);
        record(changes, "submittedDate", offer.getSubmittedDate(), newSubmittedDate);
        record(changes, "notaryDate", offer.getNotaryDate(), newNotaryDate);
        record(changes, "conditions", offer.getConditions(), newConditions);
        record(changes, "notes", offer.getNotes(), newNotes);

        offer.setAmount(newAmount);
        offer.setCounterAmount(newCounter);
        offer.setStatus(newStatus);
        offer.setStatusReason(newReason);
        offer.setSubmittedDate(newSubmittedDate);
        offer.setNotaryDate(newNotaryDate);
        offer.setConditions(newConditions);
        offer.setNotes(newNotes);
        offer.setUpdatedAt(Instant.now());
        Offer saved = offerRepository.save(offer);

        if (!changes.isEmpty()) {
            auditLogService.log(defaultAgencyId, actor.getId(), AuditAction.UPDATE, "OFFER", saved.getId(), toJson(changes));
        }
        if (newStatus != oldStatus) {
            offerStageSync.apply(deal, newStatus, actor.getId());
        }

        return toResponse(saved, deal);
    }

    /**
     * Records {"from","to"} when the value actually changes. BigDecimal is
     * compared by value: 320000.00 read back from numeric(14,2) is the same
     * amount as a request's 320000.
     */
    private static void record(Map<String, Object> changes, String field, Object from, Object to) {
        boolean same = (from instanceof BigDecimal a && to instanceof BigDecimal b)
                ? a.compareTo(b) == 0
                : Objects.equals(from, to);
        if (!same) {
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("from", from == null ? "null" : from);
            change.put("to", to == null ? "null" : to);
            changes.put(field, change);
        }
    }

    private String toJson(Map<String, Object> changes) {
        try {
            return objectMapper.writeValueAsString(changes);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    /**
     * saveAndFlush, not save: Offer has a client-assigned id, so a plain
     * save() defers the INSERT - and the deal_id unique violation this
     * catch exists for - until commit, after this try/catch has returned.
     * Covers two creates racing past the findByDealId pre-check.
     */
    Offer insertOrConflict(Offer offer) {
        try {
            return offerRepository.saveAndFlush(offer);
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ALREADY_HAS_OFFER_MESSAGE);
        }
    }

    private Deal findDeal(UUID dealId) {
        return dealRepository.findById(dealId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Deal not found"));
    }

    private OfferResponse toResponse(Offer offer, Deal deal) {
        AppUser createdBy = appUserRepository.findById(offer.getCreatedByUserId())
                .orElseThrow(() -> new IllegalStateException("Offer " + offer.getId() + " references a missing user"));
        Property property = deal.getPropertyId() != null
                ? propertyRepository.findById(deal.getPropertyId()).orElse(null)
                : null;
        return OfferResponse.from(offer, createdBy, property);
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
