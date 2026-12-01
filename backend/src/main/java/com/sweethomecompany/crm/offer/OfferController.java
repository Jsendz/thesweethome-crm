package com.sweethomecompany.crm.offer;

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
    private final Clock clock;
    private final UUID defaultAgencyId;

    public OfferController(
            OfferRepository offerRepository,
            DealRepository dealRepository,
            PropertyRepository propertyRepository,
            AppUserRepository appUserRepository,
            OfferStageSync offerStageSync,
            AuditLogService auditLogService,
            Clock clock,
            @Value("${app.default-agency-id}") UUID defaultAgencyId) {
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
